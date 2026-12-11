package com.sableos.core.recovery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.sableos.core.profile.Profile;
import com.sableos.core.prompt.BudgetBreakdown;
import com.sableos.core.prompt.BudgetExceededException;
import com.sableos.core.prompt.PromptBuildResult;
import com.sableos.core.prompt.PromptBuilder;
import com.sableos.core.provider.FinishReason;
import com.sableos.core.provider.ProviderFailureException;
import com.sableos.core.provider.ProviderRequest;
import com.sableos.core.provider.ProviderResponse;
import com.sableos.core.provider.ProviderService;
import com.sableos.core.provider.StreamDeltaConsumer;
import com.sableos.core.provider.ToolCallRequest;
import com.sableos.core.recovery.ProviderRecoveryCoordinator.StepExecutionResult;
import com.sableos.core.run.CancellationToken;
import com.sableos.core.run.RunContext;
import com.sableos.core.run.RunEvent;
import com.sableos.core.run.RunEventSink;
import com.sableos.core.run.RunEventType;
import com.sableos.core.run.RunMode;
import com.sableos.core.security.SensitiveDataSanitizer;
import com.sableos.core.session.Session;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 032 / TC-032-01~04：步骤级恢复编排、计数共享、时限与取消边界。 */
class ProviderRecoveryCoordinatorTest {

  private static final String PROVIDER = "stub";
  private static final String MODEL = "stub-model";
  private static final String SESSION_ID = "s-032";
  private static final Instant T0 = Instant.parse("2026-12-06T00:00:00Z");

  private MutableClock clock;
  private RecordingSink sink;
  private PromptBuilder promptBuilder;
  private ProviderErrorClassifier classifier;
  private Session session;
  private Profile profile;
  private PromptBuildResult initialBuild;

  @BeforeEach
  void setUp() {
    clock = new MutableClock(T0);
    sink = new RecordingSink(clock);
    promptBuilder = mock(PromptBuilder.class);
    classifier = mock(ProviderErrorClassifier.class);
    session = new Session(SESSION_ID, "agent-032", "cli", "u-1");
    profile = profile();
    initialBuild = build("hello", 220, 220);
    when(promptBuilder.buildWithBudget(any(Session.class), any(Profile.class)))
        .thenReturn(initialBuild);
  }

  @Test
  @DisplayName("TC-032-01：429 带 Retry-After 等待后重试成功，事件为 WAITING→RECOVERED")
  void rateLimitRetryAfterBackoffRecovers() {
    ScriptedProvider provider =
        new ScriptedProvider(
            failure(rateLimit(Duration.ofSeconds(1), true)), response("恢复成功", FinishReason.STOP));
    AdvancingSleeper sleeper = new AdvancingSleeper(clock);
    try (RunContext.Scope ignored = runContext(Duration.ofSeconds(5), new CancellationToken())) {
      StepExecutionResult result =
          coordinator(provider, enabledPolicy(), sleeper)
              .executeModelStep(1, session, profile, null);

      assertThat(result.recovered()).isTrue();
      assertThat(result.attemptsUsed()).isEqualTo(2);
      assertThat(result.response().content()).isEqualTo("恢复成功");
      assertThat(sleeper.waits).containsExactly(Duration.ofSeconds(1));
      assertThat(provider.attempts).containsExactly("1:NONE", "2:RETRY_AFTER_BACKOFF");
      assertThat(stages()).containsExactly("WAITING", "RECOVERED");
      assertThat(reasonCodes()).containsExactly("RATE_LIMIT_RETRY_AFTER", "RECOVERED");
      assertThat(sink.events).allMatch(event -> event.type() == RunEventType.RECOVERY_STAGE);
    }
  }

