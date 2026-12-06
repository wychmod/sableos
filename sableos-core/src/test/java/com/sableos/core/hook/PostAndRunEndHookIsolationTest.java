package com.sableos.core.hook;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.delegation.MemoryRunStore;
import com.sableos.core.profile.Profile;
import com.sableos.core.profile.ProfileContext;
import com.sableos.core.provider.ToolCallRequest;
import com.sableos.core.run.MutableClock;
import com.sableos.core.run.RunContext;
import com.sableos.core.run.RunCoordinator;
import com.sableos.core.run.RunEvent;
import com.sableos.core.run.RunEventBus;
import com.sableos.core.run.RunEventSink;
import com.sableos.core.run.RunEventSubscriber;
import com.sableos.core.run.RunEventType;
import com.sableos.core.run.RunMode;
import com.sableos.core.run.RunRecord;
import com.sableos.core.run.RunStatus;
import com.sableos.core.tool.ToolExecutor;
import com.sableos.core.tool.ToolResult;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** TC-029-03：后置 Hook 超时只落自身审计，健康兄弟完成，原工具结果与运行终态保持真实且唯一（FR-004、FR-005、SC-002）。 */
class PostAndRunEndHookIsolationTest {

  private static final String SESSION_ID = "s-1";
  private static final String RUN_ID = "run-1";
  private static final String TOOL = "counting_action";
  private static final String EVENT_ID = "evt-finished-1";

  @Test
  @DisplayName("工具成功：POST_TOOL 健康处理完成、超时处理独立记录，原结果不变")
  void postTool_success_isolatesTimeoutSibling() {
    PostFixture fixture = new PostFixture(ToolResult.success("原始结果"), EVENT_ID);
    RunEventSink sink = fixture.sink();
    ToolResult result = fixture.execute(sink);

    assertThat(result.success()).isTrue();
    assertThat(result.content()).isEqualTo("原始结果");
    List<HookExecutionRecord> hooks = fixture.auditor.findByRunId(RUN_ID);
    assertThat(hooks).hasSize(2);
    assertThat(hooks).allMatch(record -> EVENT_ID.equals(record.eventId()));
    assertThat(statusOf(hooks, "post-healthy")).isEqualTo(HookExecutionStatus.SUCCEEDED);
    assertThat(statusOf(hooks, "post-slow")).isEqualTo(HookExecutionStatus.TIMEOUT);
    assertThat(fixture.toolAuditor.entries()).hasSize(1);
    assertThat(fixture.toolAuditor.entries().get(0).success()).isTrue();
  }

  @Test
  @DisplayName("工具失败：POST_TOOL 失败结果原样保留，后置超时不篡改")
  void postTool_failure_keepsOriginalResult() {
    PostFixture fixture = new PostFixture(ToolResult.failure("工具失败原因", true), "evt-finished-2");
    ToolResult result = fixture.execute(fixture.sink());

    assertThat(result.success()).isFalse();
    assertThat(result.errorMessage()).isEqualTo("工具失败原因");
    List<HookExecutionRecord> hooks = fixture.auditor.findByRunId(RUN_ID);
    assertThat(statusOf(hooks, "post-healthy")).isEqualTo(HookExecutionStatus.SUCCEEDED);
    assertThat(statusOf(hooks, "post-slow")).isEqualTo(HookExecutionStatus.TIMEOUT);
  }

