package com.sableos.boot;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.cli.SableOsRuntime;
import com.sableos.core.hook.HookEngineProperties;
import com.sableos.core.hook.HookExecutionAuditor;
import com.sableos.core.hook.HookExecutionRecord;
import com.sableos.core.hook.HookExecutionStatus;
import com.sableos.core.hook.HookPoint;
import com.sableos.core.profile.Profile;
import com.sableos.core.profile.ProfileContext;
import com.sableos.core.provider.ToolCallRequest;
import com.sableos.core.run.RunContext;
import com.sableos.core.run.RunCoordinator;
import com.sableos.core.run.RunMode;
import com.sableos.core.run.RunRecord;
import com.sableos.core.run.RunStatus;
import com.sableos.core.tool.SableTool;
import com.sableos.core.tool.ToolExecutor;
import com.sableos.core.tool.ToolResult;
import com.sableos.storage.ToolInvocation;
import com.sableos.storage.ToolInvocationRepository;
import com.sableos.tool.ToolRegistry;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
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

/**
 * 029 / TC-029-01~04：整机装配与端到端验收（真 SQLite + 真 Flyway V17 + 真端口 + 018 Bearer 身份）。
 *
 * <p>管理 API 创建规则走真实 HTTP；工具调用使用 Spring 装配的 {@link ToolExecutor} 与 {@link
 * com.sableos.core.hook.LifecycleHookEngine}，并落在真实 {@code run_coordinator} 运行上， 因此 {@code
 * hook_executions} / {@code tool_invocations} 都是真实数据库行。后置超时用挂接到指定 logger category 的慢 appender
 * 制造，不依赖外部网络。
 */
