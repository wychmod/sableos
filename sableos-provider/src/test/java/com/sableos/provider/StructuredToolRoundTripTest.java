package com.sableos.provider;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.core.profile.Profile;
import com.sableos.core.provider.ChatMessage;
import com.sableos.core.provider.FinishReason;
import com.sableos.core.provider.LlmCallAuditEntry;
import com.sableos.core.provider.LlmCallAuditor;
import com.sableos.core.provider.ProviderRequest;
import com.sableos.core.provider.ProviderResponse;
import com.sableos.core.provider.ToolCallRequest;
import com.sableos.core.provider.Usage;
import com.sableos.core.tool.SableTool;
import com.sableos.core.tool.ToolResult;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 020 TC-020-01：OpenAI 兼容 wire 协议上的原生双工具往返。
 *
 * <p>本地 {@link HttpServer} 协议桩捕获上游实际收到的 JSON：二轮必须包含 {@code assistant.tool_calls=[call_oa_1,
 * call_oa_2]} 与两条独立 {@code role="tool"} 消息，且 usage 的缓存三态原样透传。
 */
class StructuredToolRoundTripTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  private HttpServer server;
  private final List<JsonNode> captured = new CopyOnWriteArrayList<>();
  private final List<LlmCallAuditEntry> audits = new CopyOnWriteArrayList<>();

  @BeforeEach
  void startServer() throws IOException {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/v1/chat/completions",
        exchange -> {
          JsonNode body = MAPPER.readTree(readBody(exchange));
          captured.add(body);
          boolean secondRound = body.path("messages").toString().contains("\"role\":\"tool\"");
          String response = secondRound ? finalAnswerBody() : toolCallBody();
          byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
          exchange.getResponseHeaders().add("Content-Type", "application/json");
          exchange.sendResponseHeaders(200, bytes.length);
          exchange.getResponseBody().write(bytes);
          exchange.close();
        });
    server.start();
  }

  @AfterEach
  void stopServer() {
    server.stop(0);
  }

  @Test
  @DisplayName("二轮上游 JSON：system → user → assistant(tool_calls) → 两条 role=tool，缓存三态透传")
  void structuredRoundTripKeepsRolesAndPairing() {
    SpringAiProviderServiceImpl service = service();
    Profile profile = profile();
    List<SableTool> tools = List.of(tool("get_weather"), tool("save_memory"));

    ProviderResponse first =
        service.chat(
            "s-1",
            profile,
            ProviderRequest.structured(
                List.of(ChatMessage.system("sys"), ChatMessage.user("查天气并记录")), tools));

    assertThat(first.toolCalls())
        .extracting(ToolCallRequest::id)
        .containsExactly("call_oa_1", "call_oa_2");
    assertThat(first.finishReason()).isEqualTo(FinishReason.TOOL_CALLS);

    ProviderResponse second =
        service.chat(
            "s-1",
            profile,
            ProviderRequest.structured(
                List.of(
                    ChatMessage.system("sys"),
                    ChatMessage.user("查天气并记录"),
                    ChatMessage.assistant("", first.toolCalls()),
                    ChatMessage.toolResult("call_oa_1", "get_weather", "晴 22C"),
                    ChatMessage.toolResult("call_oa_2", "save_memory", "已保存")),
                tools));

    assertThat(second.finishReason()).isEqualTo(FinishReason.STOP);

    JsonNode wire = captured.get(1);
    JsonNode messages = wire.path("messages");
    assertThat(messages.get(0).path("role").asText()).isEqualTo("system");
    assertThat(messages.get(1).path("role").asText()).isEqualTo("user");
    JsonNode assistant = messages.get(2);
    assertThat(assistant.path("role").asText()).isEqualTo("assistant");
    assertThat(assistant.path("tool_calls").get(0).path("id").asText()).isEqualTo("call_oa_1");
    assertThat(assistant.path("tool_calls").get(1).path("id").asText()).isEqualTo("call_oa_2");
    JsonNode toolOne = messages.get(3);
    assertThat(toolOne.path("role").asText()).isEqualTo("tool");
    assertThat(toolOne.path("tool_call_id").asText()).isEqualTo("call_oa_1");
    assertThat(toolOne.path("name").asText()).isEqualTo("get_weather");
    JsonNode toolTwo = messages.get(4);
    assertThat(toolTwo.path("tool_call_id").asText()).isEqualTo("call_oa_2");
    // 两个工具都翻译到了请求里，但没有任何自动执行（本测试没有 ToolExecutor）
    assertThat(wire.path("tools")).hasSize(2);

    // 缓存三态与基础计数：prompt 1000 含 cached 600，绝不重复累计
    Usage usage = second.usage();
    assertThat(usage.promptTokens()).isEqualTo(1000);
    assertThat(usage.completionTokens()).isEqualTo(200);
    assertThat(usage.totalTokens()).isEqualTo(1200);
    assertThat(usage.cacheReadTokens()).isEqualTo(600);
    assertThat(usage.cacheWriteTokens()).isNull();

    // 审计：两轮各一条 success=true，finish_reason 分别 TOOL_CALLS / STOP
    assertThat(audits).hasSize(2);
    assertThat(audits.get(0).finishReason()).isEqualTo(FinishReason.TOOL_CALLS);
    assertThat(audits.get(1).finishReason()).isEqualTo(FinishReason.STOP);
    assertThat(audits.get(1).usage().cacheReadTokens()).isEqualTo(600);
  }

  private SpringAiProviderServiceImpl service() {
    String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    ProvidersProperties properties =
        new ProvidersProperties(
            List.of(new ProvidersProperties.Provider("local", "openai", "k", baseUrl)));
    LlmCallAuditor auditor =
        new LlmCallAuditor() {
          @Override
          public void record(
              String sessionId,
              String provider,
              String model,
              Usage usage,
              boolean success,
              String errorMessage,
              long durationMs) {}

          @Override
          public void record(LlmCallAuditEntry entry) {
            audits.add(entry);
          }
        };
    return new SpringAiProviderServiceImpl(
        Map.of("local", new ProviderChatModelFactory().build(properties).get("local")),
        properties,
        new ToolSchemaAdapter(),
        auditor);
  }

  private static Profile profile() {
    return new Profile(
        "agent",
        null,
        null,
        new Profile.ProviderRef("local", "deepseek-chat", null),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        null);
  }

  private static SableTool tool(String name) {
    return new SableTool() {
      @Override
      public String getName() {
        return name;
      }

      @Override
      public String getDescription() {
        return "tool " + name;
      }

      @Override
      public String getInputSchema() {
        return "{\"type\":\"object\",\"properties\":{\"x\":{\"type\":\"string\"}}}";
      }

      @Override
      public ToolResult execute(JsonNode input) {
        throw new AssertionError("provider 层不得执行工具");
      }
    };
  }

  private static String toolCallBody() {
    return "{\"id\":\"chatcmpl-1\",\"model\":\"deepseek-chat\",\"choices\":[{\"index\":0,"
        + "\"message\":{\"role\":\"assistant\",\"content\":null,\"tool_calls\":["
        + "{\"id\":\"call_oa_1\",\"type\":\"function\",\"function\":{\"name\":\"get_weather\","
        + "\"arguments\":\"{\\\"x\\\":\\\"a\\\"}\"}},"
        + "{\"id\":\"call_oa_2\",\"type\":\"function\",\"function\":{\"name\":\"save_memory\","
        + "\"arguments\":\"{\\\"x\\\":\\\"b\\\"}\"}}]},"
        + "\"finish_reason\":\"tool_calls\"}],"
        + "\"usage\":{\"prompt_tokens\":900,\"completion_tokens\":100,\"total_tokens\":1000,"
        + "\"prompt_tokens_details\":{\"cached_tokens\":0}}}";
  }

  private static String finalAnswerBody() {
    return "{\"id\":\"chatcmpl-2\",\"model\":\"deepseek-chat\",\"choices\":[{\"index\":0,"
        + "\"message\":{\"role\":\"assistant\",\"content\":\"今天晴，已记录。\"},"
        + "\"finish_reason\":\"stop\"}],"
        + "\"usage\":{\"prompt_tokens\":1000,\"completion_tokens\":200,\"total_tokens\":1200,"
        + "\"prompt_tokens_details\":{\"cached_tokens\":600}}}";
  }

  private static String readBody(HttpExchange exchange) throws IOException {
    try (InputStream input = exchange.getRequestBody()) {
      return new String(input.readAllBytes(), StandardCharsets.UTF_8);
    }
  }

  @SuppressWarnings("unused")
  private static List<String> unused() {
    return new ArrayList<>();
  }
}