  @Test
  @DisplayName("TC-032-02：Retry-After 超过剩余预算时 0 等待、0 追加调用")
  void rateLimitWaitExceedsBudgetAbortsWithoutWait() {
    ScriptedProvider provider =
        new ScriptedProvider(failure(rateLimit(Duration.ofSeconds(6), true)));
    AdvancingSleeper sleeper = new AdvancingSleeper(clock);
    try (RunContext.Scope ignored = runContext(Duration.ofSeconds(5), new CancellationToken())) {
      assertThatThrownBy(
              () ->
                  coordinator(provider, enabledPolicy(), sleeper)
                      .executeModelStep(1, session, profile, null))
          .isInstanceOfSatisfying(
              ProviderRecoveryAbortException.class,
              abort -> {
                assertThat(abort.failureCategory()).isEqualTo(FailureCategory.RATE_LIMIT);
                assertThat(abort.reasonCode()).isEqualTo(RecoveryReasonCode.WAIT_EXCEEDS_BUDGET);
              });

      assertThat(provider.calls).isEqualTo(1);
      assertThat(sleeper.waits).isEmpty();
      assertThat(stages()).containsExactly("ABORTED");
      assertThat(reasonCodes()).containsExactly("WAIT_EXCEEDS_BUDGET");
    }
  }

  @Test
  @DisplayName("TC-032-02：恢复默认关闭时仍分类审计但只调用一次上游")
  void disabledRecoveryAbortsAfterSingleAttempt() {
    ScriptedProvider provider =
        new ScriptedProvider(failure(rateLimit(Duration.ofSeconds(1), true)));
    AdvancingSleeper sleeper = new AdvancingSleeper(clock);
    try (RunContext.Scope ignored = runContext(Duration.ofSeconds(5), new CancellationToken())) {
      assertThatThrownBy(
              () ->
                  coordinator(provider, RecoveryPolicy.disabledDefaults(), sleeper)
                      .executeModelStep(1, session, profile, null))
          .isInstanceOfSatisfying(
              ProviderRecoveryAbortException.class,
              abort -> {
                assertThat(abort.failureCategory()).isEqualTo(FailureCategory.RATE_LIMIT);
                assertThat(abort.reasonCode()).isEqualTo(RecoveryReasonCode.RECOVERY_DISABLED);
              });

      assertThat(provider.calls).isEqualTo(1);
      assertThat(sleeper.waits).isEmpty();
      assertThat(provider.attempts).containsExactly("1:NONE");
    }
  }

  @Test
  @DisplayName("TC-032-02：第 2 次仍限流时立即耗尽，绝不发起第 3 次调用")
  void secondRateLimitExhaustsRecovery() {
    ScriptedProvider provider =
        new ScriptedProvider(
            failure(rateLimit(Duration.ofSeconds(1), true)),
            failure(rateLimit(Duration.ofSeconds(1), true)));
    AdvancingSleeper sleeper = new AdvancingSleeper(clock);
    try (RunContext.Scope ignored = runContext(Duration.ofSeconds(5), new CancellationToken())) {
      assertThatThrownBy(
              () ->
                  coordinator(provider, enabledPolicy(), sleeper)
                      .executeModelStep(1, session, profile, null))
          .isInstanceOfSatisfying(
              ProviderRecoveryAbortException.class,
              abort ->
                  assertThat(abort.reasonCode()).isEqualTo(RecoveryReasonCode.RECOVERY_EXHAUSTED));

      assertThat(provider.calls).isEqualTo(2);
      assertThat(provider.attempts).containsExactly("1:NONE", "2:RETRY_AFTER_BACKOFF");
      assertThat(stages()).containsExactly("WAITING", "ABORTED");
      assertThat(reasonCodes()).containsExactly("RATE_LIMIT_RETRY_AFTER", "RECOVERY_EXHAUSTED");
    }
  }