@SpringBootTest(
    classes = SableOsRuntime.class,
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Tag("integration")
class HookWiringIT {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final Path WORKSPACE = tempWorkspace();
  private static final String ADMIN_TOKEN = "tok-hook-admin";
  private static final String ADMIN_ID = "hook-admin";
  private static final String SLOW_LOGGER = "sableos.hook.it.slow";
  private static final String FAST_LOGGER = "sableos.hook.it.fast";

  @DynamicPropertySource
  static void overrideProperties(DynamicPropertyRegistry registry) {
    registry.add("workspace.root", WORKSPACE::toString);
    registry.add("sableos.providers[0].name", () -> "mock");
    registry.add("sableos.providers[0].type", () -> "mock");
    registry.add("sableos.security.mode", () -> "enforced");
    registry.add("sableos.security.tokens[0].id", () -> ADMIN_ID);
    registry.add("sableos.security.tokens[0].token", () -> ADMIN_TOKEN);
    registry.add("sableos.security.tokens[0].type", () -> "ADMIN");
  }

  @Autowired private TestRestTemplate rest;
  @Autowired private ToolExecutor toolExecutor;
  @Autowired private ToolRegistry toolRegistry;
  @Autowired private ToolInvocationRepository toolInvocationRepository;
  @Autowired private HookExecutionAuditor hookExecutionAuditor;
  @Autowired private RunCoordinator runCoordinator;
  @Autowired private HookEngineProperties hookEngineProperties;

  private AppenderBase<ILoggingEvent> slowAppender;
  private Logger slowLogger;

  @BeforeEach
  void attachSlowAppender() {
    slowAppender =
        new AppenderBase<>() {
          @Override
          protected void append(ILoggingEvent event) {
            try {
              Thread.sleep(1500L);
            } catch (InterruptedException interrupted) {
              Thread.currentThread().interrupt();
            }
          }
        };
    slowAppender.start();
    slowLogger = (Logger) LoggerFactory.getLogger(SLOW_LOGGER);
    slowLogger.addAppender(slowAppender);
  }

  @AfterEach
  void detachSlowAppender() {
    if (slowLogger != null && slowAppender != null) {
      slowLogger.detachAppender(slowAppender);
      slowAppender.stop();
    }
  }

  @Test
  @DisplayName("装配：029 的引擎与两个存储端口都来自真实装配，管理 API 默认上限已绑定")
  void wiringExposesEngineAndConfiguredLimits() {
    assertThat(toolExecutor).isNotNull();
    assertThat(hookExecutionAuditor).isNotNull();
    assertThat(runCoordinator).isNotNull();
    assertThat(hookEngineProperties).isEqualTo(HookEngineProperties.defaults());
  }

  @Test
  @DisplayName("TC-029-01：PRE_TOOL 拒绝后工具零执行，tool_invocations 记 DENIED、hook_executions 记拒绝原因")
  void preToolDenyBlocksExecutionAndAuditsBothTables() {
    CountingTool tool = registerTool("it_deny_tool");
    createPreToolRule("it-deny-prod-channel", "it_deny_tool", false, "部署策略禁止直发 prod-all");

    String sessionId = "web:" + ADMIN_ID + ":it-deny-agent";
    String runId =
        runCoordinator.accept(
            new RunCoordinator.Request(
                sessionId,
                "it-deny-agent",
                "hook-it",
                RunMode.NORMAL,
                ADMIN_ID,
                null,
                Duration.ofSeconds(30),
                null));
    try {
      ToolResult result =
          executeTool(
              "it-deny-agent",
              runId,
              sessionId,
              new ToolCallRequest("call-deny", "it_deny_tool", "{\"channel\":\"prod-all\"}"));

      assertThat(result.success()).isFalse();
      assertThat(result.errorMessage()).contains("[DENIED:HOOK_PRE_TOOL]");
      assertThat(tool.executions()).isZero();

      List<ToolInvocation> invocations =
          toolInvocationRepository.findByRunIdAndToolCallId(runId, "call-deny");
      assertThat(invocations).hasSize(1);
      assertThat(invocations.get(0).getExecutionMode()).isEqualTo("DENIED");
      assertThat(invocations.get(0).getErrorMessage()).contains("[DENIED:HOOK_PRE_TOOL]");

      List<HookExecutionRecord> hooks = hookExecutionAuditor.findByRunId(runId);
      assertThat(hooks)
          .anySatisfy(
              hook -> {
                assertThat(hook.hookPoint()).isEqualTo(HookPoint.PRE_TOOL);
                assertThat(hook.hookName()).isEqualTo("it-deny-prod-channel");
                assertThat(hook.status()).isEqualTo(HookExecutionStatus.DENIED);
                assertThat(hook.decision()).isNotNull();
                assertThat(hook.reason()).contains("部署策略禁止直发 prod-all");
              });
    } finally {
      runCoordinator.complete(runId);
    }
  }

  @Test
  @DisplayName("TC-029-01：PRE_TOOL 允许时工具执行一次，POST_TOOL 记录与真实结果同 run/toolCallId 关联")
  void preToolAllowRunsOnceAndPostToolIsLinkedToResult() {
    CountingTool tool = registerTool("it_allow_tool");
    createPreToolRule("it-allow-all", "it_allow_tool", true, null);
    createAuditRule("it-post-audit", HookPoint.POST_TOOL, FAST_LOGGER, "it_allow_tool", null, 2000);

    String sessionId = "web:" + ADMIN_ID + ":it-allow-agent";
    String runId =
        runCoordinator.accept(
            new RunCoordinator.Request(
                sessionId,
                "it-allow-agent",
                "hook-it",
                RunMode.NORMAL,
                ADMIN_ID,
                null,
                Duration.ofSeconds(30),
                null));
    try {
      ToolResult result =
          executeTool(
              "it-allow-agent",
              runId,
              sessionId,
              new ToolCallRequest("call-allow", "it_allow_tool", "{\"channel\":\"ops\"}"));

      assertThat(result.success()).isTrue();
      assertThat(result.content()).isEqualTo("executed:it_allow_tool");
      assertThat(tool.executions()).isEqualTo(1);

      List<ToolInvocation> invocations =
          toolInvocationRepository.findByRunIdAndToolCallId(runId, "call-allow");
      assertThat(invocations).hasSize(1);
      assertThat(invocations.get(0).getExecutionMode()).isEqualTo("REAL");
      assertThat(invocations.get(0).isSuccess()).isTrue();

      List<HookExecutionRecord> hooks = hookExecutionAuditor.findByRunId(runId);
      assertThat(hooks)
          .anySatisfy(
              hook -> {
                assertThat(hook.hookPoint()).isEqualTo(HookPoint.PRE_TOOL);
                assertThat(hook.status()).isEqualTo(HookExecutionStatus.SUCCEEDED);
              });
      assertThat(hooks)
          .anySatisfy(
              hook -> {
                assertThat(hook.hookPoint()).isEqualTo(HookPoint.POST_TOOL);
                assertThat(hook.hookName()).isEqualTo("it-post-audit");
                assertThat(hook.status()).isEqualTo(HookExecutionStatus.SUCCEEDED);
                assertThat(hook.runId()).isEqualTo(runId);
                assertThat(hook.toolCallId()).isEqualTo("call-allow");
                assertThat(hook.inputSummaryJson()).contains("executed:it_allow_tool");
              });

      JsonNode api = getRunHooks(runId);
      assertThat(api.path("code").asInt()).isZero();
      assertThat(api.path("data").isArray()).isTrue();
      assertThat(api.path("data").size()).isGreaterThanOrEqualTo(2);
    } finally {
      runCoordinator.complete(runId);
    }
  }

  @Test
  @DisplayName("TC-029-03：后置超时/异常隔离，原运行终态唯一，健康兄弟 Hook 全部完成")
  void postAndRunEndHookFailuresAreIsolated() {
    CountingTool tool = registerTool("it_isolated_tool");
    String profileName = "it-isolation-agent";

    createAuditRule(
        "it-post-slow", HookPoint.POST_TOOL, SLOW_LOGGER, "it_isolated_tool", null, 200);
    createAuditRule(
        "it-post-fast", HookPoint.POST_TOOL, FAST_LOGGER, "it_isolated_tool", null, 2000);
    createNotifyRule("it-post-missing-channel", "it_isolated_tool", "it-missing-channel");
    createAuditRule("it-run-slow", HookPoint.RUN_END, SLOW_LOGGER, null, profileName, 200);
    createAuditRule("it-run-fast", HookPoint.RUN_END, FAST_LOGGER, null, profileName, 2000);

    String sessionId = "web:" + ADMIN_ID + ":" + profileName;
    String runId =
        runCoordinator.accept(
            new RunCoordinator.Request(
                sessionId,
                profileName,
                "hook-it",
                RunMode.NORMAL,
                ADMIN_ID,
                null,
                Duration.ofSeconds(30),
                null));
    try {
      ToolResult result =
          executeTool(
              profileName,
              runId,
              sessionId,
              new ToolCallRequest("call-isolated", "it_isolated_tool", "{\"channel\":\"ops\"}"));

      assertThat(result.success()).isTrue();
      assertThat(result.content()).isEqualTo("executed:it_isolated_tool");
      assertThat(tool.executions()).isEqualTo(1);

      RunRecord terminal = runCoordinator.complete(runId);
      assertThat(terminal.status()).isEqualTo(RunStatus.COMPLETED);
      // 重复收敛不得产生第二条终态，也不得第二次触发 RUN_END。
      RunRecord repeated = runCoordinator.complete(runId);
      assertThat(repeated.status()).isEqualTo(RunStatus.COMPLETED);

      List<HookExecutionRecord> hooks = hookExecutionAuditor.findByRunId(runId);
      assertThat(statusOf(hooks, "it-post-slow")).isEqualTo(HookExecutionStatus.TIMEOUT);
      assertThat(statusOf(hooks, "it-post-fast")).isEqualTo(HookExecutionStatus.SUCCEEDED);
      assertThat(statusOf(hooks, "it-post-missing-channel")).isEqualTo(HookExecutionStatus.FAILED);
      assertThat(statusOf(hooks, "it-run-slow")).isEqualTo(HookExecutionStatus.TIMEOUT);
      assertThat(statusOf(hooks, "it-run-fast")).isEqualTo(HookExecutionStatus.SUCCEEDED);

      assertThat(countByHookName(hooks, "it-run-slow")).isEqualTo(1L);
      assertThat(countByHookName(hooks, "it-run-fast")).isEqualTo(1L);
      assertThat(hooks.stream().filter(hook -> hook.hookPoint() == HookPoint.RUN_END).count())
          .isEqualTo(2L);
      assertThat(hooks.stream().filter(hook -> hook.hookPoint() == HookPoint.POST_TOOL).count())
          .isEqualTo(3L);
    } finally {
      runCoordinator.complete(runId);
    }
  }

  // ---------- 辅助 ----------

  private ToolResult executeTool(
      String profileName, String runId, String sessionId, ToolCallRequest call) {
    Profile profile =
        new Profile(
            profileName,
            "Hook IT Agent",
            null,
            null,
            List.of(call.name()),
            null,
            null,
            null,
            null,
            null);
    RunContext context =
        new RunContext(runId, null, sessionId, "hook-it", RunMode.NORMAL, null, null, null);
    return withinProfileAndRun(profile, context, () -> toolExecutor.execute(sessionId, call));
  }

  private static ToolResult withinProfileAndRun(
      Profile profile, RunContext context, Supplier<ToolResult> action) {
    try (RunContext.Scope ignored = RunContext.open(context)) {
      ProfileContext.set(profile);
      try {
        return action.get();
      } finally {
        ProfileContext.clear();
      }
    }
  }

  private CountingTool registerTool(String name) {
    CountingTool tool = new CountingTool(name);
    if (toolRegistry.find(name) == null) {
      toolRegistry.register(tool);
    }
    return tool;
  }

  private void createPreToolRule(String name, String toolName, boolean allow, String denyMessage) {
    Map<String, Object> actionConfig = new LinkedHashMap<>();
    if (allow) {
      actionConfig.put("defaultDecision", "ALLOW");
    } else {
      actionConfig.put("fieldDenylist", Map.of("channel", List.of("prod-all")));
      actionConfig.put("denyMessage", denyMessage);
    }
    createRule(
        Map.of(
            "name",
            name,
            "hookPoint",
            "PRE_TOOL",
            "priority",
            10,
            "enabled",
            true,
            "scope",
            Map.of("profileNames", List.of(), "toolNames", List.of(toolName)),
            "allowedInputFields",
            List.of("channel"),
            "actionType",
            "RULE_VALIDATE",
            "actionConfig",
            actionConfig,
            "allowExternalSideEffect",
            false,
            "timeoutMs",
            2000));
  }

  private void createAuditRule(
      String name,
      HookPoint point,
      String loggerCategory,
      String toolName,
      String profileName,
      int timeoutMs) {
    createRule(
        Map.of(
            "name",
            name,
            "hookPoint",
            point.name(),
            "priority",
            20,
            "enabled",
            true,
            "scope",
            Map.of(
                "profileNames",
                profileName == null ? List.of() : List.of(profileName),
                "toolNames",
                toolName == null ? List.of() : List.of(toolName)),
            "allowedInputFields",
            List.of(),
            "actionType",
            "AUDIT_LOG",
            "actionConfig",
            Map.of("loggerCategory", loggerCategory, "level", "INFO", "tag", "hook-it"),
            "allowExternalSideEffect",
            false,
            "timeoutMs",
            timeoutMs));
  }

  private void createNotifyRule(String name, String toolName, String channelName) {
    createRule(
        Map.of(
            "name",
            name,
            "hookPoint",
            "POST_TOOL",
            "priority",
            30,
            "enabled",
            true,
            "scope",
            Map.of("profileNames", List.of(), "toolNames", List.of(toolName)),
            "allowedInputFields",
            List.of(),
            "actionType",
            "NOTIFY_CHANNEL",
            "actionConfig",
            Map.of("channelName", channelName),
            "allowExternalSideEffect",
            true,
            "timeoutMs",
            2000));
  }

  private void createRule(Map<String, Object> body) {
    HttpHeaders headers = bearer();
    headers.setContentType(MediaType.APPLICATION_JSON);
    ResponseEntity<String> response =
        rest.exchange(
            "/api/v1/hooks", HttpMethod.POST, new HttpEntity<>(body, headers), String.class);
    assertThat(response.getStatusCode().value())
        .as("创建 Hook 规则失败：%s", response.getBody())
        .isEqualTo(200);
    assertThat(readJson(response).path("code").asInt()).isZero();
  }

  private JsonNode getRunHooks(String runId) {
    ResponseEntity<String> response =
        rest.exchange(
            "/api/v1/runs/" + runId + "/hooks",
            HttpMethod.GET,
            new HttpEntity<>(bearer()),
            String.class);
    assertThat(response.getStatusCode().value()).isEqualTo(200);
    return readJson(response);
  }

  private static HookExecutionStatus statusOf(List<HookExecutionRecord> hooks, String hookName) {
    return hooks.stream()
        .filter(hook -> hookName.equals(hook.hookName()))
        .findFirst()
        .map(HookExecutionRecord::status)
        .orElseThrow(() -> new IllegalStateException("缺少 Hook 审计记录：" + hookName));
  }

  private static long countByHookName(List<HookExecutionRecord> hooks, String hookName) {
    return hooks.stream().filter(hook -> hookName.equals(hook.hookName())).count();
  }

  private static HttpHeaders bearer() {
    HttpHeaders headers = new HttpHeaders();
    headers.set(HttpHeaders.AUTHORIZATION, "Bearer " + ADMIN_TOKEN);
    return headers;
  }

  private static JsonNode readJson(ResponseEntity<String> response) {
    try {
      return MAPPER.readTree(response.getBody());
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static Path tempWorkspace() {
    try {
      Path path = Files.createTempDirectory("sableos-029-");
      path.toFile().deleteOnExit();
      return path;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** 可计数受控工具：只记录执行次数并返回固定成功结果，不触碰沙箱或外部网络。 */
  private static final class CountingTool implements SableTool {

    private final String name;
    private final AtomicInteger executions = new AtomicInteger();

    private CountingTool(String name) {
      this.name = name;
    }

    @Override
    public String getName() {
      return name;
    }

    @Override
    public String getDescription() {
      return "测试用可计数工具";
    }

    @Override
    public String getInputSchema() {
      return "{\"type\":\"object\",\"properties\":{\"channel\":{\"type\":\"string\"}}}";
    }

    @Override
    public ToolResult execute(JsonNode input) {
      executions.incrementAndGet();
      return ToolResult.success("executed:" + name);
    }

    private int executions() {
      return executions.get();
    }
  }
}
