package com.sableos.core.tool;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.core.hook.HookExecutionResult;
import com.sableos.core.hook.LifecycleHookEngine;
import com.sableos.core.hook.PreToolHookOutcome;
import com.sableos.core.interaction.ExecutionOutcome;
import com.sableos.core.interaction.ExecutionPhase;
import com.sableos.core.interaction.InteractionPolicy;
import com.sableos.core.interaction.InteractionSandboxChecker;
import com.sableos.core.interaction.InteractionStatus;
import com.sableos.core.interaction.InteractionStore;
import com.sableos.core.interaction.InteractionType;
import com.sableos.core.interaction.ResolvedTarget;
import com.sableos.core.interaction.RunInteraction;
import com.sableos.core.interaction.RunSuspendException;
import com.sableos.core.interaction.TargetVersionResolver;
import com.sableos.core.profile.Profile;
import com.sableos.core.profile.ProfileContext;
import com.sableos.core.provider.ToolCallRequest;
import com.sableos.core.run.CancellationToken;
import com.sableos.core.run.RunCancelledException;
import com.sableos.core.run.RunContext;
import com.sableos.core.run.RunMode;
import com.sableos.core.run.RunTimedOutException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.ArgumentMatchers;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/**
 * 022：审批目标解析、挂起载荷与批准后执行前复检（040 留证）。
 *
 * <p>本类把 022 已实现、但此前从未被断言过的分支钉成回归用例：挂起时目标五字段完好可达；批准后的取消 / 授权撤销 / 目标漂移 / 沙箱预检四类复检各自拒绝，且工具 {@code
 * execute()} 零调用、至少留一条失败审计。
 */
@ExtendWith(MockitoExtension.class)
class ToolExecutorApprovalTest {

  private static final String TOOL = "http_post";
  private static final String SESSION = "s-1";
  private static final Instant FIXED_NOW = Instant.parse("2026-01-01T00:00:00Z");
  private static final Clock CLOCK = Clock.fixed(FIXED_NOW, ZoneOffset.UTC);
  private static final ObjectMapper MAPPER = new ObjectMapper();

  @Mock ToolCatalog catalog;
  @Mock ToolInvocationAuditor auditor;
  @Mock SableTool tool;

  // ---------------------------------------------------------------- 022 原有用例

  @Test
  @DisplayName("审批目标解析为空时拒绝执行，不调用工具")
  void unresolvedApprovalTargetIsDenied() {
    TargetVersionResolver resolver =
        new TargetVersionResolver() {
          @Override
          public boolean supports(String toolName) {
            return true;
          }

          @Override
          public Optional<ResolvedTarget> resolve(String toolName, String rawArgumentsJson) {
            return Optional.empty();
          }
        };
    ToolExecutor executor =
        new ToolExecutor(
            catalog,
            auditor,
            null,
            null,
            new InteractionPolicy(Set.of("http_post"), Set.of("ADMIN"), true),
            resolver,
            null,
            null,
            Clock.systemUTC());
    RunContext context = context();
    context.interactiveEnabled(true);
    context.interactionPolicy(new InteractionPolicy(Set.of("http_post"), Set.of("ADMIN"), true));

    ToolResult result;
    try (RunContext.Scope ignored = RunContext.open(context)) {
      result = executor.executeInteractive("s-1", new ToolCallRequest("call-1", "http_post", "{}"));
    }

    assertThat(result.success()).isFalse();
    assertThat(result.errorMessage()).contains("审批目标无法解析");
    verify(tool, never()).execute(org.mockito.ArgumentMatchers.any());
    // 040：解析为空即拒绝，也必须留下一条失败审计（DENIED，execute() 零调用）。
    assertThat(audits())
        .singleElement()
        .satisfies(
            entry -> {
              assertThat(entry.success()).isFalse();
              assertThat(entry.executionMode()).isEqualTo(ToolExecutionMode.DENIED);
              assertThat(entry.errorMessage()).contains("审批目标无法解析");
            });
  }

