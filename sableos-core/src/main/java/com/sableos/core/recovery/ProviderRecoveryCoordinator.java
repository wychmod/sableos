package com.sableos.core.recovery;

import com.sableos.core.profile.Profile;
import com.sableos.core.prompt.BudgetExceededException;
import com.sableos.core.prompt.ContextBudgetPolicy;
import com.sableos.core.prompt.PromptBuildResult;
import com.sableos.core.prompt.PromptBuilder;
import com.sableos.core.prompt.TokenEstimator;
import com.sableos.core.provider.ChatMessage;
import com.sableos.core.provider.ProviderFailureException;
import com.sableos.core.provider.ProviderRequest;
import com.sableos.core.provider.ProviderResponse;
import com.sableos.core.provider.ProviderService;
import com.sableos.core.provider.StreamDeltaConsumer;
import com.sableos.core.run.CancellationToken;
import com.sableos.core.run.RunContext;
import com.sableos.core.run.RunEventType;
import com.sableos.core.security.SensitiveDataSanitizer;
import com.sableos.core.session.Session;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 步骤级模型故障恢复编排器（由 ReActLoop 在每轮模型步骤调用）。
 *
 * <p>不变量：每模型步骤跨所有故障原因合计最多发起 {@code policy.maxRecoveriesPerStep()} 次自动恢复；绝不跨 Provider 切换、绝不执行工具、绝不修改
 * Session 既有前序轮次；只发布非终态 {@code RECOVERY_STAGE}，唯一终态由 018 RunCoordinator 收敛。
 */
public final class ProviderRecoveryCoordinator {

  private static final Logger LOG = LoggerFactory.getLogger(ProviderRecoveryCoordinator.class);
  private static final int EVENT_MESSAGE_LIMIT = 240;
  private static final int MIN_WINDOW_TOKENS = 256;
  private static final String CONTINUATION_INSTRUCTION =
      "上一条回复因达到最大长度被截断。请仅从被截断处继续输出剩余正文，不要重复任何已输出内容，不要添加解释。";

  /** 一次模型步骤的执行结果。 */
  public record StepExecutionResult(
      ProviderResponse response,
      PromptBuildResult finalPromptBuild,
      int attemptsUsed,
      boolean recovered) {}

  private final ProviderService providerService;
  private final PromptBuilder promptBuilder;
  private final ProviderErrorClassifier classifier;
  private final RecoveryPolicy policy;
  private final ContextBudgetPolicy contextBudgetPolicy;
  private final RecoverySleeper sleeper;
  private final Clock clock;
  private final SensitiveDataSanitizer sanitizer;

  public ProviderRecoveryCoordinator(
      ProviderService providerService,
      PromptBuilder promptBuilder,
      ProviderErrorClassifier classifier,
      RecoveryPolicy policy,
      ContextBudgetPolicy contextBudgetPolicy,
      RecoverySleeper sleeper,
      Clock clock,
      SensitiveDataSanitizer sanitizer) {
    this.providerService = Objects.requireNonNull(providerService, "providerService 不能为空");
    this.promptBuilder = Objects.requireNonNull(promptBuilder, "promptBuilder 不能为空");
    this.classifier = Objects.requireNonNull(classifier, "classifier 不能为空");
    this.policy = Objects.requireNonNull(policy, "policy 不能为空");
    this.contextBudgetPolicy =
        contextBudgetPolicy == null ? ContextBudgetPolicy.defaults() : contextBudgetPolicy;
    this.sleeper = Objects.requireNonNull(sleeper, "sleeper 不能为空");
    this.clock = clock == null ? Clock.systemUTC() : clock;
    this.sanitizer = sanitizer == null ? new SensitiveDataSanitizer(List.of()) : sanitizer;
  }

  public StepExecutionResult executeModelStep(
      int turn, Session session, Profile profile, StreamDeltaConsumer deltaConsumer) {
    return executeModelStep(turn, session, profile, deltaConsumer, null);
  }