  @Test
  @DisplayName("RUN_END：唯一 RUN_TERMINAL、健康处理完成、超时处理独立记录且同 eventId")
  void runEnd_isolatesTimeoutAndKeepsSingleTerminal() {
    HookTestFixtures.InMemoryHookRuleStore store = new HookTestFixtures.InMemoryHookRuleStore();
    store.add(
        HookTestFixtures.rule(
            "run-slow", "run-slow", HookPoint.RUN_END, 10, HookActionType.AUDIT_LOG, Map.of(), 150),
        HookTestFixtures.rule(
            "run-healthy",
            "run-healthy",
            HookPoint.RUN_END,
            20,
            HookActionType.AUDIT_LOG,
            Map.of(),
            2000));
    HookTestFixtures.InMemoryHookExecutionAuditor auditor =
        new HookTestFixtures.InMemoryHookExecutionAuditor();
    ScriptedHandler handler = new ScriptedHandler();
    handler.slow("run-slow");
    handler.healthy("run-healthy");
    DefaultLifecycleHookEngine engine =
        new DefaultLifecycleHookEngine(
            store,
            auditor,
            null,
            HookEngineProperties.defaults(),
            HookTestFixtures.sanitizer(),
            List.of(handler),
            Clock.systemUTC());
    try {
      MemoryRunStore runStore = new MemoryRunStore();
      RunEventBus bus = new RunEventBus(32);
      List<RunEvent> events = new CopyOnWriteArrayList<>();
      RunCoordinator coordinator =
          new RunCoordinator(
              runStore,
              bus,
              new MutableClock(Instant.parse("2026-12-03T00:00:00Z")),
              Duration.ofSeconds(60),
              HookTestFixtures.sanitizer(),
              false,
              engine);
      final String acceptedRunId =
          coordinator.accept(
              new RunCoordinator.Request(
                  SESSION_ID,
                  "daily-report",
                  "web_stream",
                  RunMode.NORMAL,
                  "user-a",
                  "trace",
                  null,
                  null));
      bus.subscribe(
          acceptedRunId,
          new RunEventSubscriber() {
            @Override
            public boolean offer(RunEvent event) {
              events.add(event);
              return true;
            }

            @Override
            public void closeOnOverflow() {}

            @Override
            public void close() {}
          });
      coordinator.publishAccepted(acceptedRunId);
      coordinator.markRunning(acceptedRunId);
      RunRecord terminal = coordinator.complete(acceptedRunId);
      coordinator.close();

      assertThat(terminal.status()).isEqualTo(RunStatus.COMPLETED);
      List<RunEvent> terminals =
          events.stream().filter(event -> event.type() == RunEventType.RUN_TERMINAL).toList();
      assertThat(terminals).hasSize(1);
      String terminalEventId = terminals.get(0).eventId();
      List<HookExecutionRecord> hooks = auditor.findByRunId(acceptedRunId);
      assertThat(hooks).hasSize(2);
      assertThat(hooks).allMatch(record -> terminalEventId.equals(record.eventId()));
      assertThat(statusOf(hooks, "run-healthy")).isEqualTo(HookExecutionStatus.SUCCEEDED);
      assertThat(statusOf(hooks, "run-slow")).isEqualTo(HookExecutionStatus.TIMEOUT);
    } finally {
      engine.close();
    }
  }

  @Test
  @DisplayName("短超时 Hook 即便已跑完，只要晚于自身期限仍记 TIMEOUT，不被慢兄弟的等待窗口掩盖")
  void shortTimeoutStillTimesOutWhenSlowSiblingHoldsTheWindow() {
    HookTestFixtures.InMemoryHookRuleStore store = new HookTestFixtures.InMemoryHookRuleStore();
    // 慢兄弟排在前：timeout 2000ms、实际跑 600ms；短超时排在后面：timeout 150ms、实际跑 300ms。
    store.add(
        HookTestFixtures.rule(
            "hold-window",
            "hold-window",
            HookPoint.POST_TOOL,
            10,
            HookActionType.AUDIT_LOG,
            Map.of(),
            2000),
        HookTestFixtures.rule(
            "short-timeout",
            "short-timeout",
            HookPoint.POST_TOOL,
            20,
            HookActionType.AUDIT_LOG,
            Map.of(),
            150));
    HookTestFixtures.InMemoryHookExecutionAuditor auditor =
        new HookTestFixtures.InMemoryHookExecutionAuditor();
    ScriptedHandler handler = new ScriptedHandler();
    // hold-window 睡 600ms 后成功；short-timeout 睡 300ms 后成功——两者都「最终成功」，但后者已超自身期限。
    handler.busy("hold-window", 600L);
    handler.busy("short-timeout", 300L);
    DefaultLifecycleHookEngine engine =
        new DefaultLifecycleHookEngine(
            store,
            auditor,
            null,
            HookEngineProperties.defaults(),
            HookTestFixtures.sanitizer(),
            List.of(handler),
            Clock.systemUTC());
    try {
      ToolExecutor executor =
          new ToolExecutor(
              new HookTestFixtures.Catalog(
                  new HookTestFixtures.CountingTool(TOOL, ToolResult.success("ok"))),
              new HookTestFixtures.RecordingToolInvocationAuditor(),
              HookTestFixtures.sanitizer(),
              null,
              null,
              null,
              null,
              null,
              Clock.systemUTC(),
              null,
              null,
              engine);
      Profile profile = HookTestFixtures.profile("daily-report", TOOL);
      ProfileContext.set(profile);
      try (RunContext.Scope ignored =
          RunContext.open(HookTestFixtures.runContext(RUN_ID, SESSION_ID, RunMode.NORMAL, null))) {
        executor.execute(SESSION_ID, new ToolCallRequest("call-1", TOOL, "{}"));
      } finally {
        ProfileContext.clear();
      }

      List<HookExecutionRecord> hooks = auditor.findByRunId(RUN_ID);
      assertThat(statusOf(hooks, "hold-window")).isEqualTo(HookExecutionStatus.SUCCEEDED);
      assertThat(statusOf(hooks, "short-timeout")).isEqualTo(HookExecutionStatus.TIMEOUT);
    } finally {
      engine.close();
    }
  }

  private static HookExecutionStatus statusOf(List<HookExecutionRecord> records, String hookName) {
    return records.stream()
        .filter(record -> hookName.equals(record.hookName()))
        .findFirst()
        .map(HookExecutionRecord::status)
        .orElse(null);
  }

