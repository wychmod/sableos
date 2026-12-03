package com.sableos.core.run;

import com.sableos.core.provider.ProviderFailureException;
import com.sableos.core.security.SensitiveDataSanitizer;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 运行受理、单终态和截止时间。
 *
 * <p>内存锁只保护序号和终态认领，持锁期间不做 JDBC 或网络 IO。真正的终态以条件更新影响行数为准。
 */
public final class RunCoordinator implements AutoCloseable {

  public static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(60);
  private static final int STRIPES = 64;
  private static final int ERROR_LIMIT = 512;
  private static final Logger LOG = LoggerFactory.getLogger(RunCoordinator.class);

  private final RunStore store;
  private final RunEventBus bus;
  private final Clock clock;
  private final Duration defaultTimeout;
  private final SensitiveDataSanitizer sanitizer;
  private final ConcurrentMap<String, ActiveRun> active = new ConcurrentHashMap<>();
  private final ReentrantLock[] stripes = new ReentrantLock[STRIPES];
  private final Thread watchdog;
  private volatile boolean open = true;

  public RunCoordinator(
      RunStore store,
      RunEventBus bus,
      Clock clock,
      Duration defaultTimeout,
      SensitiveDataSanitizer sanitizer,
      boolean startWatchdog) {
    this.store = Objects.requireNonNull(store, "store 不能为空");
    this.bus = Objects.requireNonNull(bus, "bus 不能为空");
    this.clock = clock == null ? Clock.systemUTC() : clock;
    this.defaultTimeout = defaultTimeout == null ? DEFAULT_TIMEOUT : defaultTimeout;
    this.sanitizer =
        sanitizer == null ? new SensitiveDataSanitizer(java.util.List.of()) : sanitizer;
    for (int i = 0; i < STRIPES; i++) {
      stripes[i] = new ReentrantLock();
    }
    if (startWatchdog) {
      this.watchdog =
          Thread.ofVirtual()
              .name("sableos-run-deadline")
              .start(
                  () -> {
                    while (open) {
                      try {
                        Thread.sleep(50);
                      } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        return;
                      }
                      sweepExpiredRuns();
                    }
                  });
    } else {
      this.watchdog = null;
    }
  }

  public Clock clock() {
    return clock;
  }

  /** 受理一次运行并落库，此时还不发事件，方便流式端点先挂上订阅者。 */
  public String accept(Request request) {
    Objects.requireNonNull(request, "request 不能为空");
    Instant acceptedAt = clock.instant();
    Duration timeout = request.timeout() == null ? defaultTimeout : request.timeout();
    String runId = RunIds.newRunId();
    RunRecord record =
        new RunRecord(
            runId,
            request.sessionId(),
            request.parentRunId(),
            request.profileName(),
            request.entryPoint(),
            request.mode() == null ? RunMode.NORMAL : request.mode(),
            request.ownerPrincipalId(),
            request.traceId(),
            RunStatus.ACCEPTED,
            null,
            null,
            false,
            0,
            acceptedAt,
            null,
            acceptedAt.plus(timeout),
            null,
            acceptedAt);
    store.insert(record);
    ActiveRun run = new ActiveRun(record, this);
    run.token.onCancel(
        () -> {
          Thread worker = run.worker;
          if (worker != null) {
            worker.interrupt();
          }
        });
    active.put(runId, run);
    return runId;
  }

  /** 发布 seq=1 的已接受事件。重复调用无效果。 */
  public void publishAccepted(String runId) {
    ActiveRun run = required(runId);
    ReentrantLock stripe = stripe(runId);
    stripe.lock();
    try {
      if (run.acceptedPublished) {
        return;
      }
      run.acceptedPublished = true;
      run.seq.set(1);
    } finally {
      stripe.unlock();
    }
    bus.publish(event(run, 1, RunEventType.RUN_ACCEPTED, acceptedPayload(run)));
    store.noteProgress(runId, 1, false);
  }

  public RunContext context(String runId) {
    return required(runId).context;
  }

  public Optional<RunRecord> find(String runId) {
    return store.findById(runId);
  }

  public boolean markRunning(String runId) {
    ActiveRun run = required(runId);
    if (run.token.isCancelled() || !clock.instant().isBefore(run.deadline)) {
      convergeFromToken(runId);
      return false;
    }
    return store.markRunning(runId, clock.instant());
  }

  public void bindWorker(String runId, Thread worker) {
    ActiveRun run = active.get(runId);
    if (run != null) {
      run.worker = worker;
    }
  }

  public RunRecord complete(String runId) {
    return finish(runId, RunStatus.COMPLETED, "COMPLETED", null).record();
  }

  public RunRecord fail(String runId, Throwable error) {
    return finish(runId, RunStatus.FAILED, reasonOf(error), messageOf(error)).record();
  }

  public RunRecord timeout(String runId) {
    ActiveRun run = active.get(runId);
    if (run != null) {
      run.token.cancel(CancellationToken.Cause.TIMED_OUT);
    }
    return finish(runId, RunStatus.TIMED_OUT, "DEADLINE_EXCEEDED", "运行超过受理时限").record();
  }

  public CancelOutcome cancel(String runId) {
    RunRecord current = store.findById(runId).orElseThrow(() -> missing(runId));
    if (current.status().isTerminal()) {
      return CancelOutcome.already(current);
    }
    ActiveRun run = active.get(runId);
    if (run != null) {
      run.token.cancel(CancellationToken.Cause.USER_CANCELLED);
    }
    TerminalResult result = finish(runId, RunStatus.CANCELLED, "USER_CANCELLED", null);
    if (!result.transitioned() || result.record().status() != RunStatus.CANCELLED) {
      return CancelOutcome.already(result.record());
    }
    return new CancelOutcome(result.record(), true, false);
  }

  /** 令牌已经触发时补一次终态迁移。已经终态则原样返回。 */
  public RunRecord convergeFromToken(String runId) {
    ActiveRun run = active.get(runId);
    if (run == null) {
      return store.findById(runId).orElse(null);
    }
    CancellationToken.Cause cause = run.token.cause();
    if (cause == CancellationToken.Cause.USER_CANCELLED) {
      return finish(runId, RunStatus.CANCELLED, "USER_CANCELLED", null).record();
    }
    if (cause == CancellationToken.Cause.TIMED_OUT || !clock.instant().isBefore(run.deadline)) {
      if (cause != CancellationToken.Cause.TIMED_OUT) {
        run.token.cancel(CancellationToken.Cause.TIMED_OUT);
      }
      return finish(runId, RunStatus.TIMED_OUT, "DEADLINE_EXCEEDED", "运行超过受理时限").record();
    }
    return store.findById(runId).orElse(null);
  }

  /** 把已经越过截止时间的活跃运行收敛成超时。测试推进时钟后调用。 */
  public void sweepExpiredRuns() {
    Instant now = clock.instant();
    for (ActiveRun run : active.values()) {
      if (run.outcome == null && !now.isBefore(run.deadline)) {
        timeout(run.runId);
      }
    }
  }

  /** 给已经终态的运行补一条当前终态事件，不做历史回放。 */
  public RunEvent terminalSnapshot(RunRecord record) {
    ActiveRun synthetic = new ActiveRun(record, this);
    return event(
        synthetic,
        Math.max(record.lastSeq(), 1),
        RunEventType.RUN_TERMINAL,
        terminalPayload(record));
  }

  @Override
  public void close() {
    open = false;
    if (watchdog != null) {
      watchdog.interrupt();
    }
  }

  private TerminalResult finish(String runId, RunStatus status, String reason, String error) {
    ActiveRun run = active.get(runId);
    if (run == null) {
      RunRecord existing = store.findById(runId).orElseThrow(() -> missing(runId));
      if (existing.status().isTerminal()) {
        return new TerminalResult(existing, false);
      }
      boolean won =
          store.transitionToTerminal(
              runId,
              status,
              reason,
              sanitize(error),
              false,
              Math.max(existing.lastSeq(), 1),
              clock.instant());
      return new TerminalResult(store.findById(runId).orElse(existing), won);
    }
    boolean owner;
    long seq;
    boolean partial;
    ReentrantLock stripe = stripe(runId);
    stripe.lock();
    try {
      if (run.outcome != null) {
        return new TerminalResult(run.outcome.record(), false);
      }
      owner = !run.terminalClaimed;
      if (owner) {
        run.terminalClaimed = true;
        seq = run.seq.incrementAndGet();
        partial = status != RunStatus.COMPLETED && run.context.hasEmittedText();
      } else {
        seq = run.seq.get();
        partial = false;
      }
    } finally {
      stripe.unlock();
    }
    if (!owner) {
      await(run);
      return new TerminalResult(run.outcome.record(), false);
    }
    TerminalResult result;
    try {
      boolean won =
          store.transitionToTerminal(
              runId, status, reason, sanitize(error), partial, seq, clock.instant());
      RunRecord record = store.findById(runId).orElseThrow(() -> missing(runId));
      if (won) {
        bus.publish(event(run, seq, RunEventType.RUN_TERMINAL, terminalPayload(record)));
        LOG.info(
            "运行终态：runId={} status={} reason={}", safe(runId), safe(status.name()), safe(reason));
      }
      result = new TerminalResult(record, won);
      run.outcome = result;
      return result;
    } finally {
      run.done.countDown();
      active.remove(runId, run);
    }
  }

  private static void await(ActiveRun run) {
    try {
      run.done.await();
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
    }
  }

  private RunEvent emit(
      ActiveRun run, RunEventType type, Map<String, Object> payload, boolean text) {
    if (text) {
      Object value = payload == null ? null : payload.get("text");
      if (value == null || value.toString().isEmpty()) {
        return null;
      }
    }
    if (run.terminalClaimed || run.outcome != null) {
      return null;
    }
    long seq;
    ReentrantLock stripe = stripe(run.runId);
    stripe.lock();
    try {
      if (run.terminalClaimed) {
        return null;
      }
      seq = run.seq.incrementAndGet();
      if (text) {
        run.context.markTextEmitted();
      }
    } finally {
      stripe.unlock();
    }
    RunEvent event = event(run, seq, type, payload);
    bus.publish(event);
    store.noteProgress(run.runId, seq, run.context.hasEmittedText());
    return event;
  }

  private RunEvent event(ActiveRun run, long seq, RunEventType type, Map<String, Object> payload) {
    return new RunEvent(
        RunIds.newEventId(),
        run.runId,
        run.sessionId,
        run.traceId,
        seq,
        type,
        clock.instant(),
        payload);
  }

  private Map<String, Object> acceptedPayload(ActiveRun run) {
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("entryPoint", run.entryPoint);
    payload.put("profileName", run.profileName);
    payload.put("status", RunStatus.ACCEPTED.name());
    payload.put("deadlineAt", run.deadline.toString());
    payload.put("parentRunId", run.parentRunId);
    return payload;
  }

  private static Map<String, Object> terminalPayload(RunRecord record) {
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("status", record.status().name());
    payload.put("terminalReason", record.terminalReason());
    payload.put("errorMessage", record.errorMessage());
    payload.put("partialOutputIncomplete", record.partialOutputIncomplete());
    payload.put("finishedAt", record.finishedAt() == null ? null : record.finishedAt().toString());
    return payload;
  }

  private String sanitize(String message) {
    if (message == null || message.isBlank()) {
      return null;
    }
    String text = sanitizer.sanitize(message).text();
    text = text.replaceAll("[\r\n]", "_");
    if (text.length() > ERROR_LIMIT) {
      return text.substring(0, ERROR_LIMIT);
    }
    return text;
  }

  private static String reasonOf(Throwable error) {
    Throwable current = error;
    while (current != null) {
      if (current instanceof com.sableos.core.prompt.BudgetExceededException) {
        // 019：必需输入超限属于可读失败，零次模型调用；终态原因固定为 CONTEXT_BUDGET_EXCEEDED。
        return com.sableos.core.prompt.BudgetExceededException.ERROR_CODE;
      }
      if (current instanceof ProviderFailureException) {
        return "PROVIDER_ERROR";
      }
      current = current.getCause();
    }
    return "INTERNAL_ERROR";
  }

  private static String messageOf(Throwable error) {
    if (error == null || error.getMessage() == null) {
      return "运行失败";
    }
    return error.getMessage();
  }

  private ActiveRun required(String runId) {
    ActiveRun run = active.get(runId);
    if (run == null) {
      throw missing(runId);
    }
    return run;
  }

  private IllegalArgumentException missing(String runId) {
    LOG.warn("运行不存在：runId={}", safe(runId));
    return new IllegalArgumentException("运行不存在");
  }

  private ReentrantLock stripe(String runId) {
    return stripes[Math.floorMod(runId.hashCode(), STRIPES)];
  }

  private static String safe(String value) {
    return value == null ? null : value.replaceAll("[\r\n]", "_");
  }

  /** 受理参数。时限为空时用协调器默认值，并在受理时固化。 */
  public record Request(
      String sessionId,
      String profileName,
      String entryPoint,
      RunMode mode,
      String ownerPrincipalId,
      String traceId,
      Duration timeout,
      String parentRunId) {}

  /** 取消结果。重复取消和已经终态都不再发第二条终态事件。 */
  public record CancelOutcome(RunRecord record, boolean cancelAccepted, boolean alreadyTerminal) {

    public static CancelOutcome already(RunRecord record) {
      return new CancelOutcome(record, false, true);
    }
  }

  /** 一次终态尝试。只有赢得条件更新的调用方 {@code transitioned=true}。 */
  public record TerminalResult(RunRecord record, boolean transitioned) {}

  private static final class ActiveRun {
    private final String runId;
    private final String sessionId;
    private final String parentRunId;
    private final String profileName;
    private final String entryPoint;
    private final String traceId;
    private final Instant deadline;
    private final CancellationToken token = new CancellationToken();
    private final RunContext context;
    private final AtomicLong seq = new AtomicLong();
    private final CountDownLatch done = new CountDownLatch(1);
    private volatile boolean acceptedPublished;
    private volatile boolean terminalClaimed;
    private volatile TerminalResult outcome;
    private volatile Thread worker;

    private ActiveRun(RunRecord record, RunCoordinator coordinator) {
      this.runId = record.runId();
      this.sessionId = record.sessionId();
      this.parentRunId = record.parentRunId();
      this.profileName = record.profileName();
      this.entryPoint = record.entryPoint();
      this.traceId = record.traceId();
      this.deadline = record.deadlineAt();
      this.context =
          new RunContext(
              runId,
              parentRunId,
              sessionId,
              entryPoint,
              record.mode(),
              deadline,
              token,
              (type, payload) ->
                  coordinator.emit(this, type, payload, type == RunEventType.TEXT_DELTA));
    }
  }
}