  /**
   * 041：与 {@link #executeModelStep(int, Session, Profile, StreamDeltaConsumer)}
   * 相同，但在**每次物理尝试**发起之前回调一次。
   *
   * <p>恢复路径会因限流等待、上下文压缩、输出续写而多次尝试，每次都是真实的模型请求；只在第一次回调会让「正在请求模型」在重试期间消失。 回调在 `checkpoint()`
   * 与预算已经确定之后、`providerService.chatStream` 之前调用，因此取消 / 超时与能力门禁都不会被提前宣告成一次请求。
   *
   * @param beforeAttempt 每次物理尝试前的回调（可空）；不允许抛异常，异常按运行失败处理
   */
  public StepExecutionResult executeModelStep(
      int turn,
      Session session,
      Profile profile,
      StreamDeltaConsumer deltaConsumer,
      Runnable beforeAttempt) {
    checkpoint();
    Instant deadlineAt = stepDeadline();
    StepState state = new StepState(promptBuilder.buildWithBudget(session, profile));

    while (true) {
      checkpoint();
      state.attempts++;
      if (beforeAttempt != null) {
        beforeAttempt.run();
      }
      ProviderResponse response;
      try {
        response =
            call(
                session,
                profile,
                state.build.request(),
                deltaConsumer,
                state.attempts,
                state.action);
      } catch (ProviderFailureException failure) {
        applyFailurePlan(turn, session, profile, failure, deadlineAt, state);
        continue;
      }
      return completeOrRecover(turn, session, profile, deltaConsumer, deadlineAt, state, response);
    }
  }

  private void applyFailurePlan(
      int turn,
      Session session,
      Profile profile,
      ProviderFailureException failure,
      Instant deadlineAt,
      StepState state) {
    ClassifiedProviderFailure classified = resolve(failure, profile);
    RecoveryPlan plan =
        planFailure(
            turn,
            state.attempts,
            state.recoveries,
            classified,
            deadlineAt,
            state.build,
            session,
            profile);
    state.recoveries++;
    if (plan.build != null) {
      state.build = plan.build;
    }
    state.action = plan.action;
    state.recoveredFrom = classified.category();
  }

  private StepExecutionResult completeOrRecover(
      int turn,
      Session session,
      Profile profile,
      StreamDeltaConsumer deltaConsumer,
      Instant deadlineAt,
      StepState state,
      ProviderResponse response) {
    ClassifiedProviderFailure truncation = classifyResponse(profile, response);
    if (truncation == null) {
      return completeStep(turn, deadlineAt, state, response);
    }
    if (!truncation.safeToContinue()) {
      abort(
          turn,
          state.attempts,
          truncation.category(),
          RecoveryAction.ABORT,
          truncation.reasonCode(),
          truncation,
          deadlineAt,
          truncation.safeMessage());
    }
    if (!policy.enabled() || !policy.outputTruncated().enabled()) {
      // 与 032 前行为一致：不启用恢复时不续写，原样返回已截断的纯文本响应。
      return new StepExecutionResult(response, state.build, state.attempts, false);
    }
    if (state.recoveries >= policy.maxRecoveriesPerStep()) {
      abort(
          turn,
          state.attempts,
          truncation.category(),
          RecoveryAction.ABORT,
          RecoveryReasonCode.RECOVERY_EXHAUSTED,
          truncation,
          deadlineAt,
          "恢复次数已用尽，输出仍被截断");
    }
    assertRecoveryBudget(turn, state.attempts, truncation, deadlineAt);
    String prefix = response.content();
    ProviderRequest continuation = continuationRequest(state.build.request(), prefix);
    requireContinuationFits(
        turn, state.attempts, truncation, continuation, state.build, deadlineAt);
    return continueStep(
        turn, session, profile, deltaConsumer, deadlineAt, state, truncation, prefix, continuation);
  }

  private StepExecutionResult completeStep(
      int turn, Instant deadlineAt, StepState state, ProviderResponse response) {
    if (state.recoveredFrom != null) {
      emitStage(
          turn,
          state.attempts,
          null,
          "RECOVERED",
          state.recoveredFrom,
          state.action,
          RecoveryReasonCode.RECOVERED,
          null,
          deadlineAt,
          "第 " + state.attempts + " 次尝试成功完成恢复");
    }
    return new StepExecutionResult(
        response, state.build, state.attempts, state.recoveredFrom != null);
  }