  @Test
  @DisplayName("TC-032-02：max=2 时限流恢复后可再续写截断响应")
  void secondRecoveryCanContinueTruncatedAfterRateLimit() {
    ProviderResponse truncated = new ProviderResponse("abcd", List.of(), null, FinishReason.LENGTH);
    ProviderResponse success = new ProviderResponse("efgh", List.of(), null, FinishReason.STOP);
    when(classifier.classifyResponse(
            any(),
            any(),
            org.mockito.ArgumentMatchers.same(truncated),
            org.mockito.ArgumentMatchers.eq(false)))
        .thenReturn(pureTextTruncated());
    ScriptedProvider provider =
        new ScriptedProvider(failure(rateLimit(Duration.ofSeconds(1), true)), truncated, success);
    AdvancingSleeper sleeper = new AdvancingSleeper(clock);
    try (RunContext.Scope ignored = runContext(Duration.ofSeconds(5), new CancellationToken())) {
      StepExecutionResult result =
          coordinator(provider, policy(true, 2, MissingHintStrategy.BOUNDED_WAIT), sleeper)
              .executeModelStep(1, session, profile, null);

      assertThat(result.recovered()).isTrue();
      assertThat(result.attemptsUsed()).isEqualTo(3);
      assertThat(result.response().content()).isEqualTo("abcdefgh");
      assertThat(sleeper.waits).containsExactly(Duration.ofSeconds(1));
      assertThat(provider.calls).isEqualTo(3);
      assertThat(provider.attempts)
          .containsExactly("1:NONE", "2:RETRY_AFTER_BACKOFF", "3:CONTINUE_TRUNCATED");
      assertThat(stages()).containsExactly("WAITING", "CONTINUING", "RECOVERED");
    }
  }

  @Test
  @DisplayName("TC-032-02：鉴权错误归 UNRECOVERABLE，直接终止且不等待")
  void authFailureAbortsImmediately() {
    ScriptedProvider provider = new ScriptedProvider(failure(authFailure()));
    AdvancingSleeper sleeper = new AdvancingSleeper(clock);
    try (RunContext.Scope ignored = runContext(Duration.ofSeconds(5), new CancellationToken())) {
      assertThatThrownBy(
              () ->
                  coordinator(provider, enabledPolicy(), sleeper)
                      .executeModelStep(1, session, profile, null))
          .isInstanceOfSatisfying(
              ProviderRecoveryAbortException.class,
              abort -> {
                assertThat(abort.failureCategory()).isEqualTo(FailureCategory.UNRECOVERABLE);
                assertThat(abort.reasonCode())
                    .isEqualTo(RecoveryReasonCode.AUTH_OR_PERMISSION_ERROR);
              });

      assertThat(provider.calls).isEqualTo(1);
      assertThat(sleeper.waits).isEmpty();
      assertThat(stages()).containsExactly("ABORTED");
    }
  }

  @Test
  @DisplayName("TC-032-02：等待中取消立即唤醒并以 CANCELLED_DURING_WAIT 终止")
  void cancelDuringWaitAborts() {
    ScriptedProvider provider =
        new ScriptedProvider(failure(rateLimit(Duration.ofSeconds(2), true)));
    CancellationToken token = new CancellationToken();
    AdvancingSleeper sleeper = new AdvancingSleeper(clock);
    sleeper.duringWait = () -> token.cancel(CancellationToken.Cause.USER_CANCELLED);
    try (RunContext.Scope ignored = runContext(Duration.ofSeconds(5), token)) {
      assertThatThrownBy(
              () ->
                  coordinator(provider, enabledPolicy(), sleeper)
                      .executeModelStep(1, session, profile, null))
          .isInstanceOf(com.sableos.core.run.RunCancelledException.class);

      assertThat(provider.calls).isEqualTo(1);
      assertThat(stages()).containsExactly("WAITING", "ABORTED");
      assertThat(reasonCodes()).contains("CANCELLED_DURING_WAIT");
    }
  }

  @Test
  @DisplayName("TC-032-02：缺失提示且策略 FAIL_FAST 时不等待")
  void missingHintFailFast() {
    ScriptedProvider provider = new ScriptedProvider(failure(rateLimit(null, false)));
    AdvancingSleeper sleeper = new AdvancingSleeper(clock);
    RecoveryPolicy policy = policy(true, 1, MissingHintStrategy.FAIL_FAST);
    try (RunContext.Scope ignored = runContext(Duration.ofSeconds(5), new CancellationToken())) {
      assertThatThrownBy(
              () ->
                  coordinator(provider, policy, sleeper)
                      .executeModelStep(1, session, profile, null))
          .isInstanceOfSatisfying(
              ProviderRecoveryAbortException.class,
              abort ->
                  assertThat(abort.reasonCode())
                      .isEqualTo(RecoveryReasonCode.RATE_LIMIT_MISSING_HINT_FAIL_FAST));

      assertThat(provider.calls).isEqualTo(1);
      assertThat(sleeper.waits).isEmpty();
    }
  }

