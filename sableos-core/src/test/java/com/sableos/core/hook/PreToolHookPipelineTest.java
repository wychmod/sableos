package com.sableos.core.hook;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.profile.Profile;
import com.sableos.core.profile.ProfileContext;
import com.sableos.core.provider.ToolCallRequest;
import com.sableos.core.run.RunContext;
import com.sableos.core.run.RunMode;
import com.sableos.core.tool.ToolExecutionMode;
import com.sableos.core.tool.ToolExecutor;
import com.sableos.core.tool.ToolResult;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** TC-029-01：前置允许、拒绝、超时与缺失决定的 6 步管道行为与执行顺序（FR-001、FR-002、SC-001）。 */
class PreToolHookPipelineTest {

  private static final String SESSION_ID = "s-1";
  private static final String RUN_ID = "run-1";
  private static final String TOOL = "counting_action";

  @Test
  @DisplayName("两条规则均 ALLOW 时真实执行一次，执行顺序为 1、2")
  void bothAllow_executesToolOnce() {
    try (Fixture fixture = new Fixture()) {
      fixture.handler.script("rule-first", context -> allow("first"));
      fixture.handler.script("rule-second", context -> allow("second"));

      ToolResult result = run(fixture);

      assertThat(result.success()).isTrue();
      assertThat(fixture.tool.executions()).isEqualTo(1);
      List<HookExecutionRecord> records = fixture.auditor.findByRunId(RUN_ID);
      assertThat(records).hasSize(2);
      assertThat(records.get(0).hookName()).isEqualTo("rule-first");
      assertThat(records.get(0).executionOrder()).isEqualTo(1);
      assertThat(records.get(0).status()).isEqualTo(HookExecutionStatus.SUCCEEDED);
      assertThat(records.get(1).hookName()).isEqualTo("rule-second");
      assertThat(records.get(1).executionOrder()).isEqualTo(2);
      assertThat(records.get(1).status()).isEqualTo(HookExecutionStatus.SUCCEEDED);
    }
  }

  @Test
  @DisplayName("第二条规则显式 DENY 时零执行，且写入 DENIED 审计与可读原因")
  void secondDeny_blocksWithoutExecution() {
    try (Fixture fixture = new Fixture()) {
      fixture.handler.script("rule-first", context -> allow("first"));
      fixture.handler.script(
          "rule-second",
          context ->
              new HookActionHandler.HandlerOutcome(
                  HookDecision.DENY, HookExecutionStatus.DENIED, HookExecutionMode.REAL, "禁止目标环境"));

      ToolResult result = run(fixture);

      assertThat(result.success()).isFalse();
      assertThat(result.errorMessage()).contains("[DENIED:HOOK_PRE_TOOL]");
      assertThat(result.errorMessage()).contains("rule-second");
      assertThat(fixture.tool.executions()).isZero();
      List<HookExecutionRecord> records = fixture.auditor.findByRunId(RUN_ID);
      assertThat(records).hasSize(2);
      assertThat(records.get(0).status()).isEqualTo(HookExecutionStatus.SUCCEEDED);
      assertThat(records.get(1).status()).isEqualTo(HookExecutionStatus.DENIED);
      assertThat(records.get(1).reason()).contains("禁止目标环境");
      assertThat(records.get(1).executionOrder()).isEqualTo(2);
      assertDeniedToolInvocation(fixture);
    }
  }

