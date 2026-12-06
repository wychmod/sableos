package com.sableos.core.hook;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.core.hook.HookActionHandler.HandlerOutcome;
import com.sableos.core.profile.Profile;
import com.sableos.core.profile.ProfileContext;
import com.sableos.core.run.RunContext;
import com.sableos.core.run.RunMode;
import com.sableos.core.run.RunRecord;
import com.sableos.core.run.RuntimeContextSnapshot;
import com.sableos.core.security.SensitiveDataSanitizer;
import com.sableos.core.trace.TraceContext;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 生命周期 Hook 引擎默认实现：确定性排序、内存快照、同步有界前置、虚拟线程后置隔离与原子占坑去重。
 *
 * <p><b>红线</b>：不注册任何 {@code TaskDecorator}；跨线程一律 {@link RuntimeContextSnapshot#capture()} 显式传播并在
 * {@link RuntimeContextSnapshot.Scope} 关闭时恢复；全类无 {@code synchronized} 阻塞；规则热路径只读 {@link
 * AtomicReference} 快照。
 */
@SuppressFBWarnings(
    value = "EI_EXPOSE_REP2",
    justification = "确认误报：规则存储、审计、外发实现与配置都是注入的共享协作者，本类不返回它们。")
public final class DefaultLifecycleHookEngine implements LifecycleHookEngine, AutoCloseable {

  private static final String UNKNOWN_PROFILE = "unknown";
  private static final int MAX_REASON_CHARS = 500;
  private static final int MAX_INPUT_SUMMARY_CHARS = 4096;
  private static final long POST_WAIT_GRACE_MS = 250L;

  /** 与 {@code hook_executions.event_id} 列宽保持一致。 */
  private static final int MAX_EVENT_ID_CHARS = 128;

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final Logger LOG = LoggerFactory.getLogger(DefaultLifecycleHookEngine.class);

  private final HookRuleStore ruleStore;
  private final HookExecutionAuditor auditor;
  private final HookEngineProperties properties;
  private final HookContextProjector projector;
  private final SensitiveDataSanitizer sanitizer;
  private final Map<HookActionType, HookActionHandler> handlers;
  private final AtomicReference<List<HookRule>> rules = new AtomicReference<>(List.of());
  private final ExecutorService hookExecutor;
  private final Semaphore postPermits;
  private final Clock clock;

  /** 生产装配：使用三种内置动作处理器。 */
  public DefaultLifecycleHookEngine(
      HookRuleStore ruleStore,
      HookExecutionAuditor auditor,
      HookNotifyDispatcher notifyDispatcher,
      HookEngineProperties properties,
      SensitiveDataSanitizer sanitizer) {
    this(ruleStore, auditor, notifyDispatcher, properties, sanitizer, List.of(), Clock.systemUTC());
  }

  /**
   * 扩展装配：{@code extraHandlers} 中与内置动作同 {@link HookActionType} 的处理器覆盖内置实现，供自动化测试夹具 模拟缺失决定、门闩暂停与超时。
   */
  @SuppressWarnings("PMD.ThreadPoolCreationRule")
  public DefaultLifecycleHookEngine(
      HookRuleStore ruleStore,
      HookExecutionAuditor auditor,
      HookNotifyDispatcher notifyDispatcher,
      HookEngineProperties properties,
      SensitiveDataSanitizer sanitizer,
      List<HookActionHandler> extraHandlers,
      Clock clock) {
    this.ruleStore = Objects.requireNonNull(ruleStore, "ruleStore 不能为空");
    this.auditor = Objects.requireNonNull(auditor, "auditor 不能为空");
    this.properties = properties == null ? HookEngineProperties.defaults() : properties;
    this.sanitizer = sanitizer == null ? new SensitiveDataSanitizer(List.of()) : sanitizer;
    this.projector = new HookContextProjector(this.sanitizer, this.properties);
    this.clock = clock == null ? Clock.systemUTC() : clock;
    this.hookExecutor = Executors.newVirtualThreadPerTaskExecutor();
    this.postPermits = new Semaphore(this.properties.maxConcurrentPostHooks());
    Map<HookActionType, HookActionHandler> registry = new EnumMap<>(HookActionType.class);
    registry.put(HookActionType.RULE_VALIDATE, new RuleValidateHookHandler(this.properties));
    registry.put(HookActionType.AUDIT_LOG, new AuditLogHookHandler(this.sanitizer));
    registry.put(
        HookActionType.NOTIFY_CHANNEL,
        new NotifyChannelHookHandler(notifyDispatcher, this.properties, this.sanitizer));
    if (extraHandlers != null) {
      for (HookActionHandler handler : extraHandlers) {
        if (handler != null && handler.actionType() != null) {
          registry.put(handler.actionType(), handler);
        }
      }
    }
    this.handlers = Map.copyOf(registry);
    reloadRules();
  }

  @Override
  public void reloadRules() {
    try {
      List<HookRule> loaded = ruleStore.listEnabled();
      rules.set(sortedEnabled(loaded));
    } catch (RuntimeException failure) {
      LOG.warn("Hook 规则加载失败，保留旧快照：{}", safe(failure.getMessage()));
    }
  }

  @Override
  public PreToolHookOutcome evaluatePreTool(PreToolHookRequest request) {
    if (request == null || !properties.enabled()) {
      return PreToolHookOutcome.allow(List.of());
    }
    try {
      return doEvaluatePreTool(request);
    } catch (RuntimeException failure) {
      LOG.warn("PRE_TOOL Hook 评估异常，按 fail-closed 阻断：{}", safe(failure.getMessage()));
      return PreToolHookOutcome.deny(
          null, HookExecutionStatus.FAILED, "Hook 引擎内部错误：" + safe(failure.getMessage()), List.of());
    }
  }

  @Override
  public List<HookExecutionResult> dispatchPostTool(PostToolHookRequest request) {
    if (request == null || !properties.enabled()) {
      return List.of();
    }
    try {
      String profileName = profileName(request.profile());
      String runId = blankToNull(request.runId());
      String sessionId = safeSessionId(request.sessionId());
      String traceId = traceId(request.traceId());
      String toolCallId = blankToNull(request.toolCallId());
      String eventId = blankToNull(request.eventId());
      if (eventId == null) {
        eventId = hookEventId("post_tool", runId != null ? runId : sessionId, toolCallId);
      } else {
        eventId = fitEventId(eventId);
      }
      RunMode runMode = currentRunMode();
      Instant timestamp = clock.instant();
      String finalEventId = eventId;
      List<HookRule> matched = matching(HookPoint.POST_TOOL, profileName, request.toolName());
      return dispatchObserving(
          matched,
          rule ->
              projector.projectPostTool(
                  finalEventId,
                  runId,
                  sessionId,
                  traceId,
                  profileName,
                  runMode,
                  timestamp,
                  toolCallId,
                  request.toolName(),
                  request.sideEffectClass(),
                  request.executionMode(),
                  request.actualResult(),
                  request.toolDurationMs()));
    } catch (RuntimeException failure) {
      LOG.warn("POST_TOOL Hook 分发异常（不影响工具结果）：{}", safe(failure.getMessage()));
      return List.of();
    }
  }

  @Override
  public List<HookExecutionResult> dispatchRunEnd(RunEndHookRequest request) {
    if (request == null || request.terminalRun() == null || !properties.enabled()) {
      return List.of();
    }
    try {
      RunRecord terminalRun = request.terminalRun();
      String profileName = profileName(terminalRun.profileName());
      String traceId = traceId(terminalRun.traceId());
      String eventId = blankToNull(request.eventId());
      if (eventId == null && request.terminalEvent() != null) {
        eventId = blankToNull(request.terminalEvent().eventId());
      }
      if (eventId == null) {
        eventId = "run_end:" + terminalRun.runId();
      }
      eventId = fitEventId(eventId);
      String finalEventId = eventId;
      List<HookRule> matched = matching(HookPoint.RUN_END, profileName, null);
      return dispatchObserving(
          matched,
          rule ->
              projector.projectRunEnd(finalEventId, terminalRun, request.terminalEvent(), traceId));
    } catch (RuntimeException failure) {
      LOG.warn("RUN_END Hook 分发异常（不改变终态）：{}", safe(failure.getMessage()));
      return List.of();
    }
  }

  @Override
  public void close() {
    hookExecutor.shutdownNow();
  }

  private PreToolHookOutcome doEvaluatePreTool(PreToolHookRequest request) {
    String profileName = profileName(request.profile());
    String runId = blankToNull(request.runId());
    String sessionId = safeSessionId(request.sessionId());
    String traceId = traceId(request.traceId());
    String toolCallId = blankToNull(request.toolCallId());
    String eventId = blankToNull(request.eventId());
    if (eventId == null) {
      eventId = hookEventId("pre_tool", runId != null ? runId : sessionId, toolCallId);
    } else {
      eventId = fitEventId(eventId);
    }
    RunMode runMode = currentRunMode();
    Instant timestamp = clock.instant();
    List<HookRule> matched = matching(HookPoint.PRE_TOOL, profileName, request.toolName());
    if (matched.isEmpty()) {
      return PreToolHookOutcome.allow(List.of());
    }
    List<HookExecutionResult> executions = new ArrayList<>(matched.size());
    int order = 0;
    for (HookRule rule : matched) {
      order++;
      HookContext context =
          projector.projectPreTool(
              rule,
              eventId,
              runId,
              sessionId,
              traceId,
              profileName,
              runMode,
              timestamp,
              toolCallId,
              request.toolName(),
              request.sideEffectClass(),
              request.rawArgumentsJson());
      ClaimResult claim = claim(rule, context, order);
      if (!claim.claimed()) {
        HookExecutionResult deduplicated = deduplicatedResult(rule, eventId, order, claim.error());
        executions.add(deduplicated);
        if (!deduplicated.isAllow()) {
          return blockBy(rule, deduplicated, executions);
        }
        continue;
      }
      int timeoutMs = properties.capPreToolTimeout(rule.timeoutMs());
      long startedNanos = System.nanoTime();
      ExecutionResult result = await(submit(rule, context), timeoutMs);
      long durationMs = elapsedMillis(startedNanos);
      HookExecutionResult recorded =
          recordPreTool(rule, context, claim.executionId(), order, result, timeoutMs, durationMs);
      executions.add(recorded);
      if (!recorded.isAllow()) {
        return blockBy(rule, recorded, executions);
      }
    }
    return PreToolHookOutcome.allow(executions);
  }

  private PreToolHookOutcome blockBy(
      HookRule rule, HookExecutionResult result, List<HookExecutionResult> executions) {
    String reason =
        sanitizeReason(
            "hook="
                + rule.name()
                + " status="
                + (result.status() == null ? "UNKNOWN" : result.status().name())
                + " "
                + (result.reason() == null ? "" : result.reason()));
    return PreToolHookOutcome.deny(rule.id(), result.status(), reason, executions);
  }

  private List<HookExecutionResult> dispatchObserving(
      List<HookRule> matched, Function<HookRule, HookContext> contextFactory) {
    if (matched.isEmpty()) {
      return List.of();
    }
    List<HookExecutionResult> ordered = new ArrayList<>(matched.size());
    for (int i = 0; i < matched.size(); i++) {
      ordered.add(null);
    }
    List<PendingHook> pending = new ArrayList<>(matched.size());
    // 已获取与已归还都以原子计数记录：中途异常时 finally 归还差额，避免信号量泄漏后后置 Hook 永久降级。
    AtomicInteger acquired = new AtomicInteger();
    AtomicInteger released = new AtomicInteger();
    try {
      prepareObserving(matched, contextFactory, ordered, pending, acquired, released);
      awaitPending(pending, ordered, released);
    } catch (RuntimeException failure) {
      LOG.warn("POST_TOOL Hook 分发中途异常（不影响工具结果）：{}", safe(failure.getMessage()));
    } finally {
      releasePermits(acquired.get() - released.get());
    }
    List<HookExecutionResult> results = new ArrayList<>(ordered.size());
    for (HookExecutionResult result : ordered) {
      if (result != null) {
        results.add(result);
      }
    }
    return List.copyOf(results);
  }

  private void prepareObserving(
      List<HookRule> matched,
      Function<HookRule, HookContext> contextFactory,
      List<HookExecutionResult> ordered,
      List<PendingHook> pending,
      AtomicInteger acquired,
      AtomicInteger released) {
    int order = 0;
    for (HookRule rule : matched) {
      order++;
      HookContext context = contextFactory.apply(rule);
      ClaimResult claim = claim(rule, context, order);
      if (!claim.claimed()) {
        ordered.set(order - 1, deduplicatedResult(rule, context.eventId(), order, claim.error()));
        continue;
      }
      if (!acquirePermit()) {
        ordered.set(
            order - 1,
            failBeforeRun(rule, context, claim.executionId(), order, "Hook 并发配额耗尽，跳过执行"));
        continue;
      }
      acquired.incrementAndGet();
      int timeoutMs = properties.capPostHookTimeout(rule.timeoutMs());
      Future<HandlerOutcome> future = submit(rule, context);
      if (future == null) {
        postPermits.release();
        released.incrementAndGet();
        acquired.decrementAndGet();
        ordered.set(
            order - 1, failBeforeRun(rule, context, claim.executionId(), order, "Hook 执行器已关闭"));
        continue;
      }
      pending.add(
          new PendingHook(
              rule, context, claim.executionId(), order, timeoutMs, future, System.nanoTime()));
    }
  }

  private void releasePermits(int count) {
    for (int i = 0; i < count; i++) {
      postPermits.release();
    }
  }

  private HookExecutionResult failBeforeRun(
      HookRule rule, HookContext context, Long executionId, int order, String reason) {
    complete(executionId, null, HookExecutionStatus.FAILED, HookExecutionMode.REAL, reason, 0L);
    return new HookExecutionResult(
        executionId,
        rule.id(),
        rule.name(),
        context.hookPoint(),
        context.eventId(),
        order,
        null,
        HookExecutionStatus.FAILED,
        HookExecutionMode.REAL,
        sanitizeReason(reason),
        0L,
        false);
  }

  private void awaitPending(
      List<PendingHook> pending, List<HookExecutionResult> ordered, AtomicInteger released) {
    long maxTimeoutMs = 0L;
    for (PendingHook hook : pending) {
      maxTimeoutMs = Math.max(maxTimeoutMs, hook.timeoutMs());
    }
    long deadlineNanos =
        System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(maxTimeoutMs + POST_WAIT_GRACE_MS);
    for (PendingHook hook : pending) {
      ExecutionResult result = awaitOne(hook, deadlineNanos);
      long durationMs = elapsedMillis(hook.startedNanos());
      ordered.set(hook.order() - 1, recordObserving(hook, result, durationMs));
      postPermits.release();
      released.incrementAndGet();
    }
  }

  private ExecutionResult awaitOne(PendingHook hook, long deadlineNanos) {
    // 单 Hook 硬超时必须按自己的截止时间判定：若只用整批最长期限，慢兄弟会把短超时规则拖成 SUCCEEDED。
    // 先判截止时间再判 isDone，否则「慢兄弟已耗尽窗口、本 Hook 刚结束但已超自身期限」仍会被当成成功。
    long hookDeadlineNanos = hook.startedNanos() + TimeUnit.MILLISECONDS.toNanos(hook.timeoutMs());
    long nowNanos = System.nanoTime();
    if (nowNanos >= hookDeadlineNanos) {
      if (!hook.future().isDone()) {
        hook.future().cancel(true);
      }
      return ExecutionResult.forced(HookExecutionStatus.TIMEOUT, timeoutReason(hook.timeoutMs()));
    }
    if (hook.future().isDone()) {
      // 兄弟已收敛：直接取结果，不受前面慢 Hook 消耗的等待窗口影响。
      return awaitCompleted(hook.future());
    }
    long effectiveDeadlineNanos = Math.min(deadlineNanos, hookDeadlineNanos);
    long remainingNanos = effectiveDeadlineNanos - nowNanos;
    if (remainingNanos <= 0L) {
      hook.future().cancel(true);
      return ExecutionResult.forced(HookExecutionStatus.TIMEOUT, timeoutReason(hook.timeoutMs()));
    }
    return awaitUntil(hook.future(), remainingNanos, hook.timeoutMs());
  }

  private HookExecutionResult recordPreTool(
      HookRule rule,
      HookContext context,
      Long executionId,
      int order,
      ExecutionResult result,
      int timeoutMs,
      long durationMs) {
    HookExecutionStatus status;
    HookDecision decision;
    HookExecutionMode mode = HookExecutionMode.REAL;
    String reason;
    if (result.forcedStatus() != null) {
      status = result.forcedStatus();
      decision = HookDecision.DENY;
      reason = result.error();
      if (status == HookExecutionStatus.TIMEOUT) {
        reason = timeoutReason(timeoutMs);
      }
    } else {
      HookActionHandler.HandlerOutcome outcome = result.outcome();
      if (outcome == null || outcome.decision() == null) {
        status = HookExecutionStatus.INVALID_DECISION;
        decision = HookDecision.DENY;
        reason = outcome == null || outcome.reason() == null ? "Hook 未返回可识别的决定" : outcome.reason();
      } else if (outcome.decision() == HookDecision.DENY) {
        status =
            (outcome.status() == null || outcome.status() == HookExecutionStatus.SUCCEEDED)
                ? HookExecutionStatus.DENIED
                : outcome.status();
        decision = HookDecision.DENY;
        mode = outcome.executionMode() == null ? HookExecutionMode.REAL : outcome.executionMode();
        reason = outcome.reason();
      } else if (outcome.status() == null || outcome.status() == HookExecutionStatus.SUCCEEDED) {
        status = HookExecutionStatus.SUCCEEDED;
        decision = HookDecision.ALLOW;
        mode = outcome.executionMode() == null ? HookExecutionMode.REAL : outcome.executionMode();
        reason = outcome.reason();
      } else {
        status = outcome.status();
        decision = HookDecision.DENY;
        mode = outcome.executionMode() == null ? HookExecutionMode.REAL : outcome.executionMode();
        reason =
            "Hook 声明 ALLOW 但状态为 "
                + status.name()
                + (outcome.reason() == null ? "" : "：" + outcome.reason());
      }
    }
    String sanitizedReason = sanitizeReason(reason);
    complete(executionId, decision, status, mode, sanitizedReason, durationMs);
    return new HookExecutionResult(
        executionId,
        rule.id(),
        rule.name(),
        context.hookPoint(),
        context.eventId(),
        order,
        decision,
        status,
        mode,
        sanitizedReason,
        durationMs,
        false);
  }

  private HookExecutionResult recordObserving(
      PendingHook hook, ExecutionResult result, long durationMs) {
    HookExecutionStatus status;
    HookExecutionMode mode = HookExecutionMode.REAL;
    String reason;
    if (result.forcedStatus() != null) {
      status = result.forcedStatus();
      reason =
          status == HookExecutionStatus.TIMEOUT ? timeoutReason(hook.timeoutMs()) : result.error();
    } else {
      HookActionHandler.HandlerOutcome outcome = result.outcome();
      if (outcome == null) {
        status = HookExecutionStatus.FAILED;
        reason = "Hook 未返回结果";
      } else if (outcome.status() == null || outcome.status() == HookExecutionStatus.RUNNING) {
        status = HookExecutionStatus.FAILED;
        reason = outcome.reason() == null ? "Hook 返回了非法状态" : outcome.reason();
      } else {
        status = outcome.status();
        mode = outcome.executionMode() == null ? HookExecutionMode.REAL : outcome.executionMode();
        reason = outcome.reason();
      }
    }
    String sanitizedReason = sanitizeReason(reason);
    complete(hook.executionId(), null, status, mode, sanitizedReason, durationMs);
    return new HookExecutionResult(
        hook.executionId(),
        hook.rule().id(),
        hook.rule().name(),
        hook.context().hookPoint(),
        hook.context().eventId(),
        hook.order(),
        null,
        status,
        mode,
        sanitizedReason,
        durationMs,
        false);
  }

  private Future<HandlerOutcome> submit(HookRule rule, HookContext context) {
    RuntimeContextSnapshot snapshot = RuntimeContextSnapshot.capture();
    try {
      return hookExecutor.submit(
          () -> {
            try (RuntimeContextSnapshot.Scope ignored = snapshot.openInCurrentThread()) {
              HookActionHandler handler = handlers.get(rule.actionType());
              if (handler == null) {
                throw new IllegalStateException("未注册的 Hook 动作处理器：" + rule.actionType());
              }
              return handler.execute(rule, context);
            }
          });
    } catch (RejectedExecutionException rejected) {
      return null;
    }
  }

  private ExecutionResult await(Future<HandlerOutcome> future, int timeoutMs) {
    if (future == null) {
      return ExecutionResult.forced(HookExecutionStatus.FAILED, "Hook 执行器已关闭");
    }
    return awaitUntil(future, TimeUnit.MILLISECONDS.toNanos(timeoutMs), timeoutMs);
  }

  private ExecutionResult awaitUntil(
      Future<HandlerOutcome> future, long remainingNanos, int timeoutMs) {
    try {
      return ExecutionResult.completed(future.get(remainingNanos, TimeUnit.NANOSECONDS));
    } catch (TimeoutException timeout) {
      future.cancel(true);
      return ExecutionResult.forced(HookExecutionStatus.TIMEOUT, timeoutReason(timeoutMs));
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      future.cancel(true);
      return ExecutionResult.forced(HookExecutionStatus.FAILED, "Hook 等待被中断");
    } catch (CancellationException cancelled) {
      return ExecutionResult.forced(HookExecutionStatus.FAILED, "Hook 执行被取消");
    } catch (ExecutionException failure) {
      Throwable cause = failure.getCause() == null ? failure : failure.getCause();
      return ExecutionResult.forced(HookExecutionStatus.FAILED, "Hook 执行异常：" + cause.getMessage());
    }
  }

  private ExecutionResult awaitCompleted(Future<HandlerOutcome> future) {
    try {
      return ExecutionResult.completed(future.get());
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      return ExecutionResult.forced(HookExecutionStatus.FAILED, "Hook 等待被中断");
    } catch (CancellationException cancelled) {
      return ExecutionResult.forced(HookExecutionStatus.FAILED, "Hook 执行被取消");
    } catch (ExecutionException failure) {
      Throwable cause = failure.getCause() == null ? failure : failure.getCause();
      return ExecutionResult.forced(HookExecutionStatus.FAILED, "Hook 执行异常：" + cause.getMessage());
    }
  }

  private ClaimResult claim(HookRule rule, HookContext context, int order) {
    HookExecutionRecord record =
        new HookExecutionRecord(
            null,
            rule.id(),
            rule.name(),
            context.hookPoint(),
            rule.actionType(),
            context.eventId(),
            context.runId(),
            context.sessionId(),
            context.toolCallId(),
            context.toolName(),
            context.profileName(),
            context.runMode(),
            order,
            null,
            HookExecutionStatus.RUNNING,
            HookExecutionMode.REAL,
            null,
            inputSummary(context),
            0L,
            context.traceId(),
            clock.instant(),
            null);
    try {
      Optional<Long> claimed = auditor.tryClaim(record);
      if (claimed == null || claimed.isEmpty()) {
        return new ClaimResult(false, null, false);
      }
      return new ClaimResult(true, claimed.get(), false);
    } catch (RuntimeException failure) {
      LOG.warn("Hook 占坑失败：hook={} error={}", safe(rule.name()), safe(failure.getMessage()));
      return new ClaimResult(false, null, true);
    }
  }

  private HookExecutionResult deduplicatedResult(
      HookRule rule, String eventId, int order, boolean claimError) {
    if (claimError) {
      return new HookExecutionResult(
          null,
          rule.id(),
          rule.name(),
          rule.hookPoint(),
          eventId,
          order,
          null,
          HookExecutionStatus.FAILED,
          HookExecutionMode.SKIPPED,
          "Hook 占坑失败，按 fail-closed 处理",
          0L,
          true);
    }
    Optional<HookExecutionRecord> existing = findExisting(rule.id(), eventId);
    if (existing.isPresent()) {
      HookExecutionRecord record = existing.get();
      return new HookExecutionResult(
          record.id(),
          record.hookId(),
          record.hookName(),
          record.hookPoint(),
          record.eventId(),
          order,
          record.decision(),
          record.status(),
          record.executionMode(),
          "事件已处理（去重）",
          0L,
          true);
    }
    return new HookExecutionResult(
        null,
        rule.id(),
        rule.name(),
        rule.hookPoint(),
        eventId,
        order,
        null,
        HookExecutionStatus.FAILED,
        HookExecutionMode.SKIPPED,
        "重复事件但未找到原审计记录",
        0L,
        true);
  }

  private Optional<HookExecutionRecord> findExisting(String hookId, String eventId) {
    try {
      return auditor.findByHookIdAndEventId(hookId, eventId);
    } catch (RuntimeException failure) {
      LOG.warn("Hook 去重查询失败：hookId={} error={}", safe(hookId), safe(failure.getMessage()));
      return Optional.empty();
    }
  }

  private void complete(
      long executionId,
      HookDecision decision,
      HookExecutionStatus status,
      HookExecutionMode mode,
      String reason,
      long durationMs) {
    try {
      auditor.complete(
          executionId, decision, status, mode, sanitizeReason(reason), durationMs, clock.instant());
    } catch (RuntimeException failure) {
      LOG.warn(
          "Hook 审计收尾失败：id={} error={}",
          safe(String.valueOf(executionId)),
          safe(failure.getMessage()));
    }
  }

  private boolean acquirePermit() {
    try {
      long timeoutMs = properties.dispatchAcquireTimeoutMs();
      if (timeoutMs <= 0L) {
        return postPermits.tryAcquire();
      }
      return postPermits.tryAcquire(timeoutMs, TimeUnit.MILLISECONDS);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      return false;
    }
  }

  private List<HookRule> matching(HookPoint point, String profileName, String toolName) {
    List<HookRule> matched = new ArrayList<>();
    for (HookRule rule : rules.get()) {
      if (rule.matches(point, profileName, toolName)) {
        matched.add(rule);
      }
    }
    int max = properties.maxRulesPerPoint();
    if (matched.size() > max) {
      LOG.warn("Hook 规则命中数超过上限，截断到 {}：point={}", safe(String.valueOf(max)), safe(point.name()));
      return List.copyOf(matched.subList(0, max));
    }
    return List.copyOf(matched);
  }

  private static List<HookRule> sortedEnabled(List<HookRule> loaded) {
    List<HookRule> snapshot = new ArrayList<>();
    if (loaded != null) {
      for (HookRule rule : loaded) {
        if (rule != null && rule.enabled()) {
          snapshot.add(rule);
        }
      }
    }
    snapshot.sort(HookRule.DETERMINISTIC_ORDER);
    return List.copyOf(snapshot);
  }

  private String inputSummary(HookContext context) {
    Map<String, Object> summary = new LinkedHashMap<>();
    summary.put("argumentKeys", context.argumentKeys());
    if (!context.projectedArguments().isEmpty()) {
      summary.put("projectedArguments", context.projectedArguments());
    }
    if (context.argumentPreview() != null) {
      summary.put("argumentPreview", context.argumentPreview());
    }
    summary.put("inputRedacted", context.inputRedacted());
    putIfPresent(summary, "toolSuccess", context.toolSuccess());
    putIfPresent(summary, "toolDurationMs", context.toolDurationMs());
    putIfPresent(
        summary,
        "toolExecutionMode",
        context.toolExecutionMode() == null ? null : context.toolExecutionMode().name());
    putIfPresent(summary, "resultSummary", context.resultSummary());
    putIfPresent(summary, "resultTruncated", context.resultTruncated());
    putIfPresent(summary, "resultRedacted", context.resultRedacted());
    putIfPresent(
        summary,
        "terminalStatus",
        context.terminalStatus() == null ? null : context.terminalStatus().name());
    putIfPresent(summary, "terminalReason", context.terminalReason());
    putIfPresent(summary, "partialOutputIncomplete", context.partialOutputIncomplete());
    if (context.finishedAt() != null) {
      summary.put("finishedAt", context.finishedAt().toString());
    }
    putIfPresent(summary, "errorSummary", context.errorSummary());
    try {
      String json = MAPPER.writeValueAsString(summary);
      return json.length() > MAX_INPUT_SUMMARY_CHARS
          ? json.substring(0, MAX_INPUT_SUMMARY_CHARS)
          : json;
    } catch (JsonProcessingException ignored) {
      return "{}";
    }
  }

  private static void putIfPresent(Map<String, Object> target, String key, Object value) {
    if (value != null) {
      target.put(key, value);
    }
  }

  private String sanitizeReason(String reason) {
    if (reason == null) {
      return null;
    }
    String sanitized = sanitizer.sanitizeForLog(reason);
    return sanitized.length() > MAX_REASON_CHARS
        ? sanitized.substring(0, MAX_REASON_CHARS)
        : sanitized;
  }

  private static String timeoutReason(int timeoutMs) {
    return "Hook 执行超时（上限 " + timeoutMs + "ms）";
  }

  private static long elapsedMillis(long startedNanos) {
    return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNanos);
  }

  private static String profileName(Profile profile) {
    if (profile != null && profile.name() != null && !profile.name().isBlank()) {
      return profile.name();
    }
    Profile current = ProfileContext.current();
    return profileName(current == null ? null : current.name());
  }

  private static String profileName(String name) {
    return (name == null || name.isBlank()) ? UNKNOWN_PROFILE : name;
  }

  private static RunMode currentRunMode() {
    RunContext context = RunContext.current();
    return context == null || context.mode() == null ? RunMode.NORMAL : context.mode();
  }

  private static String traceId(String provided) {
    if (provided != null && !provided.isBlank()) {
      return provided;
    }
    return TraceContext.traceId();
  }

  private static String safeSessionId(String sessionId) {
    return sessionId == null ? "" : sessionId;
  }

  private static String blankToNull(String value) {
    return (value == null || value.isBlank()) ? null : value;
  }

  /** 落库事件标识必须压进 {@code hook_executions.event_id} 的 128 字符列宽；超长保留可读前缀 + 稳定散列后缀。 */
  private static String hookEventId(String point, String scope, String toolCallId) {
    String raw =
        point
            + ":"
            + (scope == null ? "unknown" : scope)
            + ":"
            + (toolCallId == null ? "unknown" : toolCallId);
    return fitEventId(raw);
  }

  private static String fitEventId(String eventId) {
    if (eventId == null || eventId.length() <= MAX_EVENT_ID_CHARS) {
      return eventId;
    }
    String suffix = Integer.toHexString(eventId.hashCode());
    int prefixLength = MAX_EVENT_ID_CHARS - suffix.length() - 1;
    return eventId.substring(0, prefixLength) + "#" + suffix;
  }

  private static String safe(String value) {
    return value == null ? null : value.replaceAll("[\r\n]", "_");
  }

  private record ClaimResult(boolean claimed, Long executionId, boolean error) {}

  private record PendingHook(
      HookRule rule,
      HookContext context,
      Long executionId,
      int order,
      int timeoutMs,
      Future<HandlerOutcome> future,
      long startedNanos) {}

  private record ExecutionResult(
      HookActionHandler.HandlerOutcome outcome, HookExecutionStatus forcedStatus, String error) {

    static ExecutionResult completed(HookActionHandler.HandlerOutcome outcome) {
      return new ExecutionResult(outcome, null, null);
    }

    static ExecutionResult forced(HookExecutionStatus status, String error) {
      return new ExecutionResult(null, status, error);
    }
  }
}
