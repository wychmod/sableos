package com.sableos.provider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sableos.core.profile.Profile;
import com.sableos.core.provider.FinishReason;
import com.sableos.core.provider.LlmCallAuditEntry;
import com.sableos.core.provider.LlmCallAuditor;
import com.sableos.core.provider.ProviderFailureException;
import com.sableos.core.provider.ProviderRequest;
import com.sableos.core.provider.ProviderResponse;
import com.sableos.core.recovery.ClassifiedProviderFailure;
import com.sableos.core.recovery.FailureCategory;
import com.sableos.core.recovery.RecoveryAction;
import com.sableos.core.recovery.RecoveryReasonCode;
import com.sableos.core.security.SensitiveDataSanitizer;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** 032 / TC-032-01、02、03、04：真实 HTTP 协议桩上的分类、等待提示与截断安全边界。 */
@Tag("integration")
class ProviderFailureRecoveryHttpIT {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final String PROVIDER = "recovery-http";
  private static final String MODEL = "stub-model";

  @Test
  @DisplayName("429 + Retry-After 解析为 RATE_LIMIT 并记录失败审计")
  void rateLimitResponseCarriesRetryAfterAndCategory() throws Exception {
    try (StubServer server =
        new StubServer(
            index ->
                StubServer.response(
                    429,
                    Map.of("Retry-After", "2"),
                    "{\"error\":{\"code\":\"rate_limit_exceeded\",\"message\":\"Rate limit reached\"}}"))) {
      Fixture fixture = fixture(server);

      assertThatThrownBy(() -> fixture.service.chatStream("s", profile(), request(), null, null))
          .isInstanceOfSatisfying(
              ProviderFailureException.class,
              failure -> {
                ClassifiedProviderFailure classified = failure.classifiedFailure();
                assertThat(classified.category()).isEqualTo(FailureCategory.RATE_LIMIT);
                assertThat(classified.httpStatus()).isEqualTo(429);
                assertThat(classified.retryAfterPresent()).isTrue();
                assertThat(classified.retryAfter()).isEqualTo(Duration.ofSeconds(2));
                assertThat(classified.reasonCode())
                    .isEqualTo(RecoveryReasonCode.RATE_LIMIT_RETRY_AFTER);
              });

      assertThat(server.requestCount()).isEqualTo(1);
      assertThat(fixture.audits).hasSize(1);
      LlmCallAuditEntry audit = fixture.audits.get(0);
      assertThat(audit.success()).isFalse();
      assertThat(audit.failureCategory()).isEqualTo(FailureCategory.RATE_LIMIT);
      assertThat(audit.recoveryAction()).isEqualTo(RecoveryAction.NONE);
      assertThat(audit.finishReason()).isEqualTo(FinishReason.ERROR);
    }
  }

  @Test
  @DisplayName("401 鉴权失败归 UNRECOVERABLE，错误摘要脱敏且无追加请求")
  void authFailureMapsToUnrecoverable() throws Exception {
    try (StubServer server =
        new StubServer(
            index ->
                StubServer.response(
                    401,
                    Map.of(),
                    "{\"error\":{\"code\":\"invalid_api_key\",\"message\":\"bad key sk-supersecret-1234567890\"}}"))) {
      Fixture fixture = fixture(server);

      assertThatThrownBy(() -> fixture.service.chatStream("s", profile(), request(), null, null))
          .isInstanceOfSatisfying(
              ProviderFailureException.class,
              failure -> {
                ClassifiedProviderFailure classified = failure.classifiedFailure();
                assertThat(classified.category()).isEqualTo(FailureCategory.UNRECOVERABLE);
                assertThat(classified.reasonCode())
                    .isEqualTo(RecoveryReasonCode.AUTH_OR_PERMISSION_ERROR);
                assertThat(classified.safeMessage()).doesNotContain("sk-supersecret-1234567890");
              });

      assertThat(server.requestCount()).isEqualTo(1);
      assertThat(fixture.audits).hasSize(1);
      assertThat(fixture.audits.get(0).failureCategory()).isEqualTo(FailureCategory.UNRECOVERABLE);
      assertThat(fixture.audits.get(0).errorMessage()).doesNotContain("sk-supersecret-1234567890");
    }
  }