  @Test
  @DisplayName("第二条规则超过单规则时限时按 TIMEOUT 阻断，且不长期挂起")
  void secondTimeout_blocks() {
    CountDownLatch never = new CountDownLatch(1);
    try (Fixture fixture = new Fixture()) {
      fixture.handler.script("rule-first", context -> allow("first"));
      fixture.handler.script(
          "rule-second",
          context -> {
            try {
              never.await();
            } catch (InterruptedException interrupted) {
              Thread.currentThread().interrupt();
            }
            return allow("由中断兜底");
          });

      long started = System.nanoTime();
      ToolResult result = run(fixture);
      long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);

      assertThat(result.success()).isFalse();
      assertThat(fixture.tool.executions()).isZero();
      assertThat(elapsedMs).isLessThan(5_000L);
      List<HookExecutionRecord> records = fixture.auditor.findByRunId(RUN_ID);
      assertThat(records).hasSize(2);
      assertThat(records.get(1).status()).isEqualTo(HookExecutionStatus.TIMEOUT);
      assertThat(records.get(1).reason()).contains("超时");
      assertDeniedToolInvocation(fixture);
    } finally {
      never.countDown();
    }
  }

  @Test
  @DisplayName("第二条规则返回 null 决定时按 INVALID_DECISION fail-closed 阻断")
  void secondMissingDecision_blocks() {
    try (Fixture fixture = new Fixture()) {
      fixture.handler.script("rule-first", context -> allow("first"));
      fixture.handler.script("rule-second", context -> null);

      ToolResult result = run(fixture);

      assertThat(result.success()).isFalse();
      assertThat(fixture.tool.executions()).isZero();
      List<HookExecutionRecord> records = fixture.auditor.findByRunId(RUN_ID);
      assertThat(records).hasSize(2);
      assertThat(records.get(1).status()).isEqualTo(HookExecutionStatus.INVALID_DECISION);
      assertDeniedToolInvocation(fixture);
    }
  }

  @Test
  @DisplayName("第二条规则抛出异常时按 FAILED fail-closed 阻断")
  void secondThrows_blocks() {
    try (Fixture fixture = new Fixture()) {
      fixture.handler.script("rule-first", context -> allow("first"));
      fixture.handler.script(
          "rule-second",
          context -> {
            throw new IllegalStateException("处理器爆炸");
          });

      ToolResult result = run(fixture);

      assertThat(result.success()).isFalse();
      assertThat(fixture.tool.executions()).isZero();
      List<HookExecutionRecord> records = fixture.auditor.findByRunId(RUN_ID);
      assertThat(records.get(1).status()).isEqualTo(HookExecutionStatus.FAILED);
      assertThat(records.get(1).reason()).contains("处理器爆炸");
      assertDeniedToolInvocation(fixture);
    }
  }

  private static ToolResult run(Fixture fixture) {
    Profile profile = HookTestFixtures.profile("daily-report", TOOL);
    ProfileContext.set(profile);
    try (RunContext.Scope ignored =
        RunContext.open(HookTestFixtures.runContext(RUN_ID, SESSION_ID, RunMode.NORMAL))) {
      return fixture.executor.execute(
          SESSION_ID, new ToolCallRequest("call-1", TOOL, "{\"channel\":\"staging\"}"));
    } finally {
      ProfileContext.clear();
    }
  }

  private static void assertDeniedToolInvocation(Fixture fixture) {
    List<com.sableos.core.tool.ToolInvocationAuditEntry> entries = fixture.toolAuditor.entries();
    assertThat(entries).isNotEmpty();
    com.sableos.core.tool.ToolInvocationAuditEntry last = entries.get(entries.size() - 1);
    assertThat(last.executionMode()).isEqualTo(ToolExecutionMode.DENIED);
    assertThat(last.errorMessage()).startsWith("[DENIED:HOOK_PRE_TOOL]");
  }

  private static HookActionHandler.HandlerOutcome allow(String reason) {
    return new HookActionHandler.HandlerOutcome(
        HookDecision.ALLOW, HookExecutionStatus.SUCCEEDED, HookExecutionMode.REAL, reason);
  }

  /** 每个用例独立夹具：规则、审计与引擎互不串味。 */
  private static final class Fixture implements AutoCloseable {

    private final HookTestFixtures.InMemoryHookRuleStore store =
        new HookTestFixtures.InMemoryHookRuleStore();
    private final HookTestFixtures.InMemoryHookExecutionAuditor auditor =
        new HookTestFixtures.InMemoryHookExecutionAuditor();
    private final HookTestFixtures.RecordingToolInvocationAuditor toolAuditor =
        new HookTestFixtures.RecordingToolInvocationAuditor();
    private final HookTestFixtures.CountingTool tool =
        new HookTestFixtures.CountingTool(TOOL, ToolResult.success("ok"));
    private final ScriptedHandler handler = new ScriptedHandler(HookActionType.RULE_VALIDATE);
    private final DefaultLifecycleHookEngine engine;
    private final ToolExecutor executor;

    private Fixture() {
      store.add(
          HookTestFixtures.rule(
              "rule-first",
              "rule-first",
              HookPoint.PRE_TOOL,
              10,
              HookActionType.RULE_VALIDATE,
              Map.of(),
              250),
          HookTestFixtures.rule(
              "rule-second",
              "rule-second",
              HookPoint.PRE_TOOL,
              20,
              HookActionType.RULE_VALIDATE,
              Map.of(),
              250));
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

    @Override
    public void close() {
      engine.close();
    }
  }

  /** 按规则 ID 编排结果的测试处理器。 */
  private static final class ScriptedHandler implements HookActionHandler {

    private final HookActionType actionType;
    private final ConcurrentMap<String, Function<HookContext, HandlerOutcome>> scripts =
        new ConcurrentHashMap<>();
    private final AtomicInteger calls = new AtomicInteger();

    private ScriptedHandler(HookActionType actionType) {
      this.actionType = actionType;
    }

    private void script(String ruleId, Function<HookContext, HandlerOutcome> script) {
      scripts.put(ruleId, script);
    }

    @Override
    public HookActionType actionType() {
      return actionType;
    }

    @Override
    public HandlerOutcome execute(HookRule rule, HookContext context) {
      calls.incrementAndGet();
      Function<HookContext, HandlerOutcome> script = scripts.get(rule.id());
      if (script == null) {
        return new HandlerOutcome(
            HookDecision.ALLOW, HookExecutionStatus.SUCCEEDED, HookExecutionMode.REAL, "默认允许");
      }
      return script.apply(context);
    }
  }
}
