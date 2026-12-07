package com.sableos.boot.preflight;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sableos.cli.SableOsRuntime;
import com.sableos.core.profile.Profile;
import com.sableos.core.profile.ProfileContext;
import com.sableos.core.profile.ProfileRegistry;
import com.sableos.core.provider.ToolCallRequest;
import com.sableos.core.run.RunContext;
import com.sableos.core.run.RunCoordinator;
import com.sableos.core.run.RunMode;
import com.sableos.core.session.Session;
import com.sableos.core.session.SessionManager;
import com.sableos.core.session.SessionMessage;
import com.sableos.core.tool.SableTool;
import com.sableos.core.tool.ToolExecutionAttributes;
import com.sableos.core.tool.ToolExecutor;
import com.sableos.core.tool.ToolResult;
import com.sableos.core.trace.TraceContext;
import com.sableos.core.trace.TraceParent;
import com.sableos.storage.ToolInvocation;
import com.sableos.storage.ToolInvocationRepository;
import com.sableos.tool.ToolRegistry;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * 030 / TC-030-01~04：试跑端到端验收（真 HTTP + 真 SQLite/Flyway V18 + 真 ReAct/ToolExecutor/审计）。
 *
 * <p>模型与天气源由本地脚本化 OpenAI 兼容桩提供，两个接收器分别代表正式与隔离测试目标；所有断言都通过 REST 报告、018 审计与真实数据库行核对，不依赖外网与真实密钥。
 */