  @Test
  @DisplayName("TC-032-03：上下文超长按激进策略压缩后重试成功")
  void contextTooLongCompressesAndRetries() {
    PromptBuildResult compressed = build("compressed", 110, 110);
    when(promptBuilder.buildWithBudget(
            any(Session.class),
            any(Profile.class),
            any(com.sableos.core.prompt.ContextBudgetPolicy.class)))
        .thenReturn(compressed);
    ScriptedProvider provider =
        new ScriptedProvider(
            failure(contextTooLong(128_000)), response("压缩后成功", FinishReason.STOP));
    AdvancingSleeper sleeper = new AdvancingSleeper(clock);
    try (RunContext.Scope ignored = runContext(Duration.ofSeconds(5), new CancellationToken())) {
      StepExecutionResult result =
          coordinator(provider, enabledPolicy(), sleeper)
              .executeModelStep(1, session, profile, null);

      assertThat(result.recovered()).isTrue();
      assertThat(result.attemptsUsed()).isEqualTo(2);
      assertThat(result.finalPromptBuild()).isSameAs(compressed);
      assertThat(provider.attempts).containsExactly("1:NONE", "2:COMPRESS_AND_RETRY");
      assertThat(stages()).containsExactly("COMPRESSING", "RECOVERED");
      assertThat(reasonCodes()).contains("CONTEXT_TOO_LONG_COMPRESSING");
    }
  }

  @Test
  @DisplayName("TC-032-03：压缩后没有严格变小时拒绝重发")
  void compressionWithoutProgressAborts() {
    PromptBuildResult unchanged = build("hello", 220, 220);
    when(promptBuilder.buildWithBudget(
            any(Session.class),
            any(Profile.class),
            any(com.sableos.core.prompt.ContextBudgetPolicy.class)))
        .thenReturn(unchanged);
    ScriptedProvider provider = new ScriptedProvider(failure(contextTooLong(null)));
    AdvancingSleeper sleeper = new AdvancingSleeper(clock);
    try (RunContext.Scope ignored = runContext(Duration.ofSeconds(5), new CancellationToken())) {
      assertThatThrownBy(
              () ->
                  coordinator(provider, enabledPolicy(), sleeper)
                      .executeModelStep(1, session, profile, null))
          .isInstanceOfSatisfying(
              ProviderRecoveryAbortException.class,
              abort ->
                  assertThat(abort.reasonCode())
                      .isEqualTo(RecoveryReasonCode.COMPRESSION_NO_PROGRESS));

      assertThat(provider.calls).isEqualTo(1);
      assertThat(stages()).containsExactly("COMPRESSING", "ABORTED");
    }
  }

  @Test
  @DisplayName("TC-032-03：必需内容超窗时压缩失败且不重发超限输入")
  void mandatoryContentExceedsBudget() {
    BudgetExceededException budget =
        new BudgetExceededException(initialBuild.breakdown(), List.of("systemPrompt"), "预算不足");
    when(promptBuilder.buildWithBudget(
            any(Session.class),
            any(Profile.class),
            any(com.sableos.core.prompt.ContextBudgetPolicy.class)))
        .thenThrow(budget);
    ScriptedProvider provider = new ScriptedProvider(failure(contextTooLong(null)));
    AdvancingSleeper sleeper = new AdvancingSleeper(clock);
    try (RunContext.Scope ignored = runContext(Duration.ofSeconds(5), new CancellationToken())) {
      assertThatThrownBy(
              () ->
                  coordinator(provider, enabledPolicy(), sleeper)
                      .executeModelStep(1, session, profile, null))
          .isInstanceOfSatisfying(
              ProviderRecoveryAbortException.class,
              abort ->
                  assertThat(abort.reasonCode())
                      .isEqualTo(RecoveryReasonCode.MANDATORY_CONTENT_EXCEEDS_BUDGET));

      assertThat(provider.calls).isEqualTo(1);
      assertThat(stages()).containsExactly("COMPRESSING", "ABORTED");
    }
  }

