package com.sableos.core.hook;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.interaction.ExecutionOutcome;
import com.sableos.core.interaction.ExecutionPhase;
import com.sableos.core.interaction.InteractionPolicy;
import com.sableos.core.interaction.InteractionStatus;
import com.sableos.core.interaction.InteractionType;
import com.sableos.core.interaction.ResolvedTarget;
import com.sableos.core.interaction.RunInteraction;
import com.sableos.core.interaction.TargetVersionResolver;
import com.sableos.core.profile.Profile;
import com.sableos.core.profile.ProfileContext;
import com.sableos.core.provider.ToolCallRequest;
import com.sableos.core.run.RunContext;
import com.sableos.core.run.RunMode;
import com.sableos.core.tool.ToolAuthorizationService;
import com.sableos.core.tool.ToolExecutionMode;
import com.sableos.core.tool.ToolExecutor;
import com.sableos.core.tool.ToolGrant;
import com.sableos.core.tool.ToolResult;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** TC-029-02：审批先于 PRE_TOOL、PRE_TOOL 暂停期间撤权与审批目标版本漂移必须被复检拦截（FR-003、SC-001）。 */
class PreToolReCheckConcurrencyTest {

  private static final String SESSION_ID = "s-1";
  private static final String RUN_ID = "run-1";
  private static final String TOOL = "counting_action";

  @Test
  @DisplayName("未批准样本在步骤 (2) 阻断，PRE_TOOL 零触发、工具零执行")
  void unapproved_isBlockedBeforeAnyHook() {
    try (Fixture fixture = new Fixture(true)) {
      RunContext context = HookTestFixtures.runContext(RUN_ID, SESSION_ID, RunMode.NORMAL);
      context.interactiveEnabled(true);
      context.interactionPolicy(new InteractionPolicy(Set.of(TOOL), Set.of("ADMIN"), true));
      Profile profile = HookTestFixtures.profile("daily-report", TOOL);
      ProfileContext.set(profile);
      ToolResult result;
      try (RunContext.Scope ignored = RunContext.open(context)) {
        result =
            fixture.executor.executeInteractive(
                SESSION_ID, new ToolCallRequest("call-1", TOOL, "{}"));
      } finally {
        ProfileContext.clear();
      }
      assertThat(result.success()).isFalse();
      assertThat(result.errorMessage()).contains("审批目标无法解析");
      assertThat(fixture.tool.executions()).isZero();
      assertThat(fixture.auditor.findByRunId(RUN_ID)).isEmpty();
      assertThat(fixture.handler.calls()).isZero();
    }
  }

  @Test
  @DisplayName("PRE_TOOL 暂停期间撤权：步骤 (4a) 拦截，工具零执行且审计含 TOOL_REVOKED")
  void revokedDuringHook_isBlockedByReCheck() throws Exception {
    try (Fixture fixture = new Fixture(true)) {
      fixture.handler.blockUntilReleased();
      Profile profile = HookTestFixtures.profile("daily-report", TOOL);
      RunContext context = HookTestFixtures.runContext(RUN_ID, SESSION_ID, RunMode.NORMAL);
      AtomicReference<ToolResult> outcome = new AtomicReference<>();
      Thread worker =
          Thread.ofVirtual()
              .start(
                  () -> {
                    ProfileContext.set(profile);
                    try (RunContext.Scope ignored = RunContext.open(context)) {
                      outcome.set(
                          fixture.executor.execute(
                              SESSION_ID, new ToolCallRequest("call-1", TOOL, "{}")));
                    } finally {
                      ProfileContext.clear();
                    }
                  });

      assertThat(fixture.handler.entered().await(2, TimeUnit.SECONDS)).isTrue();
      context.toolGrant(ToolGrant.fromProfile(profile).revoke(TOOL));
      fixture.handler.release().countDown();
      worker.join(5_000L);

      assertThat(outcome.get()).isNotNull();
      assertThat(outcome.get().success()).isFalse();
      assertThat(outcome.get().errorMessage()).contains("TOOL_REVOKED");
      assertThat(fixture.tool.executions()).isZero();
      List<HookExecutionRecord> hooks = fixture.auditor.findByRunId(RUN_ID);
      assertThat(hooks).hasSize(1);
      assertThat(hooks.get(0).status()).isEqualTo(HookExecutionStatus.SUCCEEDED);
      assertThat(hooks.get(0).decision()).isEqualTo(HookDecision.ALLOW);
      List<com.sableos.core.tool.ToolInvocationAuditEntry> invocations =
          fixture.toolAuditor.entries();
      assertThat(invocations).isNotEmpty();
      assertThat(invocations.get(invocations.size() - 1).executionMode())
          .isEqualTo(ToolExecutionMode.DENIED);
      assertThat(invocations.get(invocations.size() - 1).errorMessage()).contains("TOOL_REVOKED");
    }
  }