  @Test
  @DisplayName("批准执行成功后把 tool_invocations.id 交给交互存储")
  void approvedExecutionPersistsInvocationId() {
    ResolvedTarget target =
        new ResolvedTarget(
            "http_post", "hook", "https://hooks.example/a", "v1", "hash", "url", false);
    when(catalog.find("http_post")).thenReturn(tool);
    when(tool.execute(org.mockito.ArgumentMatchers.any())).thenReturn(ToolResult.success("sent"));
    AtomicLong seen = new AtomicLong(-1L);
    InteractionStore store =
        new InteractionStore() {
          @Override
          public void insert(RunInteraction interaction) {}

          @Override
          public Optional<RunInteraction> findById(String requestId) {
            return Optional.empty();
          }

          @Override
          public java.util.List<RunInteraction> findByRunIdOrderByCreatedAtAsc(String runId) {
            return java.util.List.of();
          }

          @Override
          public Optional<RunInteraction> findPendingByRunId(String runId) {
            return Optional.empty();
          }

          @Override
          public java.util.List<RunInteraction> findExpiredPending(Instant now, int limit) {
            return java.util.List.of();
          }

          @Override
          public java.util.List<RunInteraction> findDispatchingUnknown() {
            return java.util.List.of();
          }

          @Override
          public java.util.List<RunInteraction> findApprovedPreExecByRunId(String runId) {
            return java.util.List.of();
          }

          @Override
          public java.util.List<RunInteraction> findExpiredApprovedPreExec(
              java.time.Instant now, int limit) {
            return java.util.List.of();
          }

          @Override
          public boolean casTransitionFromPending(
              String requestId,
              long expectedVersion,
              InteractionStatus targetStatus,
              String decidedByPrincipalId,
              String decisionPayloadJson,
              String decisionNote,
              ExecutionPhase initialExecutionPhase,
              String invalidationReason,
              Instant now) {
            return false;
          }

          @Override
          public boolean casMarkDispatching(String requestId, long expectedVersion, Instant now) {
            return true;
          }

          @Override
          public boolean markExecutionConfirmed(
              String requestId, Long toolInvocationId, ExecutionPhase finalPhase, Instant now) {
            seen.set(toolInvocationId == null ? -1L : toolInvocationId);
            return true;
          }

          @Override
          public boolean markExecutionClosed(
              String requestId,
              ExecutionPhase finalPhase,
              ExecutionOutcome finalOutcome,
              String invalidationReason,
              Instant now) {
            return true;
          }
        };
    ToolExecutor executor =
        new ToolExecutor(
            catalog,
            auditor,
            null,
            null,
            InteractionPolicy.defaults(),
            resolving(target),
            null,
            store,
            CLOCK,
            (runId, toolCallId) -> 42L);
    RunInteraction interaction =
        new RunInteraction(
            "req-1",
            "run-1",
            "s-1",
            "trace",
            InteractionType.APPROVAL,
            InteractionStatus.APPROVED,
            "u",
            Set.of(),
            Set.of("ADMIN"),
            "call-1",
            "http_post",
            "hook",
            "https://hooks.example/a",
            "v1",
            "hash",
            "url",
            "{}",
            "approver",
            null,
            null,
            FIXED_NOW,
            ExecutionPhase.DISPATCHING,
            ExecutionOutcome.UNKNOWN,
            null,
            null,
            1L,
            FIXED_NOW.plusSeconds(900),
            FIXED_NOW,
            FIXED_NOW);
    AtomicReference<ToolResult> result = new AtomicReference<>();
    try (RunContext.Scope ignored = RunContext.open(context())) {
      result.set(
          executor.applyInteraction(
              "s-1", new ToolCallRequest("call-1", "http_post", "{}"), interaction));
    }

    assertThat(result.get().success()).isTrue();
    assertThat(seen.get()).isEqualTo(42L);
  }

  // ---------------------------------------------------------------- US1 挂起时目标完好可达