  private StepExecutionResult continueStep(
      int turn,
      Session session,
      Profile profile,
      StreamDeltaConsumer deltaConsumer,
      Instant deadlineAt,
      StepState state,
      ClassifiedProviderFailure truncation,
      String prefix,
      ProviderRequest continuation) {
    emitStage(
        turn,
        state.attempts,
        state.attempts + 1,
        "CONTINUING",
        truncation.category(),
        RecoveryAction.CONTINUE_TRUNCATED,
        truncation.reasonCode(),
        null,
        deadlineAt,
        "输出被截断，发起纯文本续写");
    ContinuationDeltaDeduplicator deduplicator =
        new ContinuationDeltaDeduplicator(
            prefix,
            policy.outputTruncated().maxOverlapChars(),
            policy.outputTruncated().minOverlapChars(),
            deltaConsumer);
    state.recoveries++;
    state.attempts++;
    ProviderResponse continued;
    try {
      continued =
          call(
              session,
              profile,
              continuation,
              deduplicator,
              state.attempts,
              RecoveryAction.CONTINUE_TRUNCATED);
    } catch (ProviderFailureException failure) {
      ClassifiedProviderFailure classified = resolve(failure, profile);
      abortAfterRecovery(
          turn, state.attempts, classified, RecoveryAction.CONTINUE_TRUNCATED, deadlineAt);
      throw failure;
    }
    return mergeContinuation(
        turn,
        profile,
        deadlineAt,
        state,
        truncation,
        prefix,
        continuation,
        deduplicator,
        continued);
  }

  private StepExecutionResult mergeContinuation(
      int turn,
      Profile profile,
      Instant deadlineAt,
      StepState state,
      ClassifiedProviderFailure truncation,
      String prefix,
      ProviderRequest continuation,
      ContinuationDeltaDeduplicator deduplicator,
      ProviderResponse continued) {
    ClassifiedProviderFailure nextTruncation = classifyResponse(profile, continued);
    if (nextTruncation != null) {
      String net = deduplicator.finishAndGetNetNewText();
      abort(
          turn,
          state.attempts,
          nextTruncation.category(),
          RecoveryAction.ABORT,
          RecoveryReasonCode.RECOVERY_EXHAUSTED,
          nextTruncation,
          deadlineAt,
          "续写尝试仍被截断" + (net.isEmpty() ? "" : "，已交付内容不完整"));
    }
    if (!continued.toolCalls().isEmpty()) {
      deduplicator.finishAndGetNetNewText();
      abort(
          turn,
          state.attempts,
          FailureCategory.OUTPUT_TRUNCATED,
          RecoveryAction.ABORT,
          RecoveryReasonCode.INCOMPLETE_TOOL_CALL,
          truncation,
          deadlineAt,
          "续写返回了工具调用，拒绝执行");
    }
    String netNew = deduplicator.finishAndGetNetNewText();
    ProviderResponse merged =
        new ProviderResponse(
            prefix + netNew, List.of(), continued.usage(), continued.finishReason());
    emitStage(
        turn,
        state.attempts,
        null,
        "RECOVERED",
        FailureCategory.OUTPUT_TRUNCATED,
        RecoveryAction.CONTINUE_TRUNCATED,
        RecoveryReasonCode.RECOVERED,
        null,
        deadlineAt,
        "截断已通过续写补齐");
    return new StepExecutionResult(
        merged, continuationBuild(continuation, state.build), state.attempts, true);
  }

  private RecoveryPlan planFailure(
      int turn,
      int attemptIndex,
      int recoveries,
      ClassifiedProviderFailure classified,
      Instant deadlineAt,
      PromptBuildResult build,
      Session session,
      Profile profile) {
    if (!policy.enabled()) {
      abort(
          turn,
          attemptIndex,
          classified.category(),
          RecoveryAction.ABORT,
          RecoveryReasonCode.RECOVERY_DISABLED,
          classified,
          deadlineAt,
          "模型故障恢复未启用");
    }
    if (recoveries >= policy.maxRecoveriesPerStep()) {
      abort(
          turn,
          attemptIndex,
          classified.category(),
          RecoveryAction.ABORT,
          RecoveryReasonCode.RECOVERY_EXHAUSTED,
          classified,
          deadlineAt,
          "本步骤恢复次数已用尽");
    }
    switch (classified.category()) {
      case RATE_LIMIT:
        return planRateLimit(turn, attemptIndex, classified, deadlineAt);
      case CONTEXT_TOO_LONG:
        return planCompression(turn, attemptIndex, classified, deadlineAt, build, session, profile);
      case OUTPUT_TRUNCATED:
      case UNRECOVERABLE:
      default:
        abort(
            turn,
            attemptIndex,
            classified.category(),
            RecoveryAction.ABORT,
            classified.reasonCode(),
            classified,
            deadlineAt,
            classified.safeMessage());
        return null;
    }
  }

