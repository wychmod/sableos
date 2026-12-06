package com.sableos.core.hook;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.profile.Profile;
import com.sableos.core.run.RunContext;
import com.sableos.core.run.RunMode;
import com.sableos.core.tool.SideEffectClass;
import com.sableos.core.tool.ToolExecutionMode;
import com.sableos.core.tool.ToolResult;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** TC-029-04：Hook 输入白名单投影、敏感字段剔除、CRLF 净化、eventId 去重与 PREFLIGHT 外发约束（FR-004、FR-006、SC-002）。 */
class HookSanitizationAndDedupTest {

  private static final String SESSION_ID = "s-1";
  private static final String RUN_ID = "run-1";
  private static final String TOOL = "notify";
  private static final String SECRET = "sk-test-secret-999999";

  @Test
  @DisplayName("投影只暴露白名单字段值、剔除敏感键并净化 CRLF")
  void projector_removesHiddenFieldsAndCrlf() {
    HookContextProjector projector =
        new HookContextProjector(
            HookTestFixtures.sanitizer(SECRET), HookEngineProperties.defaults());
    HookRule rule =
        HookTestFixtures.rule(
            "hook-1",
            "notify-hook",
            HookPoint.PRE_TOOL,
            10,
            HookActionType.RULE_VALIDATE,
            Map.of(),
            1_000,
            List.of("channel"),
            HookScope.ALL);
    String raw =
        "{\"channel\":\"ops-staging\",\"business\":\"biz\","
            + "\"__internal_token\":\"hidden\",\"_session_cookie\":\"hidden\","
            + "\"password\":\"p\",\"auth\":\"Bearer tok-fake-abc\","
            + "\"note\":\"line1\\r\\nFAKE_LOG_ENTRY=admin\"}";

    HookContext context =
        projector.projectPreTool(
            rule,
            "evt-1",
            RUN_ID,
            SESSION_ID,
            null,
            "daily-report",
            RunMode.NORMAL,
            java.time.Instant.parse("2026-12-03T00:00:00Z"),
            "call-1",
            TOOL,
            SideEffectClass.EXTERNAL_NOTIFY,
            raw);

    assertThat(context.argumentKeys()).contains("channel", "business", "note");
    assertThat(context.argumentKeys())
        .doesNotContain("__internal_token", "_session_cookie", "password", "auth");
    assertThat(context.projectedArguments()).containsOnlyKeys("channel");
    assertThat(context.projectedArguments().get("channel")).isEqualTo("ops-staging");
    assertThat(context.inputRedacted()).isTrue();
    assertThat(context.argumentPreview()).doesNotContain("hidden");
    assertThat(context.argumentPreview()).doesNotContain("\r").doesNotContain("\n");
    assertThat(context.projectedArguments().values()).noneMatch(value -> value.contains(SECRET));
  }

  @Test
  @DisplayName("白名单字段值中的假凭据被 SensitiveDataSanitizer 替换")
  void projector_sanitizesAllowedFieldValue() {
    HookContextProjector projector =
        new HookContextProjector(
            HookTestFixtures.sanitizer(SECRET), HookEngineProperties.defaults());
    HookRule rule =
        HookTestFixtures.rule(
            "hook-1",
            "notify-hook",
            HookPoint.PRE_TOOL,
            10,
            HookActionType.RULE_VALIDATE,
            Map.of(),
            1_000,
            List.of("channel"),
            HookScope.ALL);

    HookContext context =
        projector.projectPreTool(
            rule,
            "evt-1",
            RUN_ID,
            SESSION_ID,
            null,
            "daily-report",
            RunMode.NORMAL,
            java.time.Instant.parse("2026-12-03T00:00:00Z"),
            "call-1",
            TOOL,
            SideEffectClass.EXTERNAL_NOTIFY,
            "{\"channel\":\"" + SECRET + "\"}");

    assertThat(context.projectedArguments().get("channel"))
        .isEqualTo(com.sableos.core.security.SensitiveDataSanitizer.REDACTED);
  }

  @Test
  @DisplayName("NOTIFY_CHANNEL 外发消息与审计摘要不含假凭据与换行，正常模式只投递一次")
  void notifyMessageAndAuditAreSanitized() {
    RecordingDispatcher dispatcher = new RecordingDispatcher();
    EngineFixture fixture = new EngineFixture(dispatcher, HookEngineProperties.defaults());
    try {
      ToolResult result = ToolResult.success("已推送 sk-test-secret-999999\nFAKE_LOG_ENTRY=admin");
      List<HookExecutionResult> results = fixture.dispatch("evt-1", result);

      assertThat(results).hasSize(1);
      assertThat(results.get(0).status()).isEqualTo(HookExecutionStatus.SUCCEEDED);
      assertThat(dispatcher.messages).hasSize(1);
      String message = dispatcher.messages.get(0);
      assertThat(message).doesNotContain(SECRET);
      assertThat(message).doesNotContain("\r").doesNotContain("\n");
      List<HookExecutionRecord> records = fixture.auditor.findByRunId(RUN_ID);
      assertThat(records).hasSize(1);
      assertThat(records.get(0).inputSummaryJson()).doesNotContain(SECRET);
    } finally {
      fixture.close();
    }
  }