  @Test
  @DisplayName("挂起异常携带的目标五个字段与解析结果逐项相等，且调用标识与工具名正确")
  void suspendCarriesResolvedTargetSnapshot() {
    ResolvedTarget expected =
        new ResolvedTarget(
            TOOL,
            "hook:staging",
            "https://hooks.example/a?x=1",
            "v7",
            "sha256:abc",
            "url=https://hooks.example/a",
            true);
    ToolExecutor executor = executorResolving(expected);
    ToolCallRequest call =
        new ToolCallRequest("call-9", TOOL, "{\"url\":\"https://hooks.example/a?x=1\"}");

    RunSuspendException signal = suspend(executor, approvalPolicy(false), call);

    assertThat(signal.interactionType()).isEqualTo(InteractionType.APPROVAL);
    assertThat(signal.questionPayload()).isNull();
    assertThat(signal.toolCall()).isEqualTo(call);
    assertThat(signal.toolCall().id()).isEqualTo("call-9");
    assertThat(signal.toolCall().name()).isEqualTo(TOOL);
    ResolvedTarget actual = signal.resolvedTarget();
    assertThat(actual).isNotNull();
    // 逐项断言：任一字段丢失都能从失败名直接定位，不仅靠 record 整体相等。
    assertThat(actual.logicalTarget()).isEqualTo(expected.logicalTarget());
    assertThat(actual.resolvedTarget()).isEqualTo(expected.resolvedTarget());
    assertThat(actual.targetVersion()).isEqualTo(expected.targetVersion());
    assertThat(actual.paramsHash()).isEqualTo(expected.paramsHash());
    assertThat(actual.paramsSummary()).isEqualTo(expected.paramsSummary());
    assertThat(actual).isEqualTo(expected);
    verify(tool, never()).execute(ArgumentMatchers.any());
  }

  @Test
  @DisplayName("挂起载荷可反序列化回等价目标，供前端展示")
  void suspendPayloadRoundTripsResolvedTarget() throws Exception {
    ResolvedTarget expected =
        new ResolvedTarget(
            TOOL,
            "hook:staging",
            "https://hooks.example/a?x=1",
            "v7",
            "sha256:abc",
            "url=https://hooks.example/a",
            true);
    ToolExecutor executor = executorResolving(expected);

    RunSuspendException signal =
        suspend(
            executor,
            approvalPolicy(false),
            new ToolCallRequest("call-9", TOOL, "{\"url\":\"https://hooks.example/a?x=1\"}"));

    String payloadJson = signal.promptPayloadJson();
    assertThat(payloadJson).isNotBlank();
    assertThat(payloadJson).contains("\"logicalTarget\":\"hook:staging\"");
    assertThat(payloadJson).contains("\"targetVersion\":\"v7\"");
    assertThat(payloadJson).contains("\"paramsHash\":\"sha256:abc\"");
    assertThat(MAPPER.readValue(payloadJson, ResolvedTarget.class)).isEqualTo(expected);
  }

  // ---------------------------------------------------------------- US2 批准后的取消复检

  @Test
  @DisplayName("批准后、执行前被取消：抛运行取消信号，工具零调用且不进入派发")
  void approvedInteractionCancelledBeforeExecute() {
    RecordingStore store = new RecordingStore();
    ToolExecutor executor =
        executorRechecking(resolving(target()), null, store, approvalPolicy(false), null);
    RunContext context = context();
    context.cancellationToken().cancel(CancellationToken.Cause.USER_CANCELLED);

    try (RunContext.Scope ignored = RunContext.open(context)) {
      assertThatThrownBy(
              () ->
                  executor.applyInteraction(
                      SESSION,
                      call(),
                      approvedInteraction("v1", "hash", "https://hooks.example/a")))
          .isInstanceOf(RunCancelledException.class)
          .hasMessage("运行已取消");
    }

    verify(tool, never()).execute(ArgumentMatchers.any());
    assertThat(store.dispatchingCalls()).isZero();
    // 2026-12-10 修复后钉死：取消必须先收口交互行、落一条失败审计，再把运行信号抛出。
    // 修复前这里一行都不落，交互行永久停在 PRE_EXEC（与 022 FR-007 冲突）。
    assertThat(store.closes())
        .singleElement()
        .satisfies(
            close -> {
              assertThat(close.phase()).isEqualTo(ExecutionPhase.PRE_EXEC);
              assertThat(close.outcome()).isEqualTo(ExecutionOutcome.NONE);
              assertThat(close.reason()).isEqualTo("RUN_CANCELLED");
            });
    assertThat(audits())
        .singleElement()
        .satisfies(
            entry -> {
              assertThat(entry.success()).isFalse();
              assertThat(entry.executionMode()).isEqualTo(ToolExecutionMode.DENIED);
            });
  }