  @Test
  @DisplayName("400 上下文超长归 CONTEXT_TOO_LONG 并带上游声明窗口")
  void contextTooLongMapsToCompressibleCategory() throws Exception {
    try (StubServer server =
        new StubServer(
            index ->
                StubServer.response(
                    400,
                    Map.of(),
                    "{\"error\":{\"code\":\"context_length_exceeded\",\"message\":\"maximum context length is 4096 tokens\",\"context_window\":4096}}"))) {
      Fixture fixture = fixture(server);

      assertThatThrownBy(() -> fixture.service.chatStream("s", profile(), request(), null, null))
          .isInstanceOfSatisfying(
              ProviderFailureException.class,
              failure -> {
                ClassifiedProviderFailure classified = failure.classifiedFailure();
                assertThat(classified.category()).isEqualTo(FailureCategory.CONTEXT_TOO_LONG);
                assertThat(classified.reasonCode())
                    .isEqualTo(RecoveryReasonCode.CONTEXT_TOO_LONG_COMPRESSING);
                assertThat(classified.reportedContextWindowTokens()).isEqualTo(4096);
              });

      assertThat(server.requestCount()).isEqualTo(1);
      assertThat(fixture.audits).hasSize(1);
      assertThat(fixture.audits.get(0).failureCategory())
          .isEqualTo(FailureCategory.CONTEXT_TOO_LONG);
    }
  }

  @Test
  @DisplayName("纯文本 LENGTH 流返回安全响应并落 OUTPUT_TRUNCATED 成功审计")
  void streamedPureTextTruncationReturnsSafeResponse() throws Exception {
    try (StubServer server =
        new StubServer(
            index ->
                StubServer.response(
                    200,
                    Map.of("Content-Type", "text/event-stream"),
                    StubServer.sseText(List.of("第一段正文"), "length")))) {
      Fixture fixture = fixture(server);
      List<String> deltas = new ArrayList<>();

      ProviderResponse response =
          fixture.service.chatStream(
              "s", profile(), request(), (text, streaming) -> deltas.add(text), null);

      assertThat(deltas).containsExactly("第一段正文");
      assertThat(response.content()).isEqualTo("第一段正文");
      assertThat(response.finishReason()).isEqualTo(FinishReason.LENGTH);
      ClassifiedProviderFailure classified =
          fixture.classifier.classifyResponse(PROVIDER, "openai", response, false);
      assertThat(classified).isNotNull();
      assertThat(classified.category()).isEqualTo(FailureCategory.OUTPUT_TRUNCATED);
      assertThat(classified.reasonCode()).isEqualTo(RecoveryReasonCode.PURE_TEXT_TRUNCATED);
      assertThat(classified.safeToContinue()).isTrue();
      assertThat(fixture.audits).hasSize(1);
      assertThat(fixture.audits.get(0).success()).isTrue();
      assertThat(fixture.audits.get(0).failureCategory())
          .isEqualTo(FailureCategory.OUTPUT_TRUNCATED);
    }
  }

  @Test
  @DisplayName("流式 LENGTH 携带残缺工具参数时拒绝返回且不产生可执行响应")
  void incompleteStreamedToolCallIsRejected() throws Exception {
    try (StubServer server =
        new StubServer(
            index ->
                StubServer.response(
                    200,
                    Map.of("Content-Type", "text/event-stream"),
                    StubServer.sseIncompleteToolCall()))) {
      Fixture fixture = fixture(server);

      assertThatThrownBy(() -> fixture.service.chatStream("s", profile(), request(), null, null))
          .isInstanceOfSatisfying(
              ProviderFailureException.class,
              failure -> {
                ClassifiedProviderFailure classified = failure.classifiedFailure();
                assertThat(classified.category()).isEqualTo(FailureCategory.OUTPUT_TRUNCATED);
                assertThat(classified.reasonCode())
                    .isEqualTo(RecoveryReasonCode.INCOMPLETE_TOOL_CALL);
                assertThat(classified.safeToContinue()).isFalse();
              });

      assertThat(server.requestCount()).isEqualTo(1);
      assertThat(fixture.audits).hasSize(1);
      assertThat(fixture.audits.get(0).success()).isFalse();
      assertThat(fixture.audits.get(0).failureCategory())
          .isEqualTo(FailureCategory.OUTPUT_TRUNCATED);
    }
  }

  private static Fixture fixture(StubServer server) {
    ProvidersProperties properties =
        new ProvidersProperties(
            List.of(
                new ProvidersProperties.Provider(
                    PROVIDER, "openai", "test-key", server.baseUrl())));
    SpringAiProviderErrorClassifier classifier =
        new SpringAiProviderErrorClassifier(
            properties, new SensitiveDataSanitizer(List.of()), Clock.systemUTC());
    RecordingAuditor auditor = new RecordingAuditor();
    SpringAiProviderServiceImpl service =
        new SpringAiProviderServiceImpl(
            new ProviderChatModelFactory().build(properties),
            properties,
            new ToolSchemaAdapter(),
            auditor,
            new ConfiguredModelCapabilityRegistry(properties),
            classifier);
    return new Fixture(service, classifier, auditor.entries);
  }