  @Test
  @DisplayName("工具失败的错误文本先脱敏再落审计摘要：假凭据、换行与内部路径不外泄")
  void failureErrorSummaryIsSanitizedBeforeAudit() {
    RecordingDispatcher dispatcher = new RecordingDispatcher();
    EngineFixture fixture = new EngineFixture(dispatcher, HookEngineProperties.defaults());
    try {
      ToolResult result =
          ToolResult.failure(
              "connect failed: Authorization: Bearer " + SECRET + "\r\nat /srv/secret/path", true);
      List<HookExecutionResult> results = fixture.dispatch("evt-fail", result);

      assertThat(results).hasSize(1);
      List<HookExecutionRecord> records = fixture.auditor.findByRunId(RUN_ID);
      assertThat(records).hasSize(1);
      String summary = records.get(0).inputSummaryJson();
      assertThat(summary).doesNotContain(SECRET);
      assertThat(summary).doesNotContain("\r").doesNotContain("\n");
      assertThat(summary).contains("[REDACTED]");
    } finally {
      fixture.close();
    }
  }

  @Test
  @DisplayName("同一 eventId 串行重放只执行一次，第二次返回 deduplicated")
  void sameEventIdSerialReplayIsDeduplicated() {
    RecordingDispatcher dispatcher = new RecordingDispatcher();
    EngineFixture fixture = new EngineFixture(dispatcher, HookEngineProperties.defaults());
    try {
      List<HookExecutionResult> first = fixture.dispatch("evt-dedup", ToolResult.success("ok"));
      List<HookExecutionResult> second = fixture.dispatch("evt-dedup", ToolResult.success("ok"));

      assertThat(first.get(0).deduplicated()).isFalse();
      assertThat(second.get(0).deduplicated()).isTrue();
      assertThat(dispatcher.messages).hasSize(1);
      assertThat(dispatcher.attempts()).isEqualTo(1);
    } finally {
      fixture.close();
    }
  }

  @Test
  @DisplayName("同一 eventId 并发重放只执行一次")
  void sameEventIdConcurrentReplayIsDeduplicated() throws Exception {
    RecordingDispatcher dispatcher = new RecordingDispatcher();
    EngineFixture fixture = new EngineFixture(dispatcher, HookEngineProperties.defaults());
    try {
      CountDownLatch start = new CountDownLatch(1);
      CountDownLatch done = new CountDownLatch(2);
      Runnable task =
          () -> {
            try {
              start.await();
              fixture.dispatch("evt-concurrent", ToolResult.success("ok"));
            } catch (InterruptedException interrupted) {
              Thread.currentThread().interrupt();
            } finally {
              done.countDown();
            }
          };
      Thread first = Thread.ofVirtual().start(task);
      Thread second = Thread.ofVirtual().start(task);
      start.countDown();
      assertThat(done.await(5, TimeUnit.SECONDS)).isTrue();
      first.join(1_000L);
      second.join(1_000L);

      assertThat(dispatcher.attempts()).isEqualTo(1);
      assertThat(dispatcher.messages).hasSize(1);
    } finally {
      fixture.close();
    }
  }

  @Test
  @DisplayName("PREFLIGHT 模式按配置模拟或跳过，正式渠道零投递")
  void preflightSimulatesOrSkips() {
    RecordingDispatcher dispatcher = new RecordingDispatcher();
    EngineFixture simulate = new EngineFixture(dispatcher, HookEngineProperties.defaults());
    try (RunContext.Scope ignored =
        RunContext.open(HookTestFixtures.runContext(RUN_ID, SESSION_ID, RunMode.PREFLIGHT))) {
      List<HookExecutionResult> results =
          simulate.dispatch("evt-preflight", ToolResult.success("ok"));
      assertThat(results.get(0).status()).isEqualTo(HookExecutionStatus.SIMULATED);
      assertThat(results.get(0).executionMode()).isEqualTo(HookExecutionMode.SIMULATED);
      assertThat(dispatcher.attempts()).isZero();
    } finally {
      simulate.close();
    }

    RecordingDispatcher skipDispatcher = new RecordingDispatcher();
    EngineFixture skip =
        new EngineFixture(
            skipDispatcher, properties(HookEngineProperties.PreflightOutboundMode.SKIP));
    try (RunContext.Scope ignored =
        RunContext.open(HookTestFixtures.runContext(RUN_ID, SESSION_ID, RunMode.PREFLIGHT))) {
      List<HookExecutionResult> results = skip.dispatch("evt-preflight", ToolResult.success("ok"));
      assertThat(results.get(0).status()).isEqualTo(HookExecutionStatus.SKIPPED);
      assertThat(results.get(0).executionMode()).isEqualTo(HookExecutionMode.SKIPPED);
      assertThat(skipDispatcher.attempts()).isZero();
    } finally {
      skip.close();
    }
  }