  @Test
  @DisplayName("批准后、执行前超时：抛运行超时信号，工具零调用且不进入派发")
  void approvedInteractionTimedOutBeforeExecute() {
    RecordingStore store = new RecordingStore();
    ToolExecutor executor =
        executorRechecking(resolving(target()), null, store, approvalPolicy(false), null);
    RunContext context = context();
    context.cancellationToken().cancel(CancellationToken.Cause.TIMED_OUT);

    try (RunContext.Scope ignored = RunContext.open(context)) {
      assertThatThrownBy(
              () ->
                  executor.applyInteraction(
                      SESSION,
                      call(),
                      approvedInteraction("v1", "hash", "https://hooks.example/a")))
          .isInstanceOf(RunTimedOutException.class)
          .hasMessage("运行超过受理时限");
    }

    verify(tool, never()).execute(ArgumentMatchers.any());
    assertThat(store.dispatchingCalls()).isZero();
    // 超时与取消走同一条收口路径，reason 也同为 RUN_CANCELLED（交互行的原因只区分「被取消」这一事实，
    // 取消还是超时由抛出的异常类型表达，两者不重复记录）。
    assertThat(store.closes())
        .singleElement()
        .satisfies(
            close -> {
              assertThat(close.phase()).isEqualTo(ExecutionPhase.PRE_EXEC);
              assertThat(close.outcome()).isEqualTo(ExecutionOutcome.NONE);
              assertThat(close.reason()).isEqualTo("RUN_CANCELLED");
            });
    assertThat(audits())
        .singleElement()
        .satisfies(entry -> assertThat(entry.executionMode()).isEqualTo(ToolExecutionMode.DENIED));
  }

  @Test
  @DisplayName("执行管道在取消态下按 [DENIED:CANCELLED] 拒绝，零调用并留失败审计")
  void cancelledExecutionDeniedWithCancelledPrefix() {
    when(catalog.find(TOOL)).thenReturn(tool);
    ToolExecutor executor =
        new ToolExecutor(
            catalog,
            auditor,
            null,
            null,
            approvalPolicy(false),
            resolving(target()),
            null,
            null,
            CLOCK,
            null,
            null,
            allowingHooks());
    RunContext context = context();
    context.cancellationToken().cancel(CancellationToken.Cause.USER_CANCELLED);

    ToolResult result;
    try (RunContext.Scope ignored = RunContext.open(context)) {
      result = executor.execute(SESSION, call());
    }

    assertFailureAudit(result, "[DENIED:CANCELLED] 运行已取消");
  }

  @Test
  @DisplayName("执行管道在超时态下按 [DENIED:TIMED_OUT] 拒绝，零调用并留失败审计")
  void timedOutExecutionDeniedWithTimedOutPrefix() {
    when(catalog.find(TOOL)).thenReturn(tool);
    ToolExecutor executor =
        new ToolExecutor(
            catalog,
            auditor,
            null,
            null,
            approvalPolicy(false),
            resolving(target()),
            null,
            null,
            CLOCK,
            null,
            null,
            allowingHooks());
    RunContext context = context();
    context.cancellationToken().cancel(CancellationToken.Cause.TIMED_OUT);

    ToolResult result;
    try (RunContext.Scope ignored = RunContext.open(context)) {
      result = executor.execute(SESSION, call());
    }

    assertFailureAudit(result, "[DENIED:TIMED_OUT] 运行超过受理时限");
  }