  @Test
  @DisplayName("TC-032-04：纯文本截断续写只交付净新增文本并合并完整正文")
  void outputTruncatedContinuationMergesWithoutDuplicates() {
    ProviderResponse truncated = new ProviderResponse("abcd", List.of(), null, FinishReason.LENGTH);
    ProviderResponse continuation =
        new ProviderResponse("abcdef", List.of(), null, FinishReason.STOP);
    when(classifier.classifyResponse(
            any(), any(), any(), org.mockito.ArgumentMatchers.anyBoolean()))
        .thenReturn(null);
    when(classifier.classifyResponse(
            any(),
            any(),
            org.mockito.ArgumentMatchers.same(truncated),
            org.mockito.ArgumentMatchers.eq(false)))
        .thenReturn(pureTextTruncated());
    ScriptedProvider provider = new ScriptedProvider(truncated, continuation);
    AdvancingSleeper sleeper = new AdvancingSleeper(clock);
    List<String> delivered = new ArrayList<>();
    StreamDeltaConsumer consumer =
        (text, streaming) -> {
          if (streaming) {
            delivered.add(text);
          }
        };
    try (RunContext.Scope ignored = runContext(Duration.ofSeconds(5), new CancellationToken())) {
      StepExecutionResult result =
          coordinator(provider, enabledPolicy(), sleeper)
              .executeModelStep(1, session, profile, consumer);

      assertThat(result.recovered()).isTrue();
      assertThat(result.attemptsUsed()).isEqualTo(2);
      assertThat(result.response().content()).isEqualTo("abcdef");
      assertThat(result.response().toolCalls()).isEmpty();
      assertThat(delivered).containsExactly("abcd", "ef");
      assertThat(provider.attempts).containsExactly("1:NONE", "2:CONTINUE_TRUNCATED");
      assertThat(stages()).containsExactly("CONTINUING", "RECOVERED");
    }
  }

  @Test
  @DisplayName("041：恢复路径的每次物理尝试前都回调一次，次数与尝试次数一致")
  void beforeAttemptRunsOncePerPhysicalAttempt() {
    ScriptedProvider provider =
        new ScriptedProvider(
            failure(rateLimit(Duration.ofSeconds(1), true)), response("恢复成功", FinishReason.STOP));
    AdvancingSleeper sleeper = new AdvancingSleeper(clock);
    List<String> callbacks = new ArrayList<>();
    try (RunContext.Scope ignored = runContext(Duration.ofSeconds(5), new CancellationToken())) {
      StepExecutionResult result =
          coordinator(provider, enabledPolicy(), sleeper)
              .executeModelStep(1, session, profile, null, () -> callbacks.add("attempt"));

      assertThat(result.attemptsUsed()).isEqualTo(2);
      // 重试期间「正在请求模型」不能消失：每次真实请求前都要回调。
      assertThat(callbacks).hasSize(2);
      assertThat(provider.calls).isEqualTo(2);
    }
  }

  @Test
  @DisplayName("041：四参入口不传回调时行为不变（零回调、零异常）")
  void legacyFourArgEntryKeepsBehaviour() {
    ScriptedProvider provider = new ScriptedProvider(response("直接成功", FinishReason.STOP));
    AdvancingSleeper sleeper = new AdvancingSleeper(clock);
    try (RunContext.Scope ignored = runContext(Duration.ofSeconds(5), new CancellationToken())) {
      StepExecutionResult result =
          coordinator(provider, enabledPolicy(), sleeper)
              .executeModelStep(1, session, profile, null);

      assertThat(result.attemptsUsed()).isEqualTo(1);
      assertThat(result.response().content()).isEqualTo("直接成功");
    }
  }