@SpringBootTest(
    classes = SableOsRuntime.class,
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Tag("integration")
class AgentPreflightIT {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final Path WORKSPACE = tempWorkspace();

  private static final String ADMIN_TOKEN = "it-preflight-admin-token";
  private static final String ADMIN_ID = "it-preflight-admin";
  private static final String OUTSIDER_TOKEN = "it-preflight-outsider-token";
  private static final String OUTSIDER_ID = "it-preflight-outsider";
  private static final String VIEWER_TOKEN = "it-preflight-viewer-token";
  private static final String VIEWER_ID = "it-preflight-viewer";
  private static final String SCOPED_ADMIN_TOKEN = "it-preflight-scoped-admin-token";
  private static final String SCOPED_ADMIN_ID = "it-preflight-scoped-admin";
  private static final String AGENT_ADMIN_TOKEN = "it-preflight-agent-admin-token";
  private static final String AGENT_ADMIN_ID = "it-preflight-agent-admin";

  private static final String HOOK_NAME = "it-preflight-outbound";
  private static final String TOOL_WRITE_PROBE = "write_probe";
  private static final String TOOL_UNKNOWN = "mcp_side_effect";

  private static final String WEATHER_REPORT = "北京今日晴，气温 8°C（固定数据源）。";
  private static final String UNREACHABLE_REPORT = "不可达接收器试跑正文。";
  private static final String DUPLICATE_REPORT = "与正式目标重合的试跑正文。";
  private static final String FINAL_WEATHER = "（桩模型）天气试跑完成，正文以通知预览为准。";

  private static final AtomicInteger PROD_HITS = new AtomicInteger();
  private static final List<String> PROD_BODIES = new CopyOnWriteArrayList<>();
  private static final AtomicInteger TEST_HITS = new AtomicInteger();
  private static final List<String> TEST_BODIES = new CopyOnWriteArrayList<>();

  private static final HttpServer PROD_RECEIVER = startReceiver(PROD_HITS, PROD_BODIES);
  private static final HttpServer TEST_RECEIVER = startReceiver(TEST_HITS, TEST_BODIES);
  private static final HttpServer STUB = startStub();

  private static final String PROD_URL = receiverUrl(PROD_RECEIVER);
  private static final String TEST_URL = receiverUrl(TEST_RECEIVER);
  private static final String UNREACHABLE_URL = "http://127.0.0.1:1/preflight-unreachable";
  private static final String STUB_BASE_URL = "http://127.0.0.1:" + STUB.getAddress().getPort();
  private static final String WEATHER_URL = STUB_BASE_URL + "/weather";

  static {
    writeAgent("weather-daily", "http_get,notify");
    writeAgent("side-effects", "http_get," + TOOL_WRITE_PROBE + "," + TOOL_UNKNOWN);
    writeAgent("weather-failure", "http_get");
    writeAgent("weather-cancel", "");
  }

  @DynamicPropertySource
  static void overrideProperties(DynamicPropertyRegistry registry) {
    registry.add("workspace.root", WORKSPACE::toString);
    registry.add("sableos.providers[0].name", () -> "stub");
    registry.add("sableos.providers[0].type", () -> "openai");
    registry.add("sableos.providers[0].base-url", () -> STUB_BASE_URL);
    registry.add("sableos.providers[0].api-key", () -> "stub-key");
    // 关闭真实增量：走同步 OpenAI 兼容调用，桩只需返回标准 chat.completion JSON。
    registry.add("sableos.providers[0].models[stub-model].supports-streaming-text", () -> "false");
    registry.add("sableos.security.mode", () -> "enforced");
    registry.add("sableos.security.tokens[0].id", () -> ADMIN_ID);
    registry.add("sableos.security.tokens[0].token", () -> ADMIN_TOKEN);
    registry.add("sableos.security.tokens[0].type", () -> "ADMIN");
    registry.add("sableos.security.tokens[1].id", () -> OUTSIDER_ID);
    registry.add("sableos.security.tokens[1].token", () -> OUTSIDER_TOKEN);
    registry.add("sableos.security.tokens[1].type", () -> "USER");
    registry.add("sableos.security.tokens[1].allowed-agents[0]", () -> "other-agent");
    registry.add("sableos.security.tokens[2].id", () -> VIEWER_ID);
    registry.add("sableos.security.tokens[2].token", () -> VIEWER_TOKEN);
    registry.add("sableos.security.tokens[2].type", () -> "USER");
    registry.add("sableos.security.tokens[2].allowed-agents[0]", () -> "weather-daily");
    registry.add("sableos.security.tokens[3].id", () -> SCOPED_ADMIN_ID);
    registry.add("sableos.security.tokens[3].token", () -> SCOPED_ADMIN_TOKEN);
    registry.add("sableos.security.tokens[3].type", () -> "ADMIN");
    registry.add("sableos.security.tokens[3].allowed-agents[0]", () -> "weather-daily");
    registry.add("sableos.security.tokens[4].id", () -> AGENT_ADMIN_ID);
    registry.add("sableos.security.tokens[4].token", () -> AGENT_ADMIN_TOKEN);
    registry.add("sableos.security.tokens[4].type", () -> "USER");
    registry.add("sableos.security.tokens[4].roles[0]", () -> "AGENT_ADMIN");
    registry.add("sableos.security.tokens[4].allowed-agents[0]", () -> "weather-daily");
    registry.add("http.allowed_domains[0]", () -> "127.0.0.1");
    registry.add("sableos.preflight.read-allowlist[0]", () -> "http_get");
    registry.add("sableos.preflight.http-get-allowed-urls[0]", () -> WEATHER_URL);
    registry.add("sableos.preflight.test-delivery-enabled", () -> "true");
    registry.add("sableos.preflight.test-targets[weather-daily][0].channel", () -> "primary");
    registry.add("sableos.preflight.test-targets[weather-daily][0].alias", () -> "test-receiver");
    registry.add("sableos.preflight.test-targets[weather-daily][0].url", () -> TEST_URL);
    registry.add("sableos.preflight.test-targets[weather-daily][1].channel", () -> "secondary");
    registry.add(
        "sableos.preflight.test-targets[weather-daily][1].alias", () -> "unreachable-receiver");
    registry.add("sableos.preflight.test-targets[weather-daily][1].url", () -> UNREACHABLE_URL);
    registry.add("sableos.preflight.test-targets[weather-daily][2].channel", () -> "duplicate");
    registry.add(
        "sableos.preflight.test-targets[weather-daily][2].alias", () -> "duplicate-target");
    registry.add("sableos.preflight.test-targets[weather-daily][2].url", () -> PROD_URL);
    registry.add("sableos.preflight.test-targets[side-effects][0].channel", () -> "primary");
    registry.add("sableos.preflight.test-targets[side-effects][0].alias", () -> "test-receiver");
    registry.add("sableos.preflight.test-targets[side-effects][0].url", () -> TEST_URL);
  }

  @AfterAll
  static void stopServers() {
    STUB.stop(0);
    TEST_RECEIVER.stop(0);
    PROD_RECEIVER.stop(0);
  }

  @Autowired private TestRestTemplate rest;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private ToolRegistry toolRegistry;
  @Autowired private ToolExecutor toolExecutor;
  @Autowired private RunCoordinator runCoordinator;
  @Autowired private SessionManager sessionManager;
  @Autowired private ProfileRegistry profileRegistry;
  @Autowired private ToolInvocationRepository toolInvocationRepository;

  private final AtomicInteger probeExecutions = new AtomicInteger();

  @BeforeEach
  void registerProbeTools() {
    probeExecutions.set(0);
    if (toolRegistry.find(TOOL_WRITE_PROBE) == null) {
      toolRegistry.register(
          new CountingTool(
              TOOL_WRITE_PROBE, ToolExecutionAttributes.WRITE_SERIAL, probeExecutions));
    }
    if (toolRegistry.find(TOOL_UNKNOWN) == null) {
      toolRegistry.register(
          new CountingTool(
              TOOL_UNKNOWN, ToolExecutionAttributes.DEFAULT_UNKNOWN, new AtomicInteger()));
    }
    PROD_HITS.set(0);
    PROD_BODIES.clear();
    TEST_HITS.set(0);
    TEST_BODIES.clear();
  }

  @Test
  @DisplayName("TC-030-01 日报试跑只向隔离测试接收器投递一次，正式边界零写入")
  void weatherPreviewDeliversOnlyToTheTestReceiver() throws Exception {
    ensureChannel("primary");
    int formalSessions =
        count(
            "SELECT count(*) FROM sessions WHERE profile_name=? AND channel<>'preflight'",
            "weather-daily");
    int memory = count("SELECT count(*) FROM memory_entries WHERE profile_name=?", "weather-daily");
    int schedules =
        count("SELECT count(*) FROM scheduled_tasks WHERE profile_name=?", "weather-daily");
    int normalRuns =
        count(
            "SELECT count(*) FROM runs WHERE profile_name=? AND mode<>'PREFLIGHT'",
            "weather-daily");

    Started started = startPreflight("weather-daily", "SCN-WEATHER-01 请生成天气日报");
    assertThat(started.sessionId()).startsWith("preflight:");
    assertThat(started.configVersion()).startsWith("cfg_");

    JsonNode report = awaitTerminal("weather-daily", started.runId());
    assertThat(report.path("status").asText()).isEqualTo("COMPLETED");
    assertThat(report.path("mode").asText()).isEqualTo("PREFLIGHT");
    assertThat(report.path("sessionId").asText()).isEqualTo(started.sessionId());
    assertThat(report.path("config").path("version").asText()).startsWith("cfg_");
    assertThat(report.path("config").path("source").asText()).isEqualTo("REGISTERED");
    assertThat(report.path("previewText").asText()).isEqualTo(WEATHER_REPORT);
    assertThat(report.path("previewText").asText()).contains("晴").contains("8");
    assertThat(report.path("sources").toString()).contains("http_get").contains("READ");
    assertThat(report.path("plannedChannels").toString()).contains("primary");
    assertThat(report.path("testDelivery").path("status").asText()).isEqualTo("DELIVERED");
    assertThat(report.path("testDelivery").path("targetAlias").asText()).isEqualTo("test-receiver");
    assertThat(toolSteps(report)).containsKey("http_get");
    assertThat(toolSteps(report).get("http_get").path("executionMode").asText()).isEqualTo("REAL");

    assertThat(TEST_HITS.get()).isEqualTo(1);
    assertThat(TEST_BODIES).hasSize(1);
    assertThat(MAPPER.readTree(TEST_BODIES.get(0)).path("content").asText())
        .isEqualTo(WEATHER_REPORT);
    assertThat(PROD_HITS.get()).isZero();
    assertThat(PROD_BODIES).isEmpty();

    Session session = sessionManager.get(started.sessionId()).orElseThrow();
    assertThat(lastAssistant(session)).isEqualTo(FINAL_WEATHER);
    assertThat(report.path("previewText").asText()).isNotEqualTo(lastAssistant(session));

    assertThat(
            count(
                "SELECT count(*) FROM sessions WHERE profile_name=? AND channel<>'preflight'",
                "weather-daily"))
        .isEqualTo(formalSessions);
    assertThat(count("SELECT count(*) FROM memory_entries WHERE profile_name=?", "weather-daily"))
        .isEqualTo(memory);
    assertThat(count("SELECT count(*) FROM scheduled_tasks WHERE profile_name=?", "weather-daily"))
        .isEqualTo(schedules);
    assertThat(
            count(
                "SELECT count(*) FROM runs WHERE profile_name=? AND mode<>'PREFLIGHT'",
                "weather-daily"))
        .isEqualTo(normalRuns);
  }

  @Test
  @DisplayName("TC-030-02 写入、未知副作用与外发 Hook 隔离，异常/重合接收器不误投正式目标")
  void unknownWritesAndOutboundHooksRemainIsolated() throws Exception {
    ensureChannel("primary");
    ensureChannel("secondary");
    ensureChannel("duplicate");
    ensureOutboundHook();

    Started side = startPreflight("side-effects", "SCN-SIDE-01 触发写入、未知工具与外发 Hook");
    JsonNode sideReport = awaitTerminal("side-effects", side.runId());
    assertThat(sideReport.path("status").asText()).isEqualTo("COMPLETED");
    Map<String, JsonNode> steps = toolSteps(sideReport);
    assertThat(steps).containsKeys("http_get", TOOL_WRITE_PROBE, TOOL_UNKNOWN);
    assertThat(steps.get("http_get").path("executionMode").asText()).isEqualTo("REAL");
    assertThat(steps.get("http_get").path("success").asBoolean()).isTrue();
    assertThat(steps.get(TOOL_WRITE_PROBE).path("executionMode").asText()).isEqualTo("SKIPPED");
    assertThat(steps.get(TOOL_UNKNOWN).path("executionMode").asText()).isEqualTo("SKIPPED");
    assertThat(probeExecutions.get()).isZero();
    assertThat(sideReport.path("testDelivery").path("status").asText()).isEqualTo("NOT_REQUESTED");
    JsonNode hookStep = null;
    for (JsonNode step : sideReport.path("hookSteps")) {
      if (HOOK_NAME.equals(step.path("hookName").asText())) {
        hookStep = step;
      }
    }
    assertThat(hookStep).as("外发 Hook 审计步骤").isNotNull();
    assertThat(hookStep.path("executionMode").asText()).isEqualTo("SIMULATED");
    assertThat(hookStep.path("status").asText()).isEqualTo("SIMULATED");
    assertThat(hookStep.path("toolCallId").asText()).isNotBlank();
    assertThat(PROD_HITS.get()).isZero();
    assertThat(TEST_HITS.get()).isZero();

    Started unreachable = startPreflight("weather-daily", "SCN-UNREACH-01 测试接收器不可达");
    JsonNode unreachableReport = awaitTerminal("weather-daily", unreachable.runId());
    assertThat(unreachableReport.path("status").asText()).isEqualTo("COMPLETED");
    assertThat(unreachableReport.path("previewText").asText()).isEqualTo(UNREACHABLE_REPORT);
    assertThat(unreachableReport.path("testDelivery").path("status").asText()).isEqualTo("FAILED");
    assertThat(unreachableReport.path("testDelivery").path("reason").asText())
        .isEqualTo("TEST_RECEIVER_UNAVAILABLE");
    assertThat(unreachableReport.path("testDelivery").path("targetAlias").asText())
        .isEqualTo("unreachable-receiver");
    assertThat(PROD_HITS.get()).isZero();
    assertThat(TEST_HITS.get()).isZero();

    Started duplicate = startPreflight("weather-daily", "SCN-DUP-01 测试接收器与正式目标重合");
    JsonNode duplicateReport = awaitTerminal("weather-daily", duplicate.runId());
    assertThat(duplicateReport.path("status").asText()).isEqualTo("COMPLETED");
    assertThat(duplicateReport.path("previewText").asText()).isEqualTo(DUPLICATE_REPORT);
    assertThat(duplicateReport.path("testDelivery").path("status").asText()).isEqualTo("FAILED");
    assertThat(duplicateReport.path("testDelivery").path("reason").asText())
        .isEqualTo("TEST_TARGET_NOT_ISOLATED");
    assertThat(duplicateReport.path("testDelivery").path("targetAlias").asText())
        .isEqualTo("duplicate-target");
    assertThat(PROD_HITS.get()).isZero();
    assertThat(TEST_HITS.get()).isZero();
  }

  @Test
  @DisplayName("TC-030-03 失败、取消与超时各自唯一终态，同 traceId 正式运行不混入报告")
  void failedAndCancelledRunsKeepOnlyTheirOwnAudit() throws Exception {
    ensureChannel("primary");

    Started failure = startPreflight("weather-failure", "SCN-FAIL-01 读取完成后模型失败");
    JsonNode failureReport = awaitTerminal("weather-failure", failure.runId());
    assertThat(failureReport.path("status").asText()).isEqualTo("FAILED");
    assertThat(failureReport.path("traceId").asText()).isNotBlank();
    String traceId = failureReport.path("traceId").asText();
    Map<String, JsonNode> failureSteps = toolSteps(failureReport);
    assertThat(failureSteps).containsKey("http_get");
    String preflightCallId = failureSteps.get("http_get").path("toolCallId").asText();
    assertThat(failureSteps.get("http_get").path("executionMode").asText()).isEqualTo("REAL");
    assertThat(failureSteps.get("http_get").path("success").asBoolean()).isTrue();

    JsonNode audit = get("/api/v1/runs/" + failure.runId() + "/audit", ADMIN_TOKEN).path("data");
    assertThat(audit.path("toolInvocations").toString()).contains(preflightCallId);
    assertThat(audit.path("llmCalls").toString()).contains("\"success\":false");

    String formalSession = sessionManager.getOrCreate("web", ADMIN_ID, "weather-daily").id();
    String formalRunId =
        runCoordinator.accept(
            new RunCoordinator.Request(
                formalSession,
                "weather-daily",
                "preflight-it",
                RunMode.NORMAL,
                ADMIN_ID,
                traceId,
                Duration.ofSeconds(30),
                null));
    try {
      executeFormalWeatherRead(formalRunId, formalSession, traceId);
    } finally {
      runCoordinator.complete(formalRunId);
    }
    Optional<ToolInvocation> formalCall =
        toolInvocationRepository.findByRunIdAndToolCallId(formalRunId, "formal-call-1").stream()
            .findFirst();
    assertThat(formalCall).isPresent();
    assertThat(formalCall.orElseThrow().getTraceId()).isEqualTo(traceId);
    assertThat(awaitTerminal("weather-failure", failure.runId()).toString())
        .doesNotContain("formal-call-1");
    assertThat(toolInvocationRepository.findByRunIdAndToolCallId(failure.runId(), "formal-call-1"))
        .isEmpty();

    Started cancelled = startPreflight("weather-cancel", "SCN-CANCEL-01 在途取消");
    JsonNode cancelResponse =
        post("/api/v1/runs/" + cancelled.runId() + "/cancel", null, ADMIN_TOKEN);
    assertThat(cancelResponse.path("data").path("status").asText()).isEqualTo("CANCELLED");
    JsonNode cancelReport = awaitTerminal("weather-cancel", cancelled.runId());
    assertThat(cancelReport.path("status").asText()).isEqualTo("CANCELLED");
    assertThat(cancelReport.path("terminalReason").asText()).isEqualTo("USER_CANCELLED");

    Started timedOut = startPreflight("weather-cancel", "SCN-TIMEOUT-01 超时收敛");
    runCoordinator.timeout(timedOut.runId());
    JsonNode timeoutReport = awaitTerminal("weather-cancel", timedOut.runId());
    assertThat(timeoutReport.path("status").asText()).isEqualTo("TIMED_OUT");
    assertThat(timeoutReport.path("terminalReason").asText()).isEqualTo("DEADLINE_EXCEEDED");
    // 三个运行的终态互不覆盖。
    assertThat(awaitTerminal("weather-failure", failure.runId()).path("status").asText())
        .isEqualTo("FAILED");
  }

  @Test
  @DisplayName("TC-030-04 入口拒绝匿名/越权/草稿，报告与运行操作逐次重新校验")
  void rejectsUnauthenticatedAndOutOfScopeOperators() throws Exception {
    ensureChannel("primary");
    int runsBefore = count("SELECT count(*) FROM preflight_runs");
    int sessionsBefore = count("SELECT count(*) FROM sessions WHERE channel='preflight'");
    String agentBefore = readAgentFile("weather-daily");

    ResponseEntity<String> anonymous =
        postRaw("/api/v1/agents/weather-daily/preflights", Map.of("message", "SCN-AUTHZ-00"), null);
    assertThat(anonymous.getStatusCode().value()).isEqualTo(401);
    ResponseEntity<String> outsider =
        postRaw(
            "/api/v1/agents/weather-daily/preflights",
            Map.of("message", "SCN-AUTHZ-00"),
            OUTSIDER_TOKEN);
    assertThat(outsider.getStatusCode().value()).isEqualTo(403);
    ResponseEntity<String> viewer =
        postRaw(
            "/api/v1/agents/weather-daily/preflights",
            Map.of("message", "SCN-AUTHZ-00"),
            VIEWER_TOKEN);
    assertThat(viewer.getStatusCode().value()).isEqualTo(403);
    ResponseEntity<String> draft =
        postRaw(
            "/api/v1/agents/weather-daily/preflights",
            Map.of("message", "SCN-AUTHZ-00", "draft", true),
            ADMIN_TOKEN);
    assertThat(draft.getStatusCode().value()).isEqualTo(400);

    assertThat(count("SELECT count(*) FROM preflight_runs")).isEqualTo(runsBefore);
    assertThat(count("SELECT count(*) FROM sessions WHERE channel='preflight'"))
        .isEqualTo(sessionsBefore);
    assertThat(TEST_HITS.get()).isZero();
    assertThat(readAgentFile("weather-daily")).isEqualTo(agentBefore);

    Started started = startPreflight("weather-daily", "SCN-AUTHZ-01 授权边界复核");
    int runsAfterStart = count("SELECT count(*) FROM preflight_runs");
    assertThat(runsAfterStart).isEqualTo(runsBefore + 1);

    assertThat(
            getStatus("/api/v1/agents/weather-daily/preflights/" + started.runId(), OUTSIDER_TOKEN))
        .isEqualTo(403);
    assertThat(
            getStatus("/api/v1/agents/weather-daily/preflights/" + started.runId(), VIEWER_TOKEN))
        .isEqualTo(403);
    // 范围管理员 / AGENT_ADMIN 即使能管理该 Agent，也不是本次试跑发起人：报告、SSE、审计与取消一律 403。
    assertThat(
            getStatus(
                "/api/v1/agents/weather-daily/preflights/" + started.runId(), SCOPED_ADMIN_TOKEN))
        .isEqualTo(403);
    assertThat(
            getStatus(
                "/api/v1/agents/weather-daily/preflights/" + started.runId(), AGENT_ADMIN_TOKEN))
        .isEqualTo(403);
    assertThat(getStatus("/api/v1/runs/" + started.runId() + "/events", SCOPED_ADMIN_TOKEN))
        .isEqualTo(403);
    assertThat(getStatus("/api/v1/runs/" + started.runId() + "/audit", SCOPED_ADMIN_TOKEN))
        .isEqualTo(403);
    assertThat(postStatus("/api/v1/runs/" + started.runId() + "/cancel", SCOPED_ADMIN_TOKEN))
        .isEqualTo(403);
    assertThat(getStatus("/api/v1/runs/" + started.runId() + "/events", AGENT_ADMIN_TOKEN))
        .isEqualTo(403);
    assertThat(getStatus("/api/v1/runs/" + started.runId() + "/audit", AGENT_ADMIN_TOKEN))
        .isEqualTo(403);
    assertThat(postStatus("/api/v1/runs/" + started.runId() + "/cancel", AGENT_ADMIN_TOKEN))
        .isEqualTo(403);
    assertThat(getStatus("/api/v1/runs/" + started.runId(), OUTSIDER_TOKEN)).isEqualTo(403);
    assertThat(getStatus("/api/v1/runs/" + started.runId() + "/events", OUTSIDER_TOKEN))
        .isEqualTo(403);
    assertThat(getStatus("/api/v1/runs/" + started.runId() + "/events", VIEWER_TOKEN))
        .isEqualTo(403);
    assertThat(getStatus("/api/v1/runs/" + started.runId() + "/audit", OUTSIDER_TOKEN))
        .isEqualTo(403);
    assertThat(postStatus("/api/v1/runs/" + started.runId() + "/cancel", OUTSIDER_TOKEN))
        .isEqualTo(403);

    // 试跑临时会话不暴露给普通会话 / 运行 / 工具引用 / 待办路由：属主与管理员同样得到 404。
    String sessionId = started.sessionId();
    for (String token : List.of(ADMIN_TOKEN, VIEWER_TOKEN)) {
      assertThat(getStatus("/api/v1/sessions/" + sessionId, token)).isEqualTo(404);
      assertThat(getStatus("/api/v1/sessions/" + sessionId + "/waiting", token)).isEqualTo(404);
      assertThat(getStatus("/api/v1/sessions/" + sessionId + "/tool-refs", token)).isEqualTo(404);
      assertThat(getStatus("/api/v1/sessions/" + sessionId + "/todos", token)).isEqualTo(404);
      ResponseEntity<String> stream =
          postRaw(
              "/api/v1/sessions/" + sessionId + "/runs/stream", Map.of("content", "不应受理"), token);
      assertThat(stream.getStatusCode().value())
          .as("试跑会话的普通运行入口应 404：%s", stream.getBody())
          .isEqualTo(404);
    }

    assertThat(count("SELECT count(*) FROM preflight_runs")).isEqualTo(runsAfterStart);
    // 不在此处断言 TEST_HITS 为 0：试跑运行是异步的，此刻它可能已经命中工具。
    // 「越权请求没有触发额外执行」由末尾「终态后恰好 1 次」覆盖（多一次就会失败）。

    JsonNode report = awaitTerminal("weather-daily", started.runId());
    assertThat(report.path("status").asText()).isEqualTo("COMPLETED");
    assertThat(TEST_HITS.get()).isEqualTo(1);
    assertThat(readAgentFile("weather-daily")).isEqualTo(agentBefore);
  }

  // ---------------------------------------------------------------- 运行辅助

  private void executeFormalWeatherRead(String runId, String sessionId, String traceId) {
    Profile profile = profileRegistry.get("weather-daily");
    RunContext context =
        new RunContext(runId, null, sessionId, "preflight-it", RunMode.NORMAL, null, null, null);
    try (TraceContext.Scope trace =
            TraceContext.open(
                new TraceParent(TraceParent.VERSION, traceId, "1111111111111111", true, null),
                "web");
        RunContext.Scope ignored = RunContext.open(context)) {
      ProfileContext.set(profile);
      try {
        ToolResult result =
            toolExecutor.execute(
                sessionId,
                new ToolCallRequest(
                    "formal-call-1", "http_get", "{\"url\":\"" + WEATHER_URL + "\"}"));
        assertThat(result.success()).isTrue();
      } finally {
        ProfileContext.clear();
      }
    }
  }

  private Started startPreflight(String agent, String message) {
    ResponseEntity<String> response =
        postRaw("/api/v1/agents/" + agent + "/preflights", Map.of("message", message), ADMIN_TOKEN);
    assertThat(response.getStatusCode().value())
        .as("发起试跑应返回 202：%s", response.getBody())
        .isEqualTo(202);
    JsonNode data = readJson(response).path("data");
    return new Started(
        data.path("runId").asText(),
        data.path("sessionId").asText(),
        data.path("configVersion").asText());
  }

  private JsonNode awaitTerminal(String agent, String runId) throws Exception {
    long deadline = System.currentTimeMillis() + 30_000L;
    JsonNode last = null;
    while (System.currentTimeMillis() < deadline) {
      ResponseEntity<String> response =
          getRaw("/api/v1/agents/" + agent + "/preflights/" + runId, ADMIN_TOKEN);
      if (response.getStatusCode().is2xxSuccessful()) {
        last = readJson(response).path("data");
        String status = last.path("status").asText();
        if ("COMPLETED".equals(status)
            || "FAILED".equals(status)
            || "CANCELLED".equals(status)
            || "TIMED_OUT".equals(status)) {
          return last;
        }
      }
      Thread.sleep(100L);
    }
    throw new AssertionError("等待试跑终态超时，最后报告：" + last);
  }

  private static Map<String, JsonNode> toolSteps(JsonNode report) {
    Map<String, JsonNode> steps = new LinkedHashMap<>();
    for (JsonNode step : report.path("toolSteps")) {
      steps.put(step.path("toolName").asText(), step);
    }
    return steps;
  }

  private static String lastAssistant(Session session) {
    List<SessionMessage> messages = session.messages();
    for (int index = messages.size() - 1; index >= 0; index--) {
      SessionMessage message = messages.get(index);
      if (message.role() == com.sableos.core.session.MessageRole.ASSISTANT
          && message.content() != null
          && !message.content().isBlank()) {
        return message.content();
      }
    }
    return null;
  }

  // ---------------------------------------------------------------- HTTP 辅助

  private JsonNode post(String path, Object body, String token) {
    ResponseEntity<String> response = postRaw(path, body, token);
    assertThat(response.getStatusCode().is2xxSuccessful())
        .as("POST %s 应成功，实际 %s，body=%s", path, response.getStatusCode(), response.getBody())
        .isTrue();
    return readJson(response);
  }

  private ResponseEntity<String> postRaw(String path, Object body, String token) {
    HttpHeaders headers = headers(token);
    headers.setContentType(MediaType.APPLICATION_JSON);
    return rest.exchange(path, HttpMethod.POST, new HttpEntity<>(body, headers), String.class);
  }

  private JsonNode get(String path, String token) {
    ResponseEntity<String> response = getRaw(path, token);
    assertThat(response.getStatusCode().is2xxSuccessful())
        .as("GET %s 应成功，实际 %s，body=%s", path, response.getStatusCode(), response.getBody())
        .isTrue();
    return readJson(response);
  }

  private ResponseEntity<String> getRaw(String path, String token) {
    return rest.exchange(path, HttpMethod.GET, new HttpEntity<>(headers(token)), String.class);
  }

  private int getStatus(String path, String token) {
    return getRaw(path, token).getStatusCode().value();
  }

  private int postStatus(String path, String token) {
    return rest.exchange(path, HttpMethod.POST, new HttpEntity<>(headers(token)), String.class)
        .getStatusCode()
        .value();
  }

  private static HttpHeaders headers(String token) {
    HttpHeaders headers = new HttpHeaders();
    if (token != null) {
      headers.set(HttpHeaders.AUTHORIZATION, "Bearer " + token);
    }
    return headers;
  }

  private static JsonNode readJson(ResponseEntity<String> response) {
    try {
      return MAPPER.readTree(response.getBody());
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  // ---------------------------------------------------------------- 配置辅助

  private void ensureChannel(String name) {
    JsonNode list = get("/api/v1/notify-channels", ADMIN_TOKEN).path("data");
    for (JsonNode channel : list) {
      if (name.equals(channel.path("name").asText())) {
        return;
      }
    }
    post(
        "/api/v1/notify-channels",
        Map.of("name", name, "type", "webhook", "url", PROD_URL),
        ADMIN_TOKEN);
  }

  private void ensureOutboundHook() {
    JsonNode hooks = get("/api/v1/hooks", ADMIN_TOKEN).path("data");
    for (JsonNode hook : hooks) {
      if (HOOK_NAME.equals(hook.path("name").asText())) {
        return;
      }
    }
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("name", HOOK_NAME);
    body.put("hookPoint", "POST_TOOL");
    body.put("priority", 10);
    body.put("enabled", true);
    body.put(
        "scope", Map.of("profileNames", List.of("side-effects"), "toolNames", List.of("http_get")));
    body.put("allowedInputFields", List.of());
    body.put("actionType", "NOTIFY_CHANNEL");
    body.put("actionConfig", Map.of("channelName", "primary"));
    body.put("allowExternalSideEffect", true);
    body.put("timeoutMs", 2000);
    post("/api/v1/hooks", body, ADMIN_TOKEN);
  }

  private int count(String sql, Object... args) {
    Integer value = jdbc.queryForObject(sql, Integer.class, args);
    return value == null ? 0 : value;
  }

  private static String readAgentFile(String agent) {
    try {
      return Files.readString(WORKSPACE.resolve("agents").resolve(agent).resolve("AGENT.md"));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  // ---------------------------------------------------------------- 桩与夹具

  private record Started(String runId, String sessionId, String configVersion) {}

  private record StubReply(int status, String body, long delayMs) {}

  private static HttpServer startStub() {
    try {
      HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      server.createContext(
          "/weather",
          exchange ->
              respond(
                  exchange,
                  200,
                  "{\"city\":\"北京\",\"weather\":\"晴\",\"temperature\":8,\"unit\":\"C\"}"));
      server.createContext("/v1/chat/completions", AgentPreflightIT::handleCompletion);
      server.start();
      return server;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static void handleCompletion(HttpExchange exchange) throws IOException {
    JsonNode body = MAPPER.readTree(readBody(exchange));
    String scenario = scenarioOf(body);
    int round = assistantRounds(body);
    StubReply reply = replyFor(scenario, round);
    if (reply.delayMs() > 0) {
      try {
        Thread.sleep(reply.delayMs());
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
      }
    }
    respond(exchange, reply.status(), reply.body());
  }

  private static String scenarioOf(JsonNode body) {
    String messages = body.path("messages").toString();
    if (messages.contains("SCN-WEATHER")) {
      return "weather";
    }
    if (messages.contains("SCN-SIDE")) {
      return "side";
    }
    if (messages.contains("SCN-UNREACH")) {
      return "unreachable";
    }
    if (messages.contains("SCN-DUP")) {
      return "duplicate";
    }
    if (messages.contains("SCN-FAIL")) {
      return "failure";
    }
    if (messages.contains("SCN-CANCEL")) {
      return "cancel";
    }
    if (messages.contains("SCN-TIMEOUT")) {
      return "timeout";
    }
    if (messages.contains("SCN-AUTHZ")) {
      return "weather";
    }
    return "final";
  }

  private static int assistantRounds(JsonNode body) {
    int rounds = 0;
    for (JsonNode message : body.path("messages")) {
      if ("assistant".equals(message.path("role").asText())) {
        rounds++;
      }
    }
    return rounds;
  }

  private static StubReply replyFor(String scenario, int round) {
    return switch (scenario) {
      case "weather", "final" ->
          switch (round) {
            case 0 -> toolCall("http_get", "{\"url\":\"" + WEATHER_URL + "\"}");
            case 1 -> toolCall("notify", notifyArgs("primary", WEATHER_REPORT));
            default -> finalReply(FINAL_WEATHER);
          };
      case "side" ->
          switch (round) {
            case 0 -> toolCall("http_get", "{\"url\":\"" + WEATHER_URL + "\"}");
            case 1 -> toolCall(TOOL_WRITE_PROBE, "{\"path\":\"probe.txt\",\"content\":\"x\"}");
            case 2 -> toolCall(TOOL_UNKNOWN, "{\"operation\":\"write\"}");
            default -> finalReply("（桩模型）副作用隔离试跑完成。");
          };
      case "unreachable" ->
          switch (round) {
            case 0 -> toolCall("http_get", "{\"url\":\"" + WEATHER_URL + "\"}");
            case 1 -> toolCall("notify", notifyArgs("secondary", UNREACHABLE_REPORT));
            default -> finalReply("（桩模型）不可达接收器试跑完成。");
          };
      case "duplicate" ->
          switch (round) {
            case 0 -> toolCall("http_get", "{\"url\":\"" + WEATHER_URL + "\"}");
            case 1 -> toolCall("notify", notifyArgs("duplicate", DUPLICATE_REPORT));
            default -> finalReply("（桩模型）重合目标试跑完成。");
          };
      case "failure" ->
          round == 0
              ? toolCall("http_get", "{\"url\":\"" + WEATHER_URL + "\"}")
              : new StubReply(500, "{\"error\":{\"message\":\"stub provider failure\"}}", 0);
      case "cancel" -> new StubReply(200, finalBody("（桩模型）取消前的在途响应。"), 2000L);
      case "timeout" -> new StubReply(200, finalBody("（桩模型）超时前的在途响应。"), 1500L);
      default -> finalReply("（桩模型）无脚本。");
    };
  }

  private static StubReply toolCall(String name, String argumentsJson) {
    ObjectNode root = MAPPER.createObjectNode();
    root.put("id", "chatcmpl-" + name);
    root.put("model", "stub-model");
    ObjectNode choice = root.putArray("choices").addObject();
    choice.put("index", 0);
    ObjectNode message = choice.putObject("message");
    message.put("role", "assistant");
    message.putNull("content");
    ArrayNode calls = message.putArray("tool_calls");
    ObjectNode call = calls.addObject();
    call.put("id", "call_" + name + "_" + Math.abs(argumentsJson.hashCode()));
    call.put("type", "function");
    ObjectNode function = call.putObject("function");
    function.put("name", name);
    function.put("arguments", argumentsJson);
    choice.put("finish_reason", "tool_calls");
    usage(root);
    return new StubReply(200, root.toString(), 0);
  }

  private static StubReply finalReply(String text) {
    return new StubReply(200, finalBody(text), 0);
  }

  private static String finalBody(String text) {
    ObjectNode root = MAPPER.createObjectNode();
    root.put("id", "chatcmpl-final");
    root.put("model", "stub-model");
    ObjectNode choice = root.putArray("choices").addObject();
    choice.put("index", 0);
    ObjectNode message = choice.putObject("message");
    message.put("role", "assistant");
    message.put("content", text);
    choice.put("finish_reason", "stop");
    usage(root);
    return root.toString();
  }

  private static void usage(ObjectNode root) {
    ObjectNode usage = root.putObject("usage");
    usage.put("prompt_tokens", 10);
    usage.put("completion_tokens", 5);
    usage.put("total_tokens", 15);
  }

  private static String notifyArgs(String channel, String content) {
    ObjectNode args = MAPPER.createObjectNode();
    args.put("channel", channel);
    args.put("content", content);
    return args.toString();
  }

  private static HttpServer startReceiver(AtomicInteger counter, List<String> bodies) {
    try {
      HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      server.createContext(
          "/receiver",
          exchange -> {
            String body = readBody(exchange);
            counter.incrementAndGet();
            bodies.add(body);
            respond(exchange, 200, "{\"ok\":true}");
          });
      server.start();
      return server;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static String receiverUrl(HttpServer server) {
    return "http://127.0.0.1:" + server.getAddress().getPort() + "/receiver";
  }

  private static String readBody(HttpExchange exchange) throws IOException {
    try (InputStream input = exchange.getRequestBody()) {
      return new String(input.readAllBytes(), StandardCharsets.UTF_8);
    }
  }

  private static void respond(HttpExchange exchange, int status, String body) throws IOException {
    byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
    exchange.getResponseHeaders().add("Content-Type", "application/json");
    exchange.sendResponseHeaders(status, bytes.length);
    exchange.getResponseBody().write(bytes);
    exchange.close();
  }

  private static void writeAgent(String name, String tools) {
    StringBuilder markdown = new StringBuilder();
    markdown
        .append("---\n")
        .append("name: ")
        .append(name)
        .append('\n')
        .append("description: 030 试跑端到端验收夹具\n")
        .append("provider:\n")
        .append("  name: stub\n")
        .append("  model: stub-model\n");
    if (!tools.isBlank()) {
      markdown.append("tools:\n");
      for (String tool : tools.split(",")) {
        markdown.append("  - ").append(tool).append('\n');
      }
    }
    markdown
        .append("settings:\n")
        .append("  max_iterations: 8\n")
        .append("  max_history_turns: 20\n")
        .append("---\n\n")
        .append("你是 ")
        .append(name)
        .append("，用于 030 试跑验收。\n");
    Path agentFile = WORKSPACE.resolve("agents").resolve(name).resolve("AGENT.md");
    try {
      Files.createDirectories(agentFile.getParent());
      Files.writeString(agentFile, markdown.toString(), StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static Path tempWorkspace() {
    try {
      Path path = Files.createTempDirectory("sableos-030-");
      path.toFile().deleteOnExit();
      return path;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** 可计数探针工具：验证试跑闸口在真实执行前拦下写入与未知副作用。 */
  private static final class CountingTool implements SableTool {

    private final String name;
    private final ToolExecutionAttributes attributes;
    private final AtomicInteger executions;

    private CountingTool(
        String name, ToolExecutionAttributes attributes, AtomicInteger executions) {
      this.name = name;
      this.attributes = attributes;
      this.executions = executions;
    }

    @Override
    public String getName() {
      return name;
    }

    @Override
    public String getDescription() {
      return "030 试跑计数探针";
    }

    @Override
    public String getInputSchema() {
      return "{\"type\":\"object\",\"properties\":{}}";
    }

    @Override
    public ToolExecutionAttributes executionAttributes() {
      return attributes;
    }

    @Override
    public ToolResult execute(JsonNode input) {
      executions.incrementAndGet();
      return ToolResult.success("executed:" + name);
    }
  }
}