  // ---------------------------------------------------------------- US2 授权撤销

  @Test
  @DisplayName("批准后授权被撤销：拒绝执行，交互行收 AUTHORIZATION_REVOKED")
  void authorizationRevokedAfterApprovalIsDenied() {
    when(catalog.find(TOOL)).thenReturn(tool);
    RecordingStore store = new RecordingStore();
    ToolExecutor executor =
        new ToolExecutor(
            catalog,
            auditor,
            null,
            new ToolAuthorizationService.ToolAuthorizationServiceImpl(catalog),
            approvalPolicy(false),
            resolving(target()),
            null,
            store,
            CLOCK);
    Profile profile =
        new Profile(
            "tester",
            "测试 Agent",
            null,
            new Profile.ProviderRef("mock", "mock-model", null),
            List.of(TOOL),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            new Profile.Settings(null, null));
    RunContext context = context();
    // 运行期撤权优先于其余三项：即使 Profile 声明了该工具，也一律拒绝。
    context.toolGrant(new ToolGrant(Set.of(TOOL), Set.of(), Set.of(), Set.of(TOOL)));

    ToolResult result;
    ProfileContext.set(profile);
    try (RunContext.Scope ignored = RunContext.open(context)) {
      result =
          executor.applyInteraction(
              SESSION, call(), approvedInteraction("v1", "hash", "https://hooks.example/a"));
    } finally {
      ProfileContext.clear();
    }

    assertThat(result.success()).isFalse();
    assertThat(result.errorMessage()).startsWith("[DENIED:TOOL_REVOKED]");
    assertThat(store.closes())
        .singleElement()
        .satisfies(
            close -> {
              assertThat(close.phase()).isEqualTo(ExecutionPhase.PRE_EXEC);
              assertThat(close.outcome()).isEqualTo(ExecutionOutcome.NONE);
              assertThat(close.reason()).isEqualTo("AUTHORIZATION_REVOKED");
            });
    assertThat(store.dispatchingCalls()).isZero();
    verify(tool, never()).execute(ArgumentMatchers.any());
    assertThat(audits())
        .last()
        .satisfies(
            entry -> {
              assertThat(entry.success()).isFalse();
              assertThat(entry.executionMode()).isEqualTo(ToolExecutionMode.DENIED);
            });
  }

  // ---------------------------------------------------------------- US2 目标漂移三态

  @Test
  @DisplayName("批准后目标版本漂移：拒绝执行，交互行收 TARGET_DRIFT")
  void targetVersionDriftAfterApprovalIsDenied() {
    ResolvedTarget drifted =
        new ResolvedTarget(TOOL, "hook", "https://hooks.example/a", "v2", "hash", "url", false);
    assertDriftDenied(drifted);
  }

  @Test
  @DisplayName("批准后参数哈希漂移：拒绝执行，交互行收 TARGET_DRIFT")
  void paramsHashDriftAfterApprovalIsDenied() {
    ResolvedTarget drifted =
        new ResolvedTarget(TOOL, "hook", "https://hooks.example/a", "v1", "hash-2", "url", false);
    assertDriftDenied(drifted);
  }

  @Test
  @DisplayName("批准后解析目标漂移：拒绝执行，交互行收 TARGET_DRIFT")
  void resolvedTargetDriftAfterApprovalIsDenied() {
    ResolvedTarget drifted =
        new ResolvedTarget(TOOL, "hook", "https://hooks.example/b", "v1", "hash", "url", false);
    assertDriftDenied(drifted);
  }

  @Test
  @DisplayName("批准后目标已无法解析：按漂移拒绝，且重审开启也不重挂起")
  void unresolvableTargetAfterApprovalIsDeniedAsDrift() {
    // 重新解析为空与「三态漂移」同走 TARGET_DRIFT，但重审分支要求 current != null，故这里必须落到失败结果。
    assertDriftDenied(null, true);
  }