  @Test
  @DisplayName("TC-032-04：截断且含残缺工具调用时拒绝恢复、零续写调用")
  void incompleteToolCallAbortsWithoutContinuation() {
    ProviderResponse truncated =
        new ProviderResponse(
            "{", List.of(new ToolCallRequest("c-1", "write_file", "{")), null, FinishReason.LENGTH);
    when(classifier.classifyResponse(
            any(), any(), any(), org.mockito.ArgumentMatchers.anyBoolean()))
        .thenReturn(incompleteToolCall());
    ScriptedProvider provider = new ScriptedProvider(truncated);
    AdvancingSleeper sleeper = new AdvancingSleeper(clock);
    try (RunContext.Scope ignored = runContext(Duration.ofSeconds(5), new CancellationToken())) {
      assertThatThrownBy(
              () ->
                  coordinator(provider, enabledPolicy(), sleeper)
                      .executeModelStep(1, session, profile, null))
          .isInstanceOfSatisfying(
              ProviderRecoveryAbortException.class,
              abort -> {
                assertThat(abort.failureCategory()).isEqualTo(FailureCategory.OUTPUT_TRUNCATED);
                assertThat(abort.reasonCode()).isEqualTo(RecoveryReasonCode.INCOMPLETE_TOOL_CALL);
              });

      assertThat(provider.calls).isEqualTo(1);
      assertThat(stages()).containsExactly("ABORTED");
    }
  }

  @Test
  @DisplayName("TC-032-04：续写仍被截断时以 RECOVERY_EXHAUSTED 终止")
  void continuationStillTruncatedAborts() {
    ProviderResponse truncated = new ProviderResponse("abc", List.of(), null, FinishReason.LENGTH);
    ProviderResponse stillTruncated =
        new ProviderResponse("abcdef", List.of(), null, FinishReason.LENGTH);
    when(classifier.classifyResponse(
            any(),
            any(),
            org.mockito.ArgumentMatchers.same(truncated),
            org.mockito.ArgumentMatchers.eq(false)))
        .thenReturn(pureTextTruncated());
    when(classifier.classifyResponse(
            any(),
            any(),
            org.mockito.ArgumentMatchers.same(stillTruncated),
            org.mockito.ArgumentMatchers.eq(false)))
        .thenReturn(pureTextTruncated());
    ScriptedProvider provider = new ScriptedProvider(truncated, stillTruncated);
    AdvancingSleeper sleeper = new AdvancingSleeper(clock);
    try (RunContext.Scope ignored = runContext(Duration.ofSeconds(5), new CancellationToken())) {
      assertThatThrownBy(
              () ->
                  coordinator(provider, enabledPolicy(), sleeper)
                      .executeModelStep(1, session, profile, null))
          .isInstanceOfSatisfying(
              ProviderRecoveryAbortException.class,
              abort ->
                  assertThat(abort.reasonCode()).isEqualTo(RecoveryReasonCode.RECOVERY_EXHAUSTED));

      assertThat(provider.calls).isEqualTo(2);
      assertThat(stages()).containsExactly("CONTINUING", "ABORTED");
    }
  }

  @Test
  @DisplayName("TC-032-04：续写返回工具调用时拒绝执行并终止")
  void continuationWithToolCallsAborts() {
    ProviderResponse truncated = new ProviderResponse("abc", List.of(), null, FinishReason.LENGTH);
    ProviderResponse withTools =
        new ProviderResponse(
            "abcdef",
            List.of(new ToolCallRequest("c-1", "write_file", "{\"path\":\"x\"}")),
            null,
            FinishReason.TOOL_CALLS);
    when(classifier.classifyResponse(
            any(),
            any(),
            org.mockito.ArgumentMatchers.same(truncated),
            org.mockito.ArgumentMatchers.eq(false)))
        .thenReturn(pureTextTruncated());
    ScriptedProvider provider = new ScriptedProvider(truncated, withTools);
    AdvancingSleeper sleeper = new AdvancingSleeper(clock);
    try (RunContext.Scope ignored = runContext(Duration.ofSeconds(5), new CancellationToken())) {
      assertThatThrownBy(
              () ->
                  coordinator(provider, enabledPolicy(), sleeper)
                      .executeModelStep(1, session, profile, null))
          .isInstanceOfSatisfying(
              ProviderRecoveryAbortException.class,
              abort -> {
                assertThat(abort.failureCategory()).isEqualTo(FailureCategory.OUTPUT_TRUNCATED);
                assertThat(abort.reasonCode()).isEqualTo(RecoveryReasonCode.INCOMPLETE_TOOL_CALL);
              });

      assertThat(provider.calls).isEqualTo(2);
    }
  }