  private RecoveryPlan planRateLimit(
      int turn, int attemptIndex, ClassifiedProviderFailure classified, Instant deadlineAt) {
    if (!policy.rateLimit().enabled()) {
      abort(
          turn,
          attemptIndex,
          FailureCategory.RATE_LIMIT,
          RecoveryAction.ABORT,
          RecoveryReasonCode.CATEGORY_DISABLED,
          classified,
          deadlineAt,
          "限流恢复已禁用");
    }
    assertRecoveryBudget(turn, attemptIndex, classified, deadlineAt);
    PlannedWait planned = rateLimitWait(turn, attemptIndex, classified, deadlineAt);
    emitStage(
        turn,
        attemptIndex,
        attemptIndex + 1,
        "WAITING",
        FailureCategory.RATE_LIMIT,
        RecoveryAction.RETRY_AFTER_BACKOFF,
        planned.reason(),
        planned.duration().toMillis(),
        deadlineAt,
        "上游限流，等待 " + planned.duration().toMillis() + "ms 后发起第 " + (attemptIndex + 1) + " 次尝试");
    boolean waited = sleeper.await(planned.duration(), deadlineAt, token());
    if (token() != null && token().isCancelled()) {
      abortCancelled(turn, attemptIndex, classified.category(), deadlineAt, true);
    }
    if (!waited || !clock.instant().isBefore(deadlineAt)) {
      abort(
          turn,
          attemptIndex,
          FailureCategory.RATE_LIMIT,
          RecoveryAction.ABORT,
          RecoveryReasonCode.DEADLINE_EXCEEDED,
          classified,
          deadlineAt,
          "等待期间到达执行截止时间");
    }
    return new RecoveryPlan(RecoveryAction.RETRY_AFTER_BACKOFF, null);
  }

  private PlannedWait rateLimitWait(
      int turn, int attemptIndex, ClassifiedProviderFailure classified, Instant deadlineAt) {
    RecoveryReasonCode reason;
    Duration duration;
    if (classified.retryAfterPresent() && classified.retryAfter() != null) {
      duration = classified.retryAfter();
      reason = RecoveryReasonCode.RATE_LIMIT_RETRY_AFTER;
    } else if (policy.rateLimit().missingHintStrategy() == MissingHintStrategy.BOUNDED_WAIT) {
      duration = policy.rateLimit().defaultWait();
      reason = RecoveryReasonCode.RATE_LIMIT_MISSING_HINT_BOUNDED_WAIT;
    } else {
      abort(
          turn,
          attemptIndex,
          FailureCategory.RATE_LIMIT,
          RecoveryAction.ABORT,
          RecoveryReasonCode.RATE_LIMIT_MISSING_HINT_FAIL_FAST,
          classified,
          deadlineAt,
          "上游未提供可信等待提示，按策略快速失败");
      return null;
    }
    if (duration.compareTo(policy.rateLimit().maxWait()) > 0) {
      abort(
          turn,
          attemptIndex,
          FailureCategory.RATE_LIMIT,
          RecoveryAction.ABORT,
          RecoveryReasonCode.WAIT_EXCEEDS_MAX_CAP,
          classified,
          deadlineAt,
          "等待时长超过单次上限");
    }
    Duration remaining = remaining(deadlineAt);
    if (remaining.minus(duration).compareTo(policy.minRemainingBudget()) < 0) {
      abort(
          turn,
          attemptIndex,
          FailureCategory.RATE_LIMIT,
          RecoveryAction.ABORT,
          RecoveryReasonCode.WAIT_EXCEEDS_BUDGET,
          classified,
          deadlineAt,
          "等待时长超过剩余执行预算");
    }
    return new PlannedWait(reason, duration);
  }

