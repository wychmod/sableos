package com.sableos.boot;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.cli.SableOsRuntime;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** TC-018-01 对照组、TC-018-02 和 TC-018-05 的服务内验收。 */
@Tag("integration")
@SpringBootTest(
    classes = SableOsRuntime.class,
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class RunEventsIT {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final Path WORKSPACE = tempWorkspace();

  static {
    writeAgent(WORKSPACE.resolve("agents").resolve("mock-agent").resolve("AGENT.md"));
  }

  @DynamicPropertySource
  static void properties(DynamicPropertyRegistry registry) {
    registry.add("workspace.root", WORKSPACE::toString);
    registry.add("sableos.providers[0].name", () -> "mock");
    registry.add("sableos.providers[0].type", () -> "mock");
    registry.add("sableos.security.mode", () -> "enforced");
    registry.add("sableos.security.tokens[0].id", () -> "user-a");
    registry.add("sableos.security.tokens[0].token", () -> "token-a-demo");
    registry.add("sableos.security.tokens[0].type", () -> "USER");
    registry.add("sableos.security.tokens[1].id", () -> "user-b");
    registry.add("sableos.security.tokens[1].token", () -> "token-b-demo");
    registry.add("sableos.security.tokens[1].type", () -> "USER");
  }

  @Autowired private TestRestTemplate rest;

  @Test
  void mockStreamPublishesToolAndTerminalEvents() throws Exception {
    String sessionId = createSession("user-a", "token-a-demo");
    ResponseEntity<String> streamed =
        rest.exchange(
            "/api/v1/sessions/" + sessionId + "/runs/stream",
            HttpMethod.POST,
            new HttpEntity<>(Map.of("content", "记住：流式事实"), headers("token-a-demo")),
            String.class);
    assertThat(streamed.getStatusCode().value()).isEqualTo(200);
    assertThat(streamed.getHeaders().getFirst("X-Run-Id")).startsWith("run_");
    String body = streamed.getBody();
    assertThat(body).contains("event:RUN_ACCEPTED").contains("event:RUN_TERMINAL");
    assertThat(body).contains("event:TOOL_STARTED").contains("event:TOOL_FINISHED");
    assertThat(body).contains("\"streaming\":false");
    assertThat(count(body, "event:RUN_TERMINAL")).isEqualTo(1);
    JsonNode session = get("/api/v1/sessions/" + sessionId, "token-a-demo");
    assertThat(session.path("data").path("messages").toString()).contains("流式事实");
  }

  @Test
  void syncEntryKeepsEnvelopeAndLengthLimit() throws Exception {
    String sessionId = createSession("user-a", "token-a-demo");
    ResponseEntity<String> tooLong =
        rest.exchange(
            "/api/v1/sessions/" + sessionId + "/messages",
            HttpMethod.POST,
            new HttpEntity<>(Map.of("content", "x".repeat(32769)), headers("token-a-demo")),
            String.class);
    assertThat(tooLong.getStatusCode().value()).isEqualTo(400);
    JsonNode error = MAPPER.readTree(tooLong.getBody());
    assertThat(error.has("code")).isTrue();
    assertThat(error.has("message")).isTrue();
    assertThat(error.has("data")).isTrue();
    assertThat(error.has("timestamp")).isTrue();
    assertThat(error.has("traceId")).isTrue();
  }

  @Test
  void anonymousAndOtherUserCannotTouchProtectedRun() throws Exception {
    String sessionId = createSession("user-a", "token-a-demo");
    ResponseEntity<String> anonymous =
        rest.exchange(
            "/api/v1/sessions/" + sessionId + "/runs/stream",
            HttpMethod.POST,
            new HttpEntity<>(Map.of("content", "hi"), jsonOnly()),
            String.class);
    assertThat(anonymous.getStatusCode().value()).isEqualTo(401);
    ResponseEntity<String> other = rest.getForEntity("/api/v1/sessions/" + sessionId, String.class);
    assertThat(other.getStatusCode().value()).isEqualTo(401);
    ResponseEntity<String> forbidden =
        rest.exchange(
            "/api/v1/sessions/" + sessionId,
            HttpMethod.GET,
            new HttpEntity<>(headers("token-b-demo")),
            String.class);
    assertThat(forbidden.getStatusCode().value()).isEqualTo(403);
  }

  @Test
  void syncBoundaryKeepsFiveFieldEnvelope() throws Exception {
    String sessionId = createSession("user-a", "token-a-demo");
    ResponseEntity<String> accepted =
        rest.exchange(
            "/api/v1/sessions/" + sessionId + "/messages",
            HttpMethod.POST,
            new HttpEntity<>(Map.of("content", "记".repeat(32768)), headers("token-a-demo")),
            String.class);
    assertThat(accepted.getStatusCode().value()).isEqualTo(200);
    JsonNode body = MAPPER.readTree(accepted.getBody());
    assertThat(body.path("code").asInt()).isZero();
    assertThat(body.has("message")).isTrue();
    assertThat(body.path("data").path("reply").asText()).contains("已记住");
    assertThat(body.has("timestamp")).isTrue();
    assertThat(body.has("traceId")).isTrue();
  }

  @Test
  void protectedRunRejectsAnonymousAndOtherUserOnEveryEntry() throws Exception {
    String sessionId = createSession("user-a", "token-a-demo");
    String runId = stream(sessionId, "记住：权限", "token-a-demo").getHeaders().getFirst("X-Run-Id");
    assertAnonymous(sessionId, runId);
    assertOtherUser(sessionId, runId);
    HttpHeaders forged = headers("token-b-demo");
    forged.set("X-User-Id", "user-a");
    ResponseEntity<String> created =
        rest.exchange(
            "/api/v1/sessions",
            HttpMethod.POST,
            new HttpEntity<>(Map.of("profile", "mock-agent", "userId", "user-a"), forged),
            String.class);
    assertThat(MAPPER.readTree(created.getBody()).path("data").path("id").asText())
        .isEqualTo("web:user-b:mock-agent");
  }

  @Test
  void streamRedactsCredentialAndStatusQueryDoesNotReplay() throws Exception {
    String sessionId = createSession("user-a", "token-a-demo");
    String secret = "sk-test-secret-1234567890abcdef";
    ResponseEntity<String> streamed = stream(sessionId, "记住：" + secret, "token-a-demo");
    assertThat(streamed.getBody()).doesNotContain(secret);
    assertThat(streamed.getBody()).contains("[REDACTED]");
    String runId = streamed.getHeaders().getFirst("X-Run-Id");
    JsonNode before = audit(runId);
    int calls = before.path("data").path("llmCalls").size();
    JsonNode status = get("/api/v1/runs/" + runId, "token-a-demo");
    assertThat(status.path("data").path("terminal").asBoolean()).isTrue();
    assertThat(status.path("data").path("status").asText()).isEqualTo("COMPLETED");
    assertThat(audit(runId).path("data").path("llmCalls").size()).isEqualTo(calls);
  }

  @Test
  void twoRunsWithTheSameTraceStayIsolated() throws Exception {
    String sessionId = createSession("user-a", "token-a-demo");
    HttpHeaders traced = headers("token-a-demo");
    traced.set("traceparent", "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01");
    ResponseEntity<String> first = stream(sessionId, "记住：第一次", traced);
    ResponseEntity<String> second = stream(sessionId, "记住：第二次", traced);
    String run1 = first.getHeaders().getFirst("X-Run-Id");
    String run2 = second.getHeaders().getFirst("X-Run-Id");
    assertThat(run1).isNotEqualTo(run2);
    JsonNode audit1 = audit(run1).path("data");
    JsonNode audit2 = audit(run2).path("data");
    assertThat(audit1.path("traceId").asText()).isEqualTo("4bf92f3577b34da6a3ce929d0e0e4736");
    assertThat(audit2.path("traceId").asText()).isEqualTo(audit1.path("traceId").asText());
    assertThat(audit1.path("sessionId").asText()).isEqualTo(sessionId);
    assertThat(ids(audit1.path("llmCalls")))
        .doesNotContainAnyElementsOf(ids(audit2.path("llmCalls")));
    assertThat(audit1.path("toolInvocations").size()).isGreaterThan(0);
    assertThat(audit1.path("toolInvocations").get(0).path("toolCallId").asText())
        .isEqualTo("mock-call-1");
    assertThat(audit1.path("toolInvocations").get(0).path("runId").asText()).isEqualTo(run1);
    audit2
        .path("toolInvocations")
        .forEach(tool -> assertThat(tool.path("runId").asText()).isEqualTo(run2));
  }

  @Test
  void preHandshakeErrorsKeepFiveFieldEnvelopeUnderSseAccept() throws Exception {
    // 回归：SSE 端点的正常客户端只声明 Accept: text/event-stream。异常处理器若让 MVC 自行协商 Content-Type，
    // 会因找不到可产出的 text/event-stream 抛 HttpMediaTypeNotAcceptableException，最终变成 500 空体。
    String sessionId = createSession("user-a", "token-a-demo");

    assertFiveFieldError(
        "/api/v1/sessions/" + sessionId + "/runs/stream",
        Map.of("content", "x".repeat(32_769)),
        sseHeaders("token-a-demo"),
        400);

    assertFiveFieldError(
        "/api/v1/sessions/web:user-a:missing/runs/stream",
        Map.of("content", "hi"),
        sseHeaders("token-a-demo"),
        404);

    assertFiveFieldError(
        "/api/v1/agents/missing-agent/session/runs/stream",
        Map.of("content", "hi"),
        sseHeaders("token-a-demo"),
        404);

    assertFiveFieldError(
        "/api/v1/sessions/" + sessionId + "/runs/stream",
        Map.of("content", "hi"),
        sseHeaders(null),
        401);

    assertFiveFieldError(
        "/api/v1/sessions/" + sessionId + "/runs/stream",
        Map.of("content", "hi"),
        sseHeaders("token-b-demo"),
        403);

    ResponseEntity<String> runEvents =
        rest.exchange(
            "/api/v1/runs/run_missing/events",
            HttpMethod.GET,
            new HttpEntity<>(sseHeaders(null)),
            String.class);
    assertThat(runEvents.getStatusCode().value()).isEqualTo(401);
    assertThat(MAPPER.readTree(runEvents.getBody()).path("code").asInt()).isEqualTo(401);
  }

  @Test
  void fixedConsoleSessionIsSharedAcrossAuthenticatedPrincipals() throws Exception {
    // 回归：固定控制台会话 admin:console:<agent> 不得被第一个登录用户私有化，否则第二个用户永远 403。
    assertThat(
            get("/api/v1/agents/mock-agent/session", "token-a-demo")
                .path("data")
                .path("id")
                .asText())
        .isEqualTo("admin:console:mock-agent");

    JsonNode forUserB = get("/api/v1/agents/mock-agent/session", "token-b-demo");
    assertThat(forUserB.path("data").path("id").asText()).isEqualTo("admin:console:mock-agent");

    ResponseEntity<String> streamedByB =
        rest.exchange(
            "/api/v1/agents/mock-agent/session/runs/stream",
            HttpMethod.POST,
            new HttpEntity<>(Map.of("content", "记住：共享"), sseHeaders("token-b-demo")),
            String.class);
    assertThat(streamedByB.getStatusCode().value()).isEqualTo(200);
    String runId = streamedByB.getHeaders().getFirst("X-Run-Id");
    assertThat(runId).startsWith("run_");

    // 运行级隔离不因共享会话放宽：A 不能取消 B 发起的运行。
    ResponseEntity<String> cancelByA =
        rest.exchange(
            "/api/v1/runs/" + runId + "/cancel",
            HttpMethod.POST,
            new HttpEntity<>(headers("token-a-demo")),
            String.class);
    assertThat(cancelByA.getStatusCode().value()).isEqualTo(403);
  }

  private void assertFiveFieldError(
      String path, Object body, HttpHeaders headers, int expectedStatus) throws Exception {
    ResponseEntity<String> response =
        rest.exchange(
            path,
            HttpMethod.POST,
            new HttpEntity<>(body, withJsonContentType(headers)),
            String.class);
    assertThat(response.getStatusCode().value()).isEqualTo(expectedStatus);
    assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_JSON);
    JsonNode error = MAPPER.readTree(response.getBody());
    assertThat(error.path("code").asInt()).isEqualTo(expectedStatus);
    assertThat(error.has("message")).isTrue();
    assertThat(error.has("data")).isTrue();
    assertThat(error.has("timestamp")).isTrue();
    assertThat(error.has("traceId")).isTrue();
  }

  private static HttpHeaders withJsonContentType(HttpHeaders source) {
    HttpHeaders copy = new HttpHeaders();
    copy.putAll(source);
    copy.setContentType(MediaType.APPLICATION_JSON);
    return copy;
  }

  private static HttpHeaders sseHeaders(String token) {
    HttpHeaders headers = new HttpHeaders();
    headers.setContentType(MediaType.APPLICATION_JSON);
    headers.setAccept(List.of(MediaType.TEXT_EVENT_STREAM));
    if (token != null) {
      headers.setBearerAuth(token);
    }
    return headers;
  }

  private ResponseEntity<String> stream(String sessionId, String content, String token) {
    return stream(sessionId, content, headers(token));
  }

  private ResponseEntity<String> stream(String sessionId, String content, HttpHeaders headers) {
    ResponseEntity<String> streamed =
        rest.exchange(
            "/api/v1/sessions/" + sessionId + "/runs/stream",
            HttpMethod.POST,
            new HttpEntity<>(Map.of("content", content), headers),
            String.class);
    assertThat(streamed.getStatusCode().value()).isEqualTo(200);
    return streamed;
  }

  private JsonNode audit(String runId) throws Exception {
    return get("/api/v1/runs/" + runId + "/audit", "token-a-demo");
  }

  private void assertAnonymous(String sessionId, String runId) {
    assertThat(call("/api/v1/runs/" + runId, HttpMethod.GET, jsonOnly())).isEqualTo(401);
    assertThat(call("/api/v1/runs/" + runId + "/events", HttpMethod.GET, jsonOnly()))
        .isEqualTo(401);
    assertThat(call("/api/v1/runs/" + runId + "/audit", HttpMethod.GET, jsonOnly())).isEqualTo(401);
    assertThat(call("/api/v1/runs/" + runId + "/cancel", HttpMethod.POST, jsonOnly()))
        .isEqualTo(401);
    assertThat(call("/api/v1/sessions/" + sessionId, HttpMethod.GET, jsonOnly())).isEqualTo(401);
    assertThat(call("/api/v1/sessions/" + sessionId + "/messages", HttpMethod.POST, jsonOnly()))
        .isEqualTo(401);
    assertThat(call("/api/v1/sessions/" + sessionId, HttpMethod.DELETE, jsonOnly())).isEqualTo(401);
    ResponseEntity<String> listed =
        rest.exchange(
            "/api/v1/sessions", HttpMethod.GET, new HttpEntity<>(jsonOnly()), String.class);
    assertThat(listed.getBody()).doesNotContain(sessionId);
  }

  private void assertOtherUser(String sessionId, String runId) {
    HttpHeaders other = headers("token-b-demo");
    assertThat(call("/api/v1/runs/" + runId, HttpMethod.GET, other)).isEqualTo(403);
    assertThat(call("/api/v1/runs/" + runId + "/events", HttpMethod.GET, other)).isEqualTo(403);
    assertThat(call("/api/v1/runs/" + runId + "/audit", HttpMethod.GET, other)).isEqualTo(403);
    assertThat(call("/api/v1/runs/" + runId + "/cancel", HttpMethod.POST, other)).isEqualTo(403);
    assertThat(call("/api/v1/sessions/" + sessionId, HttpMethod.GET, other)).isEqualTo(403);
    assertThat(call("/api/v1/sessions/" + sessionId + "/messages", HttpMethod.POST, other))
        .isEqualTo(403);
    assertThat(call("/api/v1/sessions/" + sessionId, HttpMethod.DELETE, other)).isEqualTo(403);
    ResponseEntity<String> listed =
        rest.exchange("/api/v1/sessions", HttpMethod.GET, new HttpEntity<>(other), String.class);
    assertThat(listed.getStatusCode().value()).isEqualTo(200);
    assertThat(listed.getBody()).doesNotContain(sessionId);
  }

  private int call(String path, HttpMethod method, HttpHeaders headers) {
    Object body = method == HttpMethod.POST ? Map.of("content", "hi") : null;
    return rest.exchange(path, method, new HttpEntity<>(body, headers), String.class)
        .getStatusCode()
        .value();
  }

  private static java.util.List<Long> ids(JsonNode calls) {
    java.util.List<Long> values = new java.util.ArrayList<>();
    calls.forEach(call -> values.add(call.path("id").asLong()));
    return values;
  }

  private String createSession(String userId, String token) throws Exception {
    ResponseEntity<String> created =
        rest.exchange(
            "/api/v1/sessions",
            HttpMethod.POST,
            new HttpEntity<>(
                Map.of("profile", "mock-agent", "userId", "forged", "newConversation", true),
                headers(token)),
            String.class);
    assertThat(created.getStatusCode().value()).isEqualTo(200);
    String id = MAPPER.readTree(created.getBody()).path("data").path("id").asText();
    assertThat(id).startsWith("web:" + userId + ":mock-agent:");
    assertThat(id).doesNotContain("forged");
    return id;
  }

  private JsonNode get(String path, String token) throws Exception {
    ResponseEntity<String> response =
        rest.exchange(path, HttpMethod.GET, new HttpEntity<>(headers(token)), String.class);
    assertThat(response.getStatusCode().value()).isEqualTo(200);
    return MAPPER.readTree(response.getBody());
  }

  private static HttpHeaders headers(String token) {
    HttpHeaders headers = jsonOnly();
    headers.setBearerAuth(token);
    return headers;
  }

  private static HttpHeaders jsonOnly() {
    HttpHeaders headers = new HttpHeaders();
    headers.setContentType(MediaType.APPLICATION_JSON);
    return headers;
  }

  private static int count(String body, String token) {
    int found = 0;
    int index = 0;
    while (index >= 0) {
      index = body.indexOf(token, index);
      if (index < 0) {
        break;
      }
      found++;
      index += token.length();
    }
    return found;
  }

  private static Path tempWorkspace() {
    try {
      return Files.createTempDirectory("sableos-018");
    } catch (Exception ex) {
      throw new IllegalStateException(ex);
    }
  }

  private static void writeAgent(Path file) {
    try {
      Files.createDirectories(file.getParent());
      Files.writeString(
          file,
          """
          ---
          name: mock-agent
          description: 018
          provider:
            name: mock
            model: mock-model
          tools:
            - save_memory
          settings:
            max_iterations: 4
          ---
          记住用户说的话。
          """);
    } catch (Exception ex) {
      throw new IllegalStateException(ex);
    }
  }
}