  @Test
  @DisplayName("恢复关闭时纯文本截断原样返回，保持 001–031 行为")
  void disabledRecoveryReturnsSafeTruncatedResponseUnchanged() {
    ProviderResponse truncated = new ProviderResponse("abc", List.of(), null, FinishReason.LENGTH);
    when(classifier.classifyResponse(
            any(), any(), any(), org.mockito.ArgumentMatchers.anyBoolean()))
        .thenReturn(pureTextTruncated());
    ScriptedProvider provider = new ScriptedProvider(truncated);
    AdvancingSleeper sleeper = new AdvancingSleeper(clock);
    try (RunContext.Scope ignored = runContext(Duration.ofSeconds(5), new CancellationToken())) {
      StepExecutionResult result =
          coordinator(provider, RecoveryPolicy.disabledDefaults(), sleeper)
              .executeModelStep(1, session, profile, null);

      assertThat(result.recovered()).isFalse();
      assertThat(result.attemptsUsed()).isEqualTo(1);
      assertThat(result.response()).isSameAs(truncated);
      assertThat(provider.calls).isEqualTo(1);
      assertThat(sink.events).isEmpty();
    }
  }

  private ProviderRecoveryCoordinator coordinator(
      ProviderService provider, RecoveryPolicy policy, RecoverySleeper sleeper) {
    return new ProviderRecoveryCoordinator(
        provider,
        promptBuilder,
        classifier,
        policy,
        null,
        sleeper,
        clock,
        new SensitiveDataSanitizer(List.of()));
  }

  private RunContext.Scope runContext(Duration budget, CancellationToken token) {
    return RunContext.open(
        new RunContext(
            "run-032",
            null,
            SESSION_ID,
            "cli",
            RunMode.NORMAL,
            clock.instant().plus(budget),
            token,
            sink));
  }

  private List<String> stages() {
    return sink.events.stream()
        .map(RunEvent::payload)
        .map(payload -> String.valueOf(payload.get("stage")))
        .toList();
  }

  private List<String> reasonCodes() {
    return sink.events.stream()
        .map(RunEvent::payload)
        .map(payload -> String.valueOf(payload.get("reasonCode")))
        .toList();
  }

  private static Profile profile() {
    return new Profile(
        "agent-032",
        "032 测试",
        new Profile.Identity("agent-032", "你是测试助手。"),
        new Profile.ProviderRef(PROVIDER, MODEL, null),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        new Profile.Settings(3, null));
  }

  private static PromptBuildResult build(String text, int totalInput, int available) {
    BudgetBreakdown breakdown =
        new BudgetBreakdown(
            PROVIDER,
            MODEL,
            true,
            false,
            8192,
            1024,
            available,
            100,
            0,
            0,
            10,
            10,
            0,
            100,
            totalInput,
            0,
            0,
            false,
            0,
            List.of());
    return new PromptBuildResult(
        new ProviderRequest(text, List.of()), breakdown, totalInput, List.of(), null);
  }

  private static RecoveryPolicy enabledPolicy() {
    return policy(true, 1, MissingHintStrategy.BOUNDED_WAIT);
  }

  private static RecoveryPolicy policy(
      boolean enabled, int maxRecoveries, MissingHintStrategy missingHint) {
    return new RecoveryPolicy(
        enabled,
        maxRecoveries,
        Duration.ofMillis(500),
        Duration.ofSeconds(60),
        new RecoveryPolicy.RateLimitPolicy(
            true, missingHint, Duration.ofSeconds(1), Duration.ofSeconds(10)),
        new RecoveryPolicy.ContextTooLongPolicy(true, 0.75, true),
        new RecoveryPolicy.OutputTruncatedPolicy(true, 128, 4));
  }

  private static ProviderResponse response(String content, FinishReason reason) {
    return new ProviderResponse(content, List.of(), null, reason);
  }

  private static ProviderFailureException failure(ClassifiedProviderFailure classified) {
    return new ProviderFailureException("模型提供方调用失败", null, classified);
  }