  private RecoveryPlan planCompression(
      int turn,
      int attemptIndex,
      ClassifiedProviderFailure classified,
      Instant deadlineAt,
      PromptBuildResult build,
      Session session,
      Profile profile) {
    if (!policy.contextTooLong().enabled()) {
      abort(
          turn,
          attemptIndex,
          FailureCategory.CONTEXT_TOO_LONG,
          RecoveryAction.ABORT,
          RecoveryReasonCode.CATEGORY_DISABLED,
          classified,
          deadlineAt,
          "上下文超长恢复已禁用");
    }
    assertRecoveryBudget(turn, attemptIndex, classified, deadlineAt);
    emitStage(
        turn,
        attemptIndex,
        attemptIndex + 1,
        "COMPRESSING",
        FailureCategory.CONTEXT_TOO_LONG,
        RecoveryAction.COMPRESS_AND_RETRY,
        classified.reasonCode(),
        null,
        deadlineAt,
        "上下文超长，按激进预算重新组装");
    PromptBuildResult compressed;
    try (ProviderAttemptContext.Scope ignored =
        ProviderAttemptContext.open(1, RecoveryAction.SUMMARY_COMPRESSION)) {
      compressed =
          promptBuilder.buildWithBudget(
              session, profile, aggressivePolicy(build, classified, profile));
    } catch (BudgetExceededException budget) {
      abort(
          turn,
          attemptIndex,
          FailureCategory.CONTEXT_TOO_LONG,
          RecoveryAction.ABORT,
          RecoveryReasonCode.MANDATORY_CONTENT_EXCEEDS_BUDGET,
          classified,
          deadlineAt,
          budget.getMessage());
      throw budget;
    }
    boolean noProgress =
        compressed.rawHeuristicPromptTokens() >= build.rawHeuristicPromptTokens()
            || compressed.breakdown().totalEstimatedInputTokens()
                >= build.breakdown().totalEstimatedInputTokens();
    if (noProgress) {
      abort(
          turn,
          attemptIndex,
          FailureCategory.CONTEXT_TOO_LONG,
          RecoveryAction.ABORT,
          RecoveryReasonCode.COMPRESSION_NO_PROGRESS,
          classified,
          deadlineAt,
          "压缩未能严格缩小输入");
    }
    Integer reported = classified.reportedContextWindowTokens();
    if (reported != null && compressed.breakdown().totalWithReservedOutput() > reported) {
      abort(
          turn,
          attemptIndex,
          FailureCategory.CONTEXT_TOO_LONG,
          RecoveryAction.ABORT,
          RecoveryReasonCode.MANDATORY_CONTENT_EXCEEDS_BUDGET,
          classified,
          deadlineAt,
          "压缩后总占用仍超过上游声明窗口");
    }
    return new RecoveryPlan(RecoveryAction.COMPRESS_AND_RETRY, compressed);
  }

  private void abortAfterRecovery(
      int turn,
      int attemptIndex,
      ClassifiedProviderFailure classified,
      RecoveryAction action,
      Instant deadlineAt) {
    RecoveryReasonCode reason =
        classified.category() == FailureCategory.UNRECOVERABLE
            ? classified.reasonCode()
            : RecoveryReasonCode.RECOVERY_EXHAUSTED;
    abort(
        turn,
        attemptIndex,
        classified.category(),
        RecoveryAction.ABORT,
        reason,
        classified,
        deadlineAt,
        classified.safeMessage());
  }

  private void assertRecoveryBudget(
      int turn, int attemptIndex, ClassifiedProviderFailure classified, Instant deadlineAt) {
    if (token() != null && token().isCancelled()) {
      abortCancelled(turn, attemptIndex, classified.category(), deadlineAt, false);
    }
    if (!clock.instant().isBefore(deadlineAt)) {
      abort(
          turn,
          attemptIndex,
          classified.category(),
          RecoveryAction.ABORT,
          RecoveryReasonCode.DEADLINE_EXCEEDED,
          classified,
          deadlineAt,
          "剩余执行预算不足");
    }
    if (remaining(deadlineAt).compareTo(policy.minRemainingBudget()) < 0) {
      abort(
          turn,
          attemptIndex,
          classified.category(),
          RecoveryAction.ABORT,
          RecoveryReasonCode.WAIT_EXCEEDS_BUDGET,
          classified,
          deadlineAt,
          "剩余执行预算不足以完成恢复");
    }
  }

  private void abortCancelled(
      int turn,
      int attemptIndex,
      FailureCategory category,
      Instant deadlineAt,
      boolean duringWait) {
    RecoveryReasonCode reason =
        duringWait
            ? RecoveryReasonCode.CANCELLED_DURING_WAIT
            : RecoveryReasonCode.CANCELLED_BEFORE_RECOVERY;
    emitStage(
        turn,
        attemptIndex,
        null,
        "ABORTED",
        category,
        RecoveryAction.ABORT,
        reason,
        null,
        deadlineAt,
        duringWait ? "恢复等待期间收到取消" : "恢复开始前收到取消");
    token().throwIfCancelled();
  }