  /** 一组 POST_TOOL 夹具：一个超时、一个健康。 */
  private static final class PostFixture implements AutoCloseable {

    private final HookTestFixtures.InMemoryHookRuleStore store =
        new HookTestFixtures.InMemoryHookRuleStore();
    private final HookTestFixtures.InMemoryHookExecutionAuditor auditor =
        new HookTestFixtures.InMemoryHookExecutionAuditor();
    private final HookTestFixtures.RecordingToolInvocationAuditor toolAuditor =
        new HookTestFixtures.RecordingToolInvocationAuditor();
    private final HookTestFixtures.CountingTool tool;
    private final ScriptedHandler handler = new ScriptedHandler();
    private final DefaultLifecycleHookEngine engine;
    private final ToolExecutor executor;
    private final String eventId;

    private PostFixture(ToolResult toolResult, String eventId) {
      this.tool = new HookTestFixtures.CountingTool(TOOL, toolResult);
      this.eventId = eventId;
      store.add(
          HookTestFixtures.rule(
              "post-slow",
              "post-slow",
              HookPoint.POST_TOOL,
              10,
              HookActionType.AUDIT_LOG,
              Map.of(),
              150),
          HookTestFixtures.rule(
              "post-healthy",
              "post-healthy",
              HookPoint.POST_TOOL,
              20,
              HookActionType.AUDIT_LOG,
              Map.of(),
              2000));
      handler.slow("post-slow");
      handler.healthy("post-healthy");
      engine =
          new DefaultLifecycleHookEngine(
              store,
              auditor,
              null,
              HookEngineProperties.defaults(),
              HookTestFixtures.sanitizer(),
              List.of(handler),
              Clock.systemUTC());
      executor =
          new ToolExecutor(
              new HookTestFixtures.Catalog(tool),
              toolAuditor,
              HookTestFixtures.sanitizer(),
              null,
              null,
              null,
              null,
              null,
              Clock.systemUTC(),
              null,
              null,
              engine);
    }

    private RunEventSink sink() {
      return (type, payload) ->
          new RunEvent(
              eventId,
              RUN_ID,
              SESSION_ID,
              null,
              2L,
              type,
              Instant.parse("2026-12-03T00:00:00Z"),
              payload);
    }

    private ToolResult execute(RunEventSink sink) {
      Profile profile = HookTestFixtures.profile("daily-report", TOOL);
      ProfileContext.set(profile);
      try (RunContext.Scope ignored =
          RunContext.open(HookTestFixtures.runContext(RUN_ID, SESSION_ID, RunMode.NORMAL, sink))) {
        return executor.execute(SESSION_ID, new ToolCallRequest("call-1", TOOL, "{}"));
      } finally {
        ProfileContext.clear();
      }
    }

    @Override
    public void close() {
      engine.close();
    }
  }

  /** 按规则 ID 编排后置结果。 */
  private static final class ScriptedHandler implements HookActionHandler {

    private final ConcurrentMap<String, Function<HookContext, HandlerOutcome>> scripts =
        new ConcurrentHashMap<>();

    /**
     * 「慢但最终成功」：睡眠明显超过自身 150ms 超时后返回 SUCCEEDED。
     *
     * <p>用于防回归——若等待窗口按整批最长超时计算，这条规则会被慢兄弟拖成 SUCCEEDED 而不是 TIMEOUT。
     */
    private void slow(String ruleId) {
      scripts.put(
          ruleId,
          context -> {
            try {
              Thread.sleep(600L);
            } catch (InterruptedException interrupted) {
              Thread.currentThread().interrupt();
            }
            return healthyOutcome("慢处理最终完成");
          });
    }

    private void healthy(String ruleId) {
      scripts.put(ruleId, context -> healthyOutcome("健康处理完成"));
    }

    /** 睡指定毫秒后返回成功；用于验证「最终成功但已超自身期限」仍必须记 TIMEOUT。 */
    private void busy(String ruleId, long sleepMs) {
      scripts.put(
          ruleId,
          context -> {
            try {
              Thread.sleep(sleepMs);
            } catch (InterruptedException interrupted) {
              Thread.currentThread().interrupt();
            }
            return healthyOutcome("慢处理最终完成");
          });
    }

    @Override
    public HookActionType actionType() {
      return HookActionType.AUDIT_LOG;
    }

    @Override
    public HandlerOutcome execute(HookRule rule, HookContext context) {
      Function<HookContext, HandlerOutcome> script = scripts.get(rule.id());
      return script == null ? healthyOutcome("默认完成") : script.apply(context);
    }

    private static HandlerOutcome healthyOutcome(String reason) {
      return new HandlerOutcome(
          null, HookExecutionStatus.SUCCEEDED, HookExecutionMode.REAL, reason);
    }
  }
}