  @Test
  @DisplayName("未命中 scope 的事件不触发 Hook")
  void scopeMismatch_doesNotTrigger() {
    RecordingDispatcher dispatcher = new RecordingDispatcher();
    EngineFixture fixture =
        new EngineFixture(
            dispatcher,
            HookEngineProperties.defaults(),
            new HookScope(List.of("daily-report"), List.of("other_tool")));
    try {
      List<HookExecutionResult> results = fixture.dispatch("evt-scope", ToolResult.success("ok"));
      assertThat(results).isEmpty();
      assertThat(dispatcher.attempts()).isZero();
    } finally {
      fixture.close();
    }
  }

  @Test
  @DisplayName("沙箱拒绝映射为 SANDBOX_DENIED，且属于后置失败不改变原结果")
  void sandboxDenied_isRecordedSeparately() {
    RecordingDispatcher dispatcher = new RecordingDispatcher();
    dispatcher.failWith(new HookNotifyDispatcher.HookSandboxViolationException("目标不在白名单", null));
    EngineFixture fixture = new EngineFixture(dispatcher, HookEngineProperties.defaults());
    try {
      List<HookExecutionResult> results =
          fixture.dispatch("evt-sandbox", ToolResult.success("original"));

      assertThat(results).hasSize(1);
      assertThat(results.get(0).status()).isEqualTo(HookExecutionStatus.SANDBOX_DENIED);
      assertThat(dispatcher.attempts()).isEqualTo(1);
      assertThat(dispatcher.messages).isEmpty();
    } finally {
      fixture.close();
    }
  }

  private static HookEngineProperties properties(
      HookEngineProperties.PreflightOutboundMode preflightMode) {
    HookEngineProperties defaults = HookEngineProperties.defaults();
    return new HookEngineProperties(
        defaults.enabled(),
        defaults.defaultPreToolTimeoutMs(),
        defaults.maxPreToolTimeoutMs(),
        defaults.defaultPostHookTimeoutMs(),
        defaults.maxPostHookTimeoutMs(),
        defaults.maxConcurrentPostHooks(),
        defaults.dispatchAcquireTimeoutMs(),
        defaults.maxRulesPerPoint(),
        defaults.maxInputPreviewChars(),
        defaults.maxRegexInputChars(),
        preflightMode);
  }

  /** 单个 NOTIFY_CHANNEL 规则 + 内存审计。 */
  private static final class EngineFixture implements AutoCloseable {

    private final HookTestFixtures.InMemoryHookRuleStore store =
        new HookTestFixtures.InMemoryHookRuleStore();
    private final HookTestFixtures.InMemoryHookExecutionAuditor auditor =
        new HookTestFixtures.InMemoryHookExecutionAuditor();
    private final DefaultLifecycleHookEngine engine;
    private final Profile profile = HookTestFixtures.profile("daily-report", TOOL);

    private EngineFixture(RecordingDispatcher dispatcher, HookEngineProperties properties) {
      this(dispatcher, properties, new HookScope(List.of(), List.of(TOOL)));
    }

    private EngineFixture(
        RecordingDispatcher dispatcher, HookEngineProperties properties, HookScope scope) {
      store.add(
          HookTestFixtures.rule(
              "hook-notify",
              "notify-hook",
              HookPoint.POST_TOOL,
              10,
              HookActionType.NOTIFY_CHANNEL,
              Map.of("channelName", "ops", "titlePrefix", "[SableOS]"),
              2_000,
              List.of(),
              scope));
      engine =
          new DefaultLifecycleHookEngine(
              store,
              auditor,
              dispatcher,
              properties,
              HookTestFixtures.sanitizer(SECRET),
              List.of(),
              Clock.systemUTC());
    }

    private List<HookExecutionResult> dispatch(String eventId, ToolResult result) {
      return engine.dispatchPostTool(
          new LifecycleHookEngine.PostToolHookRequest(
              eventId,
              RUN_ID,
              SESSION_ID,
              null,
              profile,
              "call-1",
              TOOL,
              SideEffectClass.EXTERNAL_NOTIFY,
              ToolExecutionMode.REAL,
              result,
              5L));
    }

    @Override
    public void close() {
      engine.close();
    }
  }

  /** 可计数、可注入失败的外发替身。 */
  private static final class RecordingDispatcher implements HookNotifyDispatcher {

    private final List<String> messages = new CopyOnWriteArrayList<>();
    private final AtomicInteger attempts = new AtomicInteger();
    private volatile RuntimeException failure;

    private void failWith(RuntimeException next) {
      this.failure = next;
    }

    private int attempts() {
      return attempts.get();
    }

    @Override
    public void dispatch(String channelName, String sanitizedMessage) {
      attempts.incrementAndGet();
      if (failure != null) {
        throw failure;
      }
      messages.add(sanitizedMessage);
    }
  }
}