  private void requireContinuationFits(
      int turn,
      int attemptIndex,
      ClassifiedProviderFailure classified,
      ProviderRequest continuation,
      PromptBuildResult build,
      Instant deadlineAt) {
    TokenEstimator estimator = promptBuilder.tokenEstimator();
    if (estimator == null) {
      return;
    }
    String text = plainText(continuation);
    int estimated =
        estimator.estimateText(
                build.breakdown().providerName(), build.breakdown().modelName(), text)
            + estimator.estimateToolSchemas(
                build.breakdown().providerName(),
                build.breakdown().modelName(),
                continuation.availableTools());
    if (estimated > build.breakdown().availableInputTokens()) {
      abort(
          turn,
          attemptIndex,
          classified.category(),
          RecoveryAction.ABORT,
          RecoveryReasonCode.CONTINUATION_EXCEEDS_BUDGET,
          classified,
          deadlineAt,
          "续写请求超出剩余输入预算");
    }
  }

  private PromptBuildResult continuationBuild(
      ProviderRequest continuation, PromptBuildResult previous) {
    TokenEstimator estimator = promptBuilder.tokenEstimator();
    int raw =
        estimator == null
            ? 0
            : estimator.estimateRawPromptTokens(
                plainText(continuation), continuation.availableTools());
    return new PromptBuildResult(
        continuation, previous.breakdown(), raw, List.of(), previous.appliedSummary());
  }

  private static String plainText(ProviderRequest request) {
    if (request.content() != null) {
      return request.content();
    }
    StringBuilder text = new StringBuilder();
    for (ChatMessage message : request.messages()) {
      if (message.content() != null) {
        text.append(message.content()).append('\n');
      }
    }
    return text.toString();
  }

  private static ProviderRequest continuationRequest(ProviderRequest original, String prefix) {
    String delivered = prefix == null ? "" : prefix;
    if (original.hasStructuredMessages()) {
      List<ChatMessage> messages = new ArrayList<>(original.messages());
      messages.add(ChatMessage.assistant(delivered, List.of()));
      messages.add(ChatMessage.user(CONTINUATION_INSTRUCTION));
      return new ProviderRequest(null, messages, original.availableTools());
    }
    return new ProviderRequest(
        delivered + "\n\n" + CONTINUATION_INSTRUCTION, original.availableTools());
  }

  private ContextBudgetPolicy aggressivePolicy(
      PromptBuildResult failed, ClassifiedProviderFailure classified, Profile profile) {
    int reserve = Math.max(1, failed.breakdown().reservedOutputTokens());
    int failedInput = Math.max(1, failed.breakdown().totalEstimatedInputTokens());
    int target = Math.max(1, (int) Math.floor(failedInput * policy.contextTooLong().shrinkRatio()));
    Integer reported = classified.reportedContextWindowTokens();
    if (reported != null && reported > 0) {
      target =
          Math.min(
              target,
              Math.max(1, (int) Math.floor(reported * policy.contextTooLong().shrinkRatio())));
    }
    int targetWindow = Math.max(MIN_WINDOW_TOKENS, target + reserve);
    Map<String, ContextBudgetPolicy.ModelWindowOverride> windows =
        new LinkedHashMap<>(contextBudgetPolicy.modelWindows());
    String model = profile.provider() == null ? null : profile.provider().model();
    if (model != null && !model.isBlank()) {
      windows.put(model, new ContextBudgetPolicy.ModelWindowOverride(targetWindow, reserve, null));
    }
    return new ContextBudgetPolicy(
        Math.max(MIN_WINDOW_TOKENS, targetWindow),
        reserve,
        contextBudgetPolicy.maxOutputReserveRatio(),
        contextBudgetPolicy.safetyMarginRatio(),
        contextBudgetPolicy.unknownModelSafetyMultiplier(),
        Math.max(64, contextBudgetPolicy.perToolResultMaxTokens() / 2),
        Math.min(0.20, contextBudgetPolicy.perToolResultMaxShare()),
        contextBudgetPolicy.snippetHeadChars(),
        contextBudgetPolicy.snippetTailChars(),
        contextBudgetPolicy.refCacheTtl(),
        contextBudgetPolicy.summaryEnabled() && policy.contextTooLong().allowSummary(),
        contextBudgetPolicy.summaryTriggerRatio(),
        2,
        1,
        contextBudgetPolicy.summaryMaxTokens(),
        windows);
  }