  @Test
  @DisplayName("PRE_TOOL 暂停期间审批目标版本变化：步骤 (4b) 拦截，工具零执行")
  void targetVersionDrift_isBlockedByReCheck() throws Exception {
    try (Fixture fixture = new Fixture(false)) {
      fixture.handler.blockUntilReleased();
      AtomicReference<ResolvedTarget> live = new AtomicReference<>(target("v1"));
      TargetVersionResolver resolver =
          new TargetVersionResolver() {
            @Override
            public boolean supports(String toolName) {
              return true;
            }

            @Override
            public Optional<ResolvedTarget> resolve(String toolName, String rawArgumentsJson) {
              return Optional.of(live.get());
            }
          };
      ToolExecutor executor =
          new ToolExecutor(
              new HookTestFixtures.Catalog(fixture.tool),
              fixture.toolAuditor,
              HookTestFixtures.sanitizer(),
              new ToolAuthorizationService.ToolAuthorizationServiceImpl(
                  new HookTestFixtures.Catalog(fixture.tool)),
              new InteractionPolicy(Set.of(TOOL), Set.of("ADMIN"), false),
              resolver,
              null,
              null,
              Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC),
              null,
              null,
              fixture.engine);
      Profile profile = HookTestFixtures.profile("daily-report", TOOL);
      RunContext context = HookTestFixtures.runContext(RUN_ID, SESSION_ID, RunMode.NORMAL);
      AtomicReference<ToolResult> outcome = new AtomicReference<>();
      AtomicReference<Throwable> failure = new AtomicReference<>();
      Thread worker =
          Thread.ofVirtual()
              .start(
                  () -> {
                    ProfileContext.set(profile);
                    try (RunContext.Scope ignored = RunContext.open(context)) {
                      outcome.set(
                          executor.applyInteraction(
                              SESSION_ID,
                              new ToolCallRequest("call-1", TOOL, "{\"channel\":\"ops\"}"),
                              approvedInteraction()));
                    } catch (RuntimeException error) {
                      failure.set(error);
                    } finally {
                      ProfileContext.clear();
                    }
                  });

      assertThat(fixture.handler.entered().await(2, TimeUnit.SECONDS)).isTrue();
      live.set(target("v2"));
      fixture.handler.release().countDown();
      worker.join(5_000L);

      assertThat(failure.get()).isNull();
      assertThat(outcome.get()).isNotNull();
      assertThat(outcome.get().success()).isFalse();
      assertThat(outcome.get().errorMessage()).contains("审批目标已变化");
      assertThat(fixture.tool.executions()).isZero();
      List<HookExecutionRecord> hooks = fixture.auditor.findByRunId(RUN_ID);
      assertThat(hooks).hasSize(1);
      assertThat(hooks.get(0).status()).isEqualTo(HookExecutionStatus.SUCCEEDED);
      assertThat(hooks.get(0).decision()).isEqualTo(HookDecision.ALLOW);
    }
  }

  private static ResolvedTarget target(String version) {
    return new ResolvedTarget(TOOL, "ops", "receiver-a", version, "hash", "channel=ops", false);
  }

  private static RunInteraction approvedInteraction() {
    Instant now = Instant.parse("2026-01-01T00:00:00Z");
    return new RunInteraction(
        "req-1",
        RUN_ID,
        SESSION_ID,
        "trace",
        InteractionType.APPROVAL,
        InteractionStatus.APPROVED,
        "user-a",
        Set.of(),
        Set.of("ADMIN"),
        "call-1",
        TOOL,
        "ops",
        "receiver-a",
        "v1",
        "hash",
        "channel=ops",
        "{}",
        "approver",
        null,
        null,
        now,
        ExecutionPhase.DISPATCHING,
        ExecutionOutcome.UNKNOWN,
        null,
        null,
        1L,
        now.plusSeconds(900),
        now,
        now);
  }

  /** 授权服务真实实现 + 可暂停 PRE_TOOL 的引擎。 */
  private static final class Fixture implements AutoCloseable {

    private final HookTestFixtures.InMemoryHookRuleStore store =
        new HookTestFixtures.InMemoryHookRuleStore();
    private final HookTestFixtures.InMemoryHookExecutionAuditor auditor =
        new HookTestFixtures.InMemoryHookExecutionAuditor();
    private final HookTestFixtures.RecordingToolInvocationAuditor toolAuditor =
        new HookTestFixtures.RecordingToolInvocationAuditor();
    private final HookTestFixtures.CountingTool tool =
        new HookTestFixtures.CountingTool(TOOL, ToolResult.success("ok"));
    private final BlockingHandler handler = new BlockingHandler();
    private final DefaultLifecycleHookEngine engine;
    private final ToolExecutor executor;

    private Fixture(boolean withAuthorization) {
      store.add(
          HookTestFixtures.rule(
              "rule-block",
              "rule-block",
              HookPoint.PRE_TOOL,
              10,
              HookActionType.RULE_VALIDATE,
              Map.of(),
              2_000));
      engine =
          new DefaultLifecycleHookEngine(
              store,
              auditor,
              null,
              HookEngineProperties.defaults(),
              HookTestFixtures.sanitizer(),
              List.of(handler),
              Clock.systemUTC());
      ToolAuthorizationService authorization =
          withAuthorization
              ? new ToolAuthorizationService.ToolAuthorizationServiceImpl(
                  new HookTestFixtures.Catalog(tool))
              : null;
      executor =
          new ToolExecutor(
              new HookTestFixtures.Catalog(tool),
              toolAuditor,
              HookTestFixtures.sanitizer(),
              authorization,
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

  /** 在门闩上暂停的 PRE_TOOL 处理器。 */
  private static final class BlockingHandler implements HookActionHandler {

    private final CountDownLatch entered = new CountDownLatch(1);
    private final CountDownLatch release = new CountDownLatch(1);
    private final AtomicReference<Boolean> blocking = new AtomicReference<>(Boolean.FALSE);

    private void blockUntilReleased() {
      blocking.set(Boolean.TRUE);
    }

    CountDownLatch entered() {
      return entered;
    }

    CountDownLatch release() {
      return release;
    }

    int calls() {
      return blocking.get() ? 1 : 0;
    }

    @Override
    public HookActionType actionType() {
      return HookActionType.RULE_VALIDATE;
    }

    @Override
    public HandlerOutcome execute(HookRule rule, HookContext context) {
      if (Boolean.TRUE.equals(blocking.get())) {
        entered.countDown();
        try {
          release.await();
        } catch (InterruptedException interrupted) {
          Thread.currentThread().interrupt();
        }
      }
      return new HandlerOutcome(
          HookDecision.ALLOW, HookExecutionStatus.SUCCEEDED, HookExecutionMode.REAL, "允许");
    }
  }
}