  @Test
  @DisplayName("漂移重审开启时重新挂起，携带最新目标而非失败结果")
  void targetDriftRepromptsWhenPolicyEnabled() {
    ResolvedTarget drifted =
        new ResolvedTarget(TOOL, "hook", "https://hooks.example/b", "v1", "hash", "url", false);
    RecordingStore store = new RecordingStore();
    InteractionPolicy reprompt = approvalPolicy(true);
    ToolExecutor executor = executorRechecking(resolving(drifted), null, store, reprompt, null);
    RunContext context = context();
    context.interactionPolicy(reprompt);

    RunSuspendException signal;
    try (RunContext.Scope ignored = RunContext.open(context)) {
      signal =
          expectSuspend(
              () ->
                  executor.applyInteraction(
                      SESSION,
                      call(),
                      approvedInteraction("v1", "hash", "https://hooks.example/a")));
    }

    assertThat(signal.interactionType()).isEqualTo(InteractionType.APPROVAL);
    assertThat(signal.resolvedTarget()).isEqualTo(drifted);
    assertThat(store.closes())
        .singleElement()
        .satisfies(
            close -> {
              assertThat(close.phase()).isEqualTo(ExecutionPhase.PRE_EXEC);
              assertThat(close.outcome()).isEqualTo(ExecutionOutcome.NONE);
              assertThat(close.reason()).isEqualTo("TARGET_DRIFT");
            });
    assertThat(store.dispatchingCalls()).isZero();
    verify(tool, never()).execute(ArgumentMatchers.any());
  }

  // ---------------------------------------------------------------- US2 沙箱预检

  @Test
  @DisplayName("批准后沙箱预检抛异常：拒绝执行，交互行收 SANDBOX_DENIED")
  void sandboxDenialAfterApprovalIsDenied() {
    RecordingStore store = new RecordingStore();
    InteractionSandboxChecker checker =
        (toolName, rawArgumentsJson, resolvedTarget) -> {
          throw new IllegalStateException("沙箱拒绝：目标不在白名单内");
        };
    ToolExecutor executor =
        executorRechecking(resolving(target()), checker, store, approvalPolicy(false), null);

    ToolResult result;
    try (RunContext.Scope ignored = RunContext.open(context())) {
      result =
          executor.applyInteraction(
              SESSION, call(), approvedInteraction("v1", "hash", "https://hooks.example/a"));
    }

    assertFailureAudit(result, "审批后沙箱校验未通过");
    assertThat(store.closes())
        .singleElement()
        .satisfies(
            close -> {
              assertThat(close.phase()).isEqualTo(ExecutionPhase.PRE_EXEC);
              assertThat(close.outcome()).isEqualTo(ExecutionOutcome.NONE);
              assertThat(close.reason()).isEqualTo("SANDBOX_DENIED");
            });
    assertThat(store.dispatchingCalls()).isZero();
  }

  // ---------------------------------------------------------------- 夹具

  private static RunContext context() {
    return new RunContext(
        "run-1",
        null,
        SESSION,
        "web_stream",
        RunMode.NORMAL,
        Instant.parse("2026-01-01T00:01:00Z"),
        new CancellationToken(),
        null);
  }

  private static ToolCallRequest call() {
    return new ToolCallRequest("call-1", TOOL, "{\"url\":\"https://hooks.example/a\"}");
  }

  private static ResolvedTarget target() {
    return new ResolvedTarget(TOOL, "hook", "https://hooks.example/a", "v1", "hash", "url", false);
  }

  private static InteractionPolicy approvalPolicy(boolean repromptOnTargetDrift) {
    return new InteractionPolicy(Set.of(TOOL), Set.of("ADMIN"), repromptOnTargetDrift);
  }