  private ClassifiedProviderFailure classifyResponse(Profile profile, ProviderResponse response) {
    return classifier.classifyResponse(
        providerName(profile), providerType(profile), response, false);
  }

  private ClassifiedProviderFailure resolve(ProviderFailureException failure, Profile profile) {
    if (failure.classifiedFailure() != null) {
      return failure.classifiedFailure();
    }
    Throwable cause = failure.getCause() == null ? failure : failure.getCause();
    return classifier.classifyFailure(providerName(profile), providerType(profile), cause);
  }

  private ProviderResponse call(
      Session session,
      Profile profile,
      ProviderRequest request,
      StreamDeltaConsumer consumer,
      int attemptIndex,
      RecoveryAction action) {
    try (ProviderAttemptContext.Scope ignored = ProviderAttemptContext.open(attemptIndex, action)) {
      return providerService.chatStream(session.id(), profile, request, consumer, token());
    }
  }

  private Instant stepDeadline() {
    RunContext context = RunContext.current();
    if (context != null && context.deadlineAt() != null) {
      return context.deadlineAt();
    }
    return clock.instant().plus(policy.fallbackStepBudget());
  }

  private Duration remaining(Instant deadlineAt) {
    return Duration.between(clock.instant(), deadlineAt);
  }

  private void abort(
      int turn,
      int attemptIndex,
      FailureCategory category,
      RecoveryAction action,
      RecoveryReasonCode reasonCode,
      ClassifiedProviderFailure classified,
      Instant deadlineAt,
      String message) {
    emitStage(
        turn,
        attemptIndex,
        null,
        "ABORTED",
        category,
        action,
        reasonCode,
        null,
        deadlineAt,
        message);
    String safeMessage = sanitize(message);
    LOG.warn(
        "模型步骤恢复中止：turn={} attempt={} category={} reason={}",
        turn,
        attemptIndex,
        sanitize(category.name()),
        sanitize(reasonCode.name()));
    throw new ProviderRecoveryAbortException(
        safeMessage.isEmpty() ? reasonCode.name() : safeMessage, category, reasonCode, classified);
  }

  private void emitStage(
      int turn,
      int attemptIndex,
      Integer nextAttemptIndex,
      String stage,
      FailureCategory category,
      RecoveryAction action,
      RecoveryReasonCode reasonCode,
      Long waitMs,
      Instant deadlineAt,
      String message) {
    RunContext context = RunContext.current();
    if (context == null || context.eventSink() == null) {
      return;
    }
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("turn", turn);
    payload.put("attemptIndex", attemptIndex);
    if (nextAttemptIndex != null) {
      payload.put("nextAttemptIndex", nextAttemptIndex);
    }
    payload.put("stage", stage);
    payload.put("failureCategory", category == null ? null : category.name());
    payload.put("recoveryAction", action == null ? null : action.name());
    payload.put("reasonCode", reasonCode == null ? null : reasonCode.name());
    if (waitMs != null) {
      payload.put("waitMs", waitMs);
    }
    payload.put("remainingBudgetMs", Math.max(0L, remaining(deadlineAt).toMillis()));
    payload.put("message", sanitize(message));
    context.eventSink().emit(RunEventType.RECOVERY_STAGE, payload);
  }

  private String sanitize(String message) {
    if (message == null || message.isBlank()) {
      return "";
    }
    String text = sanitizer.sanitize(message).text();
    text = text.replaceAll("[\r\n]", "_");
    if (text.length() > EVENT_MESSAGE_LIMIT) {
      return text.substring(0, EVENT_MESSAGE_LIMIT);
    }
    return text;
  }

  private static String providerName(Profile profile) {
    return profile.provider() == null ? "" : profile.provider().name();
  }

  private static String providerType(Profile profile) {
    return "";
  }

  private static void checkpoint() {
    CancellationToken token = token();
    if (token != null) {
      token.throwIfCancelled();
    }
  }

  private static CancellationToken token() {
    RunContext context = RunContext.current();
    return context == null ? null : context.cancellationToken();
  }

  private record RecoveryPlan(RecoveryAction action, PromptBuildResult build) {}

  private record PlannedWait(RecoveryReasonCode reason, Duration duration) {}

  private static final class StepState {

    private PromptBuildResult build;
    private int attempts;
    private int recoveries;
    private RecoveryAction action = RecoveryAction.NONE;
    private FailureCategory recoveredFrom;

    private StepState(PromptBuildResult build) {
      this.build = build;
    }
  }
}