  private static Profile profile() {
    return new Profile(
        "recovery-http-agent",
        null,
        null,
        new Profile.ProviderRef(PROVIDER, MODEL, null),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        new Profile.Settings(2, 4));
  }

  private static ProviderRequest request() {
    return new ProviderRequest("hello", List.of());
  }

  private record Fixture(
      SpringAiProviderServiceImpl service,
      SpringAiProviderErrorClassifier classifier,
      List<LlmCallAuditEntry> audits) {}

  private static final class RecordingAuditor implements LlmCallAuditor {

    private final List<LlmCallAuditEntry> entries = new CopyOnWriteArrayList<>();

    @Override
    public void record(
        String sessionId,
        String provider,
        String model,
        com.sableos.core.provider.Usage usage,
        boolean success,
        String errorMessage,
        long durationMs) {
      entries.add(
          new LlmCallAuditEntry(
              sessionId, null, 1, provider, model, usage, success, errorMessage, durationMs));
    }

    @Override
    public void record(LlmCallAuditEntry entry) {
      entries.add(entry);
    }
  }

  private static final class StubServer implements AutoCloseable {

    private final HttpServer server;
    private final List<String> requestBodies = new CopyOnWriteArrayList<>();
    private final AtomicInteger requests = new AtomicInteger();

    private StubServer(Responder responder) throws IOException {
      server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
      server.createContext("/", exchange -> handle(exchange, responder));
      server.start();
    }

    private void handle(HttpExchange exchange, Responder responder) throws IOException {
      String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
      requestBodies.add(body);
      Response response = responder.respond(requests.getAndIncrement());
      response.headers().forEach((key, value) -> exchange.getResponseHeaders().set(key, value));
      byte[] payload = response.body().getBytes(StandardCharsets.UTF_8);
      exchange.sendResponseHeaders(response.status(), payload.length);
      exchange.getResponseBody().write(payload);
      exchange.close();
    }

    private String baseUrl() {
      return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private int requestCount() {
      return requests.get();
    }

    @Override
    public void close() {
      server.stop(0);
    }

    private static Response response(int status, Map<String, String> headers, String body) {
      return new Response(status, new LinkedHashMap<>(headers), body);
    }

    private static String sseText(List<String> deltas, String finishReason) throws IOException {
      StringBuilder body = new StringBuilder();
      for (String delta : deltas) {
        ObjectNode chunk = MAPPER.createObjectNode();
        ArrayNode choices = chunk.putArray("choices");
        ObjectNode choice = choices.addObject();
        choice.putObject("delta").put("content", delta);
        choice.putNull("finish_reason");
        body.append("data: ").append(MAPPER.writeValueAsString(chunk)).append("\n\n");
      }
      ObjectNode finalChunk = MAPPER.createObjectNode();
      ArrayNode choices = finalChunk.putArray("choices");
      ObjectNode choice = choices.addObject();
      choice.putObject("delta");
      choice.put("finish_reason", finishReason);
      ObjectNode usage = finalChunk.putObject("usage");
      usage.put("prompt_tokens", 10);
      usage.put("completion_tokens", 4);
      usage.put("total_tokens", 14);
      body.append("data: ").append(MAPPER.writeValueAsString(finalChunk)).append("\n\n");
      body.append("data: [DONE]\n\n");
      return body.toString();
    }

    private static String sseIncompleteToolCall() throws IOException {
      ObjectNode toolChunk = MAPPER.createObjectNode();
      ArrayNode choices = toolChunk.putArray("choices");
      ObjectNode choice = choices.addObject();
      ObjectNode delta = choice.putObject("delta");
      delta.put("content", "半截正文");
      ArrayNode calls = delta.putArray("tool_calls");
      ObjectNode call = calls.addObject();
      call.put("index", 0);
      call.put("id", "call-incomplete");
      call.put("type", "function");
      ObjectNode function = call.putObject("function");
      function.put("name", "write_probe");
      function.put("arguments", "{\"path\":\"a.txt\",\"content\":\"半截");
      choice.putNull("finish_reason");
      ObjectNode finalChunk = MAPPER.createObjectNode();
      ArrayNode finalChoices = finalChunk.putArray("choices");
      ObjectNode finalChoice = finalChoices.addObject();
      finalChoice.putObject("delta");
      finalChoice.put("finish_reason", "length");
      return "data: "
          + MAPPER.writeValueAsString(toolChunk)
          + "\n\n"
          + "data: "
          + MAPPER.writeValueAsString(finalChunk)
          + "\n\ndata: [DONE]\n\n";
    }

    @FunctionalInterface
    private interface Responder {
      Response respond(int index) throws IOException;
    }

    private record Response(int status, Map<String, String> headers, String body) {}
  }
}