  private static TargetVersionResolver resolving(ResolvedTarget resolved) {
    return new TargetVersionResolver() {
      @Override
      public boolean supports(String toolName) {
        return true;
      }

      @Override
      public Optional<ResolvedTarget> resolve(String toolName, String rawArgumentsJson) {
        return Optional.of(resolved);
      }
    };
  }

  private static ToolExecutor executorResolving(ResolvedTarget resolved) {
    return new ToolExecutor(
        null, null, null, null, approvalPolicy(false), resolving(resolved), null, null, CLOCK);
  }

  private ToolExecutor executorRechecking(
      TargetVersionResolver resolver,
      InteractionSandboxChecker checker,
      InteractionStore store,
      InteractionPolicy policy,
      LifecycleHookEngine hookEngine) {
    return new ToolExecutor(
        catalog,
        auditor,
        null,
        null,
        policy,
        resolver,
        checker,
        store,
        CLOCK,
        null,
        null,
        hookEngine);
  }

  /** 让 PRE_TOOL 放行、其余 Hook 动作空转，以便执行管道走到取消判定。 */
  private static LifecycleHookEngine allowingHooks() {
    return new LifecycleHookEngine() {
      @Override
      public void reloadRules() {}

      @Override
      public PreToolHookOutcome evaluatePreTool(PreToolHookRequest request) {
        return PreToolHookOutcome.allow(List.of());
      }

      @Override
      public List<HookExecutionResult> dispatchPostTool(PostToolHookRequest request) {
        return List.of();
      }

      @Override
      public List<HookExecutionResult> dispatchRunEnd(RunEndHookRequest request) {
        return List.of();
      }
    };
  }

  private static RunSuspendException expectSuspend(Runnable action) {
    try {
      action.run();
    } catch (RunSuspendException signal) {
      return signal;
    }
    throw new AssertionError("预期抛 RunSuspendException，但调用正常返回");
  }

  private static RunSuspendException suspend(
      ToolExecutor executor, InteractionPolicy policy, ToolCallRequest call) {
    RunContext context = context();
    context.interactiveEnabled(true);
    context.interactionPolicy(policy);
    try (RunContext.Scope ignored = RunContext.open(context)) {
      return expectSuspend(() -> executor.executeInteractive(SESSION, call));
    }
  }

  private static RunInteraction approvedInteraction(
      String targetVersion, String paramsHash, String resolvedTarget) {
    return new RunInteraction(
        "req-1",
        "run-1",
        SESSION,
        "trace",
        InteractionType.APPROVAL,
        InteractionStatus.APPROVED,
        "initiator",
        Set.of(),
        Set.of("ADMIN"),
        "call-1",
        TOOL,
        "hook",
        resolvedTarget,
        targetVersion,
        paramsHash,
        "url",
        "{}",
        "approver",
        null,
        null,
        FIXED_NOW,
        ExecutionPhase.PRE_EXEC,
        ExecutionOutcome.NONE,
        null,
        null,
        1L,
        FIXED_NOW.plusSeconds(900),
        FIXED_NOW,
        FIXED_NOW);
  }

  /** 三种漂移共用的断言：拒绝原因、零执行、一条失败审计。 */
  private void assertDriftDenied(ResolvedTarget drifted) {
    assertDriftDenied(drifted, false);
  }