  private static ClassifiedProviderFailure rateLimit(Duration wait, boolean present) {
    return new ClassifiedProviderFailure(
        FailureCategory.RATE_LIMIT,
        429,
        "rate_limit_exceeded",
        wait,
        present,
        null,
        false,
        present
            ? RecoveryReasonCode.RATE_LIMIT_RETRY_AFTER
            : RecoveryReasonCode.RATE_LIMIT_MISSING_HINT_BOUNDED_WAIT,
        "上游限流");
  }

  private static ClassifiedProviderFailure authFailure() {
    return new ClassifiedProviderFailure(
        FailureCategory.UNRECOVERABLE,
        401,
        "invalid_api_key",
        null,
        false,
        null,
        false,
        RecoveryReasonCode.AUTH_OR_PERMISSION_ERROR,
        "鉴权失败");
  }

  private static ClassifiedProviderFailure contextTooLong(Integer reportedWindow) {
    return new ClassifiedProviderFailure(
        FailureCategory.CONTEXT_TOO_LONG,
        400,
        "context_length_exceeded",
        null,
        false,
        reportedWindow,
        false,
        RecoveryReasonCode.CONTEXT_TOO_LONG_COMPRESSING,
        "输入超长");
  }

  private static ClassifiedProviderFailure pureTextTruncated() {
    return new ClassifiedProviderFailure(
        FailureCategory.OUTPUT_TRUNCATED,
        null,
        null,
        null,
        false,
        null,
        true,
        RecoveryReasonCode.PURE_TEXT_TRUNCATED,
        "输出截断");
  }

  private static ClassifiedProviderFailure incompleteToolCall() {
    return new ClassifiedProviderFailure(
        FailureCategory.OUTPUT_TRUNCATED,
        null,
        null,
        null,
        false,
        null,
        false,
        RecoveryReasonCode.INCOMPLETE_TOOL_CALL,
        "残缺工具调用");
  }

  private static final class ScriptedProvider implements ProviderService {

    private final List<Object> steps;
    private final List<String> attempts = new ArrayList<>();
    private int calls;

    private ScriptedProvider(Object... steps) {
      this.steps = List.of(steps);
    }

    @Override
    public ProviderResponse chat(String sessionId, Profile profile, ProviderRequest request) {
      throw new UnsupportedOperationException("测试仅使用 chatStream");
    }

    @Override
    public ProviderResponse chatStream(
        String sessionId,
        Profile profile,
        ProviderRequest request,
        StreamDeltaConsumer deltaConsumer,
        CancellationToken cancellationToken) {
      ProviderAttemptContext.AttemptMeta attempt = ProviderAttemptContext.currentOrDefault();
      attempts.add(attempt.attemptIndex() + ":" + attempt.recoveryAction());
      Object step = steps.get(Math.min(calls, steps.size() - 1));
      calls++;
      if (step instanceof RuntimeException error) {
        throw error;
      }
      ProviderResponse response = (ProviderResponse) step;
      if (deltaConsumer != null && response.content() != null) {
        deltaConsumer.onTextDelta(response.content(), true);
      }
      return response;
    }
  }

  private static final class AdvancingSleeper implements RecoverySleeper {

    private final MutableClock clock;
    private final List<Duration> waits = new ArrayList<>();
    private volatile Runnable duringWait;

    private AdvancingSleeper(MutableClock clock) {
      this.clock = clock;
    }

    @Override
    public boolean await(
        Duration duration, Instant deadlineAt, CancellationToken cancellationToken) {
      waits.add(duration);
      if (duringWait != null) {
        duringWait.run();
      }
      clock.advance(duration);
      return true;
    }
  }

  private static final class RecordingSink implements RunEventSink {

    private final Clock clock;
    private final List<RunEvent> events = new ArrayList<>();
    private long seq;

    private RecordingSink(Clock clock) {
      this.clock = clock;
    }

    @Override
    public RunEvent emit(RunEventType type, Map<String, Object> payload) {
      RunEvent event =
          new RunEvent(
              "e-" + (++seq), "run-032", SESSION_ID, null, seq, type, clock.instant(), payload);
      events.add(event);
      return event;
    }
  }

  private static final class MutableClock extends Clock {

    private Instant instant;

    private MutableClock(Instant instant) {
      this.instant = instant;
    }

    private void advance(Duration duration) {
      instant = instant.plus(duration);
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return instant;
    }
  }
}