  /** {@code drifted == null} 表示批准后重新解析为空（同样按漂移收口）。 */
  private void assertDriftDenied(ResolvedTarget drifted, boolean repromptOnTargetDrift) {
    RecordingStore store = new RecordingStore();
    TargetVersionResolver resolver =
        drifted == null
            ? new TargetVersionResolver() {
              @Override
              public boolean supports(String toolName) {
                return true;
              }

              @Override
              public Optional<ResolvedTarget> resolve(String toolName, String rawArgumentsJson) {
                return Optional.empty();
              }
            }
            : resolving(drifted);
    InteractionPolicy policy = approvalPolicy(repromptOnTargetDrift);
    ToolExecutor executor = executorRechecking(resolver, null, store, policy, null);
    RunContext context = context();
    context.interactionPolicy(policy);

    ToolResult result;
    try (RunContext.Scope ignored = RunContext.open(context)) {
      result =
          executor.applyInteraction(
              SESSION, call(), approvedInteraction("v1", "hash", "https://hooks.example/a"));
    }

    assertFailureAudit(result, "审批目标已变化，拒绝执行");
    assertThat(store.closes())
        .singleElement()
        .satisfies(
            close -> {
              assertThat(close.phase()).isEqualTo(ExecutionPhase.PRE_EXEC);
              assertThat(close.outcome()).isEqualTo(ExecutionOutcome.NONE);
              assertThat(close.reason()).isEqualTo("TARGET_DRIFT");
            });
    assertThat(store.dispatchingCalls()).isZero();
  }

  private void assertFailureAudit(ToolResult result, String expectedMessage) {
    assertThat(result.success()).isFalse();
    assertThat(result.errorMessage()).contains(expectedMessage);
    assertThat(audits())
        .last()
        .satisfies(
            entry -> {
              assertThat(entry.success()).isFalse();
              assertThat(entry.executionMode()).isEqualTo(ToolExecutionMode.DENIED);
              assertThat(entry.errorMessage()).contains(expectedMessage);
            });
    verify(tool, never()).execute(ArgumentMatchers.any());
  }

  private List<ToolInvocationAuditEntry> audits() {
    ArgumentCaptor<ToolInvocationAuditEntry> captor =
        ArgumentCaptor.forClass(ToolInvocationAuditEntry.class);
    verify(auditor, atLeastOnce()).record(captor.capture());
    return captor.getAllValues();
  }

  /** 记录交互行收口与派发次数的内存桩。 */
  private static final class RecordingStore implements InteractionStore {

    private final List<Close> closes = new ArrayList<>();
    private int dispatchingCalls;

    record Close(String requestId, ExecutionPhase phase, ExecutionOutcome outcome, String reason) {}

    List<Close> closes() {
      return List.copyOf(closes);
    }

    int dispatchingCalls() {
      return dispatchingCalls;
    }

    @Override
    public void insert(RunInteraction interaction) {}

    @Override
    public Optional<RunInteraction> findById(String requestId) {
      return Optional.empty();
    }

    @Override
    public List<RunInteraction> findByRunIdOrderByCreatedAtAsc(String runId) {
      return List.of();
    }

    @Override
    public Optional<RunInteraction> findPendingByRunId(String runId) {
      return Optional.empty();
    }

    @Override
    public List<RunInteraction> findExpiredPending(Instant now, int limit) {
      return List.of();
    }

    @Override
    public List<RunInteraction> findDispatchingUnknown() {
      return List.of();
    }

    @Override
    public List<RunInteraction> findApprovedPreExecByRunId(String runId) {
      return List.of();
    }

    @Override
    public List<RunInteraction> findExpiredApprovedPreExec(Instant now, int limit) {
      return List.of();
    }

    @Override
    public boolean casTransitionFromPending(
        String requestId,
        long expectedVersion,
        InteractionStatus targetStatus,
        String decidedByPrincipalId,
        String decisionPayloadJson,
        String decisionNote,
        ExecutionPhase initialExecutionPhase,
        String invalidationReason,
        Instant now) {
      return false;
    }

    @Override
    public boolean casMarkDispatching(String requestId, long expectedVersion, Instant now) {
      dispatchingCalls++;
      return true;
    }

    @Override
    public boolean markExecutionConfirmed(
        String requestId, Long toolInvocationId, ExecutionPhase finalPhase, Instant now) {
      return true;
    }

    @Override
    public boolean markExecutionClosed(
        String requestId,
        ExecutionPhase finalPhase,
        ExecutionOutcome finalOutcome,
        String invalidationReason,
        Instant now) {
      closes.add(new Close(requestId, finalPhase, finalOutcome, invalidationReason));
      return true;
    }
  }
}
