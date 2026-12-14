package com.sableos.core.run;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.core.hook.LifecycleHookEngine;
import com.sableos.core.interaction.InteractionPolicy;
import com.sableos.core.interaction.SuspendedRunState;
import com.sableos.core.provider.ProviderFailureException;
import com.sableos.core.recovery.ProviderRecoveryAbortException;
import com.sableos.core.security.SensitiveDataSanitizer;
import com.sableos.core.tool.ToolGrant;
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

  /** 030：试跑入口名，服务端固定，客户端不可覆盖。 */
  public static final String PREFLIGHT_ENTRY_POINT = "web_preflight";

  /** 030：试跑最长执行预算；与现有 018 默认预算取较小值。 */
  public static final Duration PREFLIGHT_MAX_TIMEOUT = Duration.ofSeconds(60);

  private static final int STRIPES = 64;
  private static final int ERROR_LIMIT = 512;
  private static final Logger LOG = LoggerFactory.getLogger(RunCoordinator.class);
  private static final ObjectMapper SUSPENSION_MAPPER =
      new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

  private final RunStore store;
  private final RunEventBus bus;
  private final Clock clock;
  private final Duration defaultTimeout;
  private final SensitiveDataSanitizer sanitizer;
  private final LifecycleHookEngine lifecycleHookEngine;
  private final ConcurrentMap<String, ActiveRun> active = new ConcurrentHashMap<>();
  private final ReentrantLock[] stripes = new ReentrantLock[STRIPES];
  private final Thread watchdog;
  private volatile boolean open = true;
  private volatile InteractionPolicy configuredPolicy = InteractionPolicy.defaults();

  /** 035：唯一 RUN_TERMINAL 负载里附带的运行摘要；null 表示未装配（如轻量单测），此时负载不带 summary。 */
  private volatile RunSummaryReader summaryReader;

  /**
   * 057：运行快照写入口；null 表示未装配（轻量单测 / 只跑循环的切片），此时断点续执行整体不生效。
   *
   * <p>用 {@code Object} 而非 {@code RunCheckpointService} 字段类型会丢方法；这里直接依赖 core 内的同包外类（同在 {@code
   * com.sableos.core}），不引入模块环。
   */
  private volatile com.sableos.core.checkpoint.RunCheckpointService checkpointService;

  /** 057：快照采集所需的会话快照；按 runId 记住受理时的那一份，终态 / 取消时复用。 */
  private final ConcurrentMap<String, com.sableos.core.session.Session> checkpointSessions =
      new ConcurrentHashMap<>();

  public RunCoordinator(
      RunStore store,
      RunEventBus bus,
      Clock clock,
      Duration defaultTimeout,
      SensitiveDataSanitizer sanitizer,
      boolean startWatchdog) {
    this(store, bus, clock, defaultTimeout, sanitizer, startWatchdog, null);
  }

  /**
   * 029 装配：在 018 单终态协调器上增加 RUN_END Hook 分发。
   *
   * @param lifecycleHookEngine 生命周期 Hook 引擎；null 时保持 018 既有语义完全不变
   */
  public RunCoordinator(
      RunStore store,
      RunEventBus bus,
      Clock clock,
      Duration defaultTimeout,
      SensitiveDataSanitizer sanitizer,
      boolean startWatchdog,
      LifecycleHookEngine lifecycleHookEngine) {
    this.store = Objects.requireNonNull(store, "store 不能为空");
    this.bus = Objects.requireNonNull(bus, "bus 不能为空");
    this.clock = clock == null ? Clock.systemUTC() : clock;
    this.defaultTimeout = defaultTimeout == null ? DEFAULT_TIMEOUT : defaultTimeout;
    this.sanitizer =
        sanitizer == null ? new SensitiveDataSanitizer(java.util.List.of()) : sanitizer;
    this.lifecycleHookEngine = lifecycleHookEngine;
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
                        sweepExpiredRuns();
                      } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        return;
                      } catch (RuntimeException failure) {
                        // 单次巡检失败绝不能让全局截止时间线程退出：否则之后所有运行都不再自动超时。
                        LOG.warn("运行截止时间巡检失败（继续下一轮）：error={}", sanitize(failure.getMessage()));
                      }
                    }
                  });
    } else {
      this.watchdog = null;
    }
  }

  public Clock clock() {
    return clock;
  }

  /** 本进程的默认运行预算；030 试跑据此取与 60 秒中的较小值。 */
  public Duration defaultTimeout() {
    return defaultTimeout;
  }

  /**
   * 035：安装运行摘要读取口，让唯一 {@code RUN_TERMINAL} 负载自带五项计数，消费方无需再查审计接口。
   *
   * <p>{@code RunCoordinator} 在 core，摘要读取口也在 core（{@link RunSummaryReader}），因此不越过依赖方向； 未安装时终端负载不含
   * {@code summary} 键，行为与 034 及以前一致。
   *
   * @param reader 按 runId 汇总的执行器；null 时清除
   */
  public void installRunSummaryReader(RunSummaryReader reader) {
    this.summaryReader = reader;
  }

  /**
   * 057：安装运行快照写入口。
   *
   * <p>未安装时断点续执行整体不生效（受理、终态、取消都不写快照），018 / 022 的既有语义逐项不变——轻量单测与只跑循环的切片因此零改动。
   *
   * @param service 快照服务；null 时清除
   */
  @edu.umd.cs.findbugs.annotations.SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：service 是装配根注入的共享协作者，安装共享同一引用正是意图；本类不返回它，也不暴露其内部集合。" + "撤销条件：新增暴露该字段的 getter。")
  public void installCheckpointService(com.sableos.core.checkpoint.RunCheckpointService service) {
    this.checkpointService = service;
    this.checkpointSessions.clear();
  }

  /**
   * 057：登记本次运行应写快照的会话快照。
   *
   * <p>必须由入口层在受理后调用：{@code RunCoordinator} 只持有 {@code RunRecord}，拿不到 {@code Session} 的历史；而快照需要「消息数
   * / 原任务 / 待办」这些只有会话才有的东西。未登记时快照照写，只是会话相关字段为空。
   *
   * @param runId 运行标识
   * @param session 会话快照（可为 null，等价于不登记）
   */
  public void bindCheckpointSession(String runId, com.sableos.core.session.Session session) {
    if (runId == null || session == null) {
      return;
    }
    checkpointSessions.put(runId, session);
    if (checkpointService != null) {
      checkpointService.register(session, runId);
    }
  }

  /** 057：当前运行的剩余活跃预算；未装配时返回 0（快照按 0 记录，恢复侧不会把它当满额）。 */
  private long checkpointBudget(String runId) {
    return remainingActiveBudgetMs(runId);
  }

  /** 057：写过程快照；任何异常都不得改变运行结果。 */
  private void checkpointTaskStarted(String runId) {
    com.sableos.core.checkpoint.RunCheckpointService service = checkpointService;
    if (service == null) {
      return;
    }
    try {
      ActiveRun run = active.get(runId);
      service.taskStarted(
          runId,
          run == null ? null : run.sessionId,
          checkpointSessions.get(runId),
          checkpointBudget(runId));
    } catch (RuntimeException failure) {
      LOG.warn("任务开始快照写入失败（不改变运行结果）：runId={}", safe(runId));
    }
  }

  /**
   * 057：终态 / 取消快照。
   *
   * <p>返回 {@code Boolean} 而不是 {@code boolean} 是刻意的：{@code null} 表示「本次部署根本没装配快照服务」，与 {@code
   * false}（装配了但没写成功）语义不同——取消路径要据此区分「不适用」与「进度未保存」，把它们混成一个 false 会让 用户看到一句不存在的失败提示。
   */
  @edu.umd.cs.findbugs.annotations.SuppressFBWarnings(
      value = "NP_BOOLEAN_RETURN_NULL",
      justification =
          "三态语义（未装配 / 已保存 / 未保存）是调用方区分「不适用」与「失败」的唯一依据；"
              + "改成 boolean 会把「没装快照」误报成「进度没存下来」。撤销条件：调用方改用一个显式的三值枚举。")
  private Boolean checkpointTerminal(
      String runId, com.sableos.core.checkpoint.CheckpointKind kind, RunStatus status) {
    com.sableos.core.checkpoint.RunCheckpointService service = checkpointService;
    if (service == null) {
      return null;
    }
    try {
      return service.finish(
          checkpointSessions.get(runId),
          runId,
          kind,
          com.sableos.core.checkpoint.CheckpointTerminalPhase.fromRunStatus(status));
    } catch (RuntimeException failure) {
      LOG.warn("收尾快照写入失败（按未保存回报）：runId={}", safe(runId));
      return Boolean.FALSE;
    }
  }

  /**
   * 安装进程级交互策略。Web 受理未显式带策略、以及重启后重新装入等待运行时都用它，避免回落成与配置无关的默认清单。
   *
   * @param policy 由 {@code sableos.interaction.*} 绑定的策略；null 时保持当前值
   */
  public void usePolicy(InteractionPolicy policy) {
    if (policy != null) {
      this.configuredPolicy = policy;
    }
  }

  /** 受理一次运行并落库，此时还不发事件，方便流式端点先挂上订阅者。 */
  public String accept(Request request) {
    return accept(request, null);
  }

  /**
   * 受理一次运行并落库。
   *
   * <p>023：{@code explicitRunId} 非空时使用调用方给定的运行标识（委派工单需要先确定 {@code child_run_id} 再落工单行，
   * 以便幂等冲突时零子运行、零额外执行）。为空时按既有规则生成。
   */
  public String accept(Request request, String explicitRunId) {
    return accept(request, explicitRunId, null);
  }

  /**
   * 受理一次运行，并在激活（含 TASK_START 快照）前设置本次运行的工具授权。
   *
   * <p>058：授权必须随运行上下文一起就绪，不能让第一份快照读到调用方线程的 RunContext 或回落到 Profile 全量。
   *
   * @param request 受理参数
   * @param explicitRunId 调用方给定的运行标识；空时生成
   * @param toolGrant 本次运行实际生效的授权；null 表示沿用既有回落规则
   * @return 运行标识
   */
  public String accept(Request request, String explicitRunId, ToolGrant toolGrant) {
    PreparedRun prepared = prepare(request, explicitRunId);
    if (toolGrant != null) {
      prepared.run.context.toolGrant(toolGrant);
    }
    activate(prepared);
    return prepared.runId();
  }

  /**
   * 只落运行行并构建内存句柄，不登记活跃表。
   *
   * <p>030：受理事务把会话、018 接受行与 V18 扩展行放在同一事务时，必须在提交成功后才能登记活跃运行，否则回滚会留下永远可被 watchdog
   * 扫到、却查不到持久化行的空运行。调用方拿到结果后应在提交边界调用 {@link #activate(PreparedRun)}。
   */
  public PreparedRun prepare(Request request, String explicitRunId) {
    Objects.requireNonNull(request, "request 不能为空");
    store
        .findWaitingBySessionId(request.sessionId())
        .ifPresent(
            waiting -> {
              throw new com.sableos.core.interaction.SessionBusyException(
                  request.sessionId(), waiting.runId(), waiting.waitingRequestId());
            });
    Instant acceptedAt = clock.instant();
    Duration timeout = request.timeout() == null ? defaultTimeout : request.timeout();
    String runId =
        (explicitRunId == null || explicitRunId.isBlank()) ? RunIds.newRunId() : explicitRunId;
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
            acceptedAt,
            null,
            null);
    store.insert(record);
    ActiveRun run = new ActiveRun(record, this);
    run.token.onCancel(
        () -> {
          Thread worker = run.worker;
          if (worker != null) {
            worker.interrupt();
          }
        });
    run.context.interactiveEnabled(request.interactive());
    run.context.waitTimeout(request.waitTimeout());
    run.context.interactionPolicy(
        request.interactionPolicy() == null ? configuredPolicy : request.interactionPolicy());
    return new PreparedRun(record, run);
  }

  /**
   * 登记已经持久化成功的运行为活跃运行。
   *
   * <p>只应在运行行提交成功后调用；重复登记同一句柄无副作用。
   */
  public void activate(PreparedRun prepared) {
    Objects.requireNonNull(prepared, "prepared 不能为空");
    ActiveRun existing = active.putIfAbsent(prepared.record.runId(), prepared.run);
    if (existing != null && existing != prepared.run) {
      throw new IllegalStateException("运行已经激活：" + prepared.record.runId());
    }
    // 057：受理成功后立即写 TASK_START（fire-and-forget，主路径不等磁盘）。
    checkpointTaskStarted(prepared.record.runId());
  }

  /**
   * 022：把运行从 RUNNING 切到 WAITING_INPUT，暂停活动预算并发布 RUN_WAITING。挂起后工作线程应立即退出并释放会话锁。
   *
   * @param payload RUN_WAITING 事件负载（由交互服务构造，已脱敏）
   * @return 状态条件更新是否成功
   */
  public boolean markWaiting(
      String runId, String requestId, String suspendedStateJson, Map<String, Object> payload) {
    ActiveRun run = active.get(runId);
    if (run == null) {
      return store.markWaiting(runId, requestId, suspendedStateJson, 1, clock.instant());
    }
    Instant now = clock.instant();
    long seq;
    ReentrantLock stripe = stripe(runId);
    stripe.lock();
    try {
      if (run.terminalClaimed || run.outcome != null || run.waiting) {
        return false;
      }
      pauseActiveBudget(run, now);
      run.waiting = true;
      run.waitingRequestId = requestId;
      seq = run.seq.incrementAndGet();
    } finally {
      stripe.unlock();
    }
    boolean updated = store.markWaiting(runId, requestId, suspendedStateJson, seq, now);
    if (updated) {
      bus.publish(event(run, seq, RunEventType.RUN_WAITING, payload));
      LOG.info("运行等待交互：runId={} requestId={}", safe(runId), safe(requestId));
    }
    return updated;
  }

  /**
   * 022：答复/审批后从 WAITING_INPUT 恢复 RUNNING，按剩余活动预算刷新本段截止时间并发布 RUN_RESUMED。
   *
   * @param payload RUN_RESUMED 事件负载
   * @return 状态条件更新是否成功
   */
  public boolean resumeFromWaiting(String runId, String requestId, Map<String, Object> payload) {
    ActiveRun run = active.get(runId);
    Instant now = clock.instant();
    if (run == null) {
      return resumeDetached(runId, requestId, payload, now);
    }
    long seq;
    long elapsed;
    Instant nextDeadline;
    ReentrantLock stripe = stripe(runId);
    stripe.lock();
    try {
      if (run.terminalClaimed || run.outcome != null || !run.waiting) {
        return false;
      }
      if (requestId != null && !requestId.equals(run.waitingRequestId)) {
        return false;
      }
      run.waiting = false;
      run.waitingRequestId = null;
      elapsed = run.activeElapsedMs;
      if (run.childPaused) {
        // 023：子运行仍在执行，父运行预算保持暂停：内存不重启活动段、不刷新截止时间（仍为 MAX），
        // 落库截止时间按剩余预算给一个真实值，避免把 Instant.MAX 写进时间戳列。
        run.segmentStartedAt = null;
        run.context.segmentStartedAtEpochMs(0L);
        nextDeadline = now.plus(remainingBudget(run));
      } else {
        run.segmentStartedAt = now;
        nextDeadline = now.plus(remainingBudget(run));
        run.deadline = nextDeadline;
        run.context.deadlineAt(nextDeadline);
        run.context.segmentStartedAtEpochMs(now.toEpochMilli());
      }
      run.context.activeElapsedMs(elapsed);
      seq = run.seq.incrementAndGet();
    } finally {
      stripe.unlock();
    }
    boolean updated = store.resumeFromWaiting(runId, requestId, nextDeadline, now);
    if (updated) {
      store.noteProgress(runId, seq, run.context.hasEmittedText());
      long remaining = Math.max(1L, nextDeadline.toEpochMilli() - now.toEpochMilli());
      bus.publish(
          event(
              run,
              seq,
              RunEventType.RUN_RESUMED,
              resumePayload(payload, elapsed, remaining, nextDeadline)));
      LOG.info("运行恢复：runId={} requestId={}", safe(runId), safe(requestId));
    }
    return updated;
  }

  /** 重启后内存里没有活动运行：按挂起快照的剩余预算恢复，而不是重新给满默认 60 秒。 */
  private boolean resumeDetached(
      String runId, String requestId, Map<String, Object> payload, Instant now) {
    RunRecord existing = store.findById(runId).orElse(null);
    if (existing == null) {
      return false;
    }
    BudgetSnapshot budget = readBudget(existing.suspendedStateJson());
    long remaining = Math.max(1L, budget.budgetMs() - budget.elapsedMs());
    Instant deadline = now.plusMillis(remaining);
    if (!store.resumeFromWaiting(runId, requestId, deadline, now)) {
      return false;
    }
    RunRecord refreshed = store.findById(runId).orElse(existing);
    ActiveRun restored = new ActiveRun(refreshed, this);
    restored.activeBudgetMs = budget.budgetMs();
    restored.activeElapsedMs = budget.elapsedMs();
    restored.segmentStartedAt = now;
    restored.deadline = deadline;
    restored.context.deadlineAt(deadline);
    restored.context.activeBudgetMs(budget.budgetMs());
    restored.context.activeElapsedMs(budget.elapsedMs());
    restored.context.segmentStartedAtEpochMs(now.toEpochMilli());
    restored.context.interactiveEnabled(true);
    restored.context.interactionPolicy(configuredPolicy);
    active.put(runId, restored);
    long seq = restored.seq.incrementAndGet();
    store.noteProgress(runId, seq, restored.context.hasEmittedText());
    bus.publish(
        event(
            restored,
            seq,
            RunEventType.RUN_RESUMED,
            resumePayload(payload, budget.elapsedMs(), remaining, deadline)));
    LOG.info("运行恢复：runId={} requestId={}", safe(runId), safe(requestId));
    return true;
  }

  /** 022：暴露累计活跃执行时长（不含等待期）。 */
  public long activeElapsedMs(String runId) {
    ActiveRun run = active.get(runId);
    if (run != null) {
      return run.activeElapsedMs;
    }
    return 0L;
  }

  /** 022：运行是否正在等待人工输入。 */
  public boolean isWaiting(String runId) {
    ActiveRun run = active.get(runId);
    return run != null && run.waiting;
  }

  /**
   * 023：同步委派期间暂停父运行的活跃预算计时（父线程正阻塞等待子运行，活跃时间只在共享预算上计一次）。
   *
   * @return 是否成功暂停（运行不存在、已终态或已在等待时返回 false）
   */
  public boolean pauseForChild(String runId) {
    ActiveRun run = active.get(runId);
    if (run == null) {
      return false;
    }
    Instant now = clock.instant();
    ReentrantLock stripe = stripe(runId);
    stripe.lock();
    try {
      if (run.terminalClaimed || run.outcome != null || run.waiting || run.childPaused) {
        return false;
      }
      pauseActiveBudget(run, now);
      run.childPaused = true;
    } finally {
      stripe.unlock();
    }
    return true;
  }

  /**
   * 023：子运行结束后把子运行消耗的活跃时间并入父预算并重启父活动段（不重置剩余预算）。
   *
   * @param childActiveMs 子运行累计活跃耗时（不含 022 等人期）
   * @return 是否成功恢复
   */
  public boolean resumeFromChild(String runId, long childActiveMs) {
    ActiveRun run = active.get(runId);
    if (run == null) {
      return false;
    }
    Instant now = clock.instant();
    ReentrantLock stripe = stripe(runId);
    stripe.lock();
    try {
      if (run.terminalClaimed || run.outcome != null || !run.childPaused) {
        return false;
      }
      run.childPaused = false;
      if (childActiveMs > 0L) {
        run.activeElapsedMs += childActiveMs;
        run.context.activeElapsedMs(run.activeElapsedMs);
      }
      if (run.waiting) {
        // 子运行仍在等人工输入：父运行保持等待，预算继续暂停。
        return true;
      }
      run.segmentStartedAt = now;
      run.context.segmentStartedAtEpochMs(now.toEpochMilli());
      Instant next = now.plus(remainingBudget(run));
      run.deadline = next;
      run.context.deadlineAt(next);
    } finally {
      stripe.unlock();
    }
    return true;
  }

  /** 023：当前运行的剩余活跃预算（毫秒），供同步子运行共享同一预算。 */
  public long remainingActiveBudgetMs(String runId) {
    ActiveRun run = active.get(runId);
    if (run == null) {
      return defaultTimeout.toMillis();
    }
    long budget = run.activeBudgetMs == 0L ? DEFAULT_TIMEOUT.toMillis() : run.activeBudgetMs;
    return Math.max(1L, budget - run.activeElapsedMs);
  }

  /**
   * 022：查询会话是否已有 WAITING_INPUT 运行。先看活跃表，再回落持久层（覆盖重启后尚未恢复的内存缺位）。
   *
   * @param sessionId 会话标识
   * @return 等待中的运行摘要
   */
  public Optional<WaitingRun> waitingForSession(String sessionId) {
    for (ActiveRun run : active.values()) {
      if (run.waiting && sessionId.equals(run.sessionId)) {
        return Optional.of(new WaitingRun(run.runId, run.sessionId, run.waitingRequestId));
      }
    }
    return store
        .findWaitingBySessionId(sessionId)
        .map(
            record ->
                new WaitingRun(record.runId(), record.sessionId(), record.waitingRequestId()));
  }

  /** 022：等待运行摘要（供忙碌检查与 409 响应）。 */
  public record WaitingRun(String runId, String sessionId, String requestId) {}

  private static void pauseActiveBudget(ActiveRun run, Instant now) {
    if (run.segmentStartedAt != null) {
      long segment = Math.max(0L, now.toEpochMilli() - run.segmentStartedAt.toEpochMilli());
      run.activeElapsedMs += segment;
      run.context.activeElapsedMs(run.activeElapsedMs);
    }
    run.segmentStartedAt = null;
    run.context.segmentStartedAtEpochMs(0L);
    run.deadline = Instant.MAX;
  }

  private static Duration remainingBudget(ActiveRun run) {
    long remainingMs =
        (run.activeBudgetMs == 0L ? DEFAULT_TIMEOUT.toMillis() : run.activeBudgetMs)
            - run.activeElapsedMs;
    return Duration.ofMillis(Math.max(1L, remainingMs));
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

  /** 当前活跃运行的上下文；不存在时返回 null（供快照等旁路读取，不改变既有 {@link #context(String)} 的强校验）。 */
  public RunContext contextOrNull(String runId) {
    ActiveRun run = runId == null ? null : active.get(runId);
    return run == null ? null : run.context;
  }

  /**
   * 022：重启后把持久层的 WAITING_INPUT 运行重新装回活跃表，让恢复路径能拿到同一 RunContext。
   *
   * @param record 持久化运行记录
   */
  public void ensureActive(RunRecord record) {
    if (record == null) {
      return;
    }
    active.computeIfAbsent(
        record.runId(),
        id -> {
          ActiveRun run = new ActiveRun(record, this);
          BudgetSnapshot budget = readBudget(record.suspendedStateJson());
          if (record.suspendedStateJson() != null && !record.suspendedStateJson().isBlank()) {
            run.activeBudgetMs = budget.budgetMs();
            run.activeElapsedMs = budget.elapsedMs();
            run.context.activeBudgetMs(budget.budgetMs());
            run.context.activeElapsedMs(budget.elapsedMs());
          }
          if (record.waitingRequestId() != null || record.status() == RunStatus.WAITING_INPUT) {
            run.waiting = true;
            run.waitingRequestId = record.waitingRequestId();
            run.segmentStartedAt = null;
            run.context.segmentStartedAtEpochMs(0L);
            run.deadline = Instant.MAX;
            run.context.deadlineAt(Instant.MAX);
            run.context.interactiveEnabled(true);
            run.context.interactionPolicy(configuredPolicy);
          }
          return run;
        });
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

  /**
   * 完成一次运行，终态原因固定为自然收尾。
   *
   * @param runId 运行标识
   * @return 终态记录
   */
  public RunRecord complete(String runId) {
    return complete(runId, RunStopReason.NATURAL);
  }

  /**
   * 035：按结构化停止原因完成一次运行。
   *
   * <p>只改「正常收尾」的 {@code terminalReason}：{@link RunStopReason#NATURAL} 仍是既有的 {@code COMPLETED} 字符串，
   * {@link RunStopReason#MAX_ITERATIONS} 写成可辨识的 {@code MAX_ITERATIONS}。取消 / 超时 / 失败各自走 {@link
   * #cancel} / {@link #timeout} / {@link #fail}，本方法不参与（FR-003）。终态写入点仍只有 {@code finish} 一处，{@code
   * RUN_TERMINAL} 的唯一性 由同一条件 CAS 保证（FR-004）。
   *
   * @param runId 运行标识
   * @param stopReason 停止原因；null 按 {@link RunStopReason#NATURAL} 处理
   * @return 终态记录
   */
  public RunRecord complete(String runId, RunStopReason stopReason) {
    return complete(runId, stopReason, null);
  }

  /**
   * 035 US3：按停止原因完成一次运行，并携带诊断明细。
   *
   * <p>{@link RunStopReason#REPEATED_FAILURE} 需要在终态回查「是哪一次工具调用触发的、失败内容是什么」（FR-010）， 而 {@code
   * terminal_reason} 只有 {@code VARCHAR(64)}，放不下调用 ID 与摘要，故明细走既有的 {@code errorMessage}
   * 列（与失败路径共用同一列，写入前同样脱敏 + CRLF 净化 + 截断）。自然收尾与轮数上限的明细为 null，列保持既有语义。
   *
   * @param runId 运行标识
   * @param stopReason 停止原因；null 按 {@link RunStopReason#NATURAL} 处理
   * @param detail 终态诊断明细（仅 {@link RunStopReason#REPEATED_FAILURE} 需要）；其余原因传 null，避免把「成功收尾」写成带错误 的样子
   * @return 终态记录
   */
  public RunRecord complete(String runId, RunStopReason stopReason, String detail) {
    RunStopReason reason = stopReason == null ? RunStopReason.NATURAL : stopReason;
    String carried = reason.carriesDetail() ? detail : null;
    return finish(runId, RunStatus.COMPLETED, reason.terminalReason(), carried).record();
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
      // 057：先发取消信号——ReActLoop 的下一次 checkpoint 会抛 RunCancelledException 停止派发新工具（FR-011）。
      run.token.cancel(CancellationToken.Cause.USER_CANCELLED);
    }
    TerminalResult result = finish(runId, RunStatus.CANCELLED, "USER_CANCELLED", null);
    if (!result.transitioned() || result.record().status() != RunStatus.CANCELLED) {
      return CancelOutcome.already(result.record());
    }
    // 057 FR-014：进度是否保存成功必须如实回报，不能因为「任务已取消」就假装快照也写好了。
    Boolean saved =
        checkpointTerminal(
            runId, com.sableos.core.checkpoint.CheckpointKind.CANCEL, RunStatus.CANCELLED);
    return new CancelOutcome(result.record(), true, false, saved);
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

  /** 把已经越过截止时间的活跃运行收敛成超时。等待中的运行不计时。测试推进时钟后调用。 */
  public void sweepExpiredRuns() {
    Instant now = clock.instant();
    for (ActiveRun run : active.values()) {
      if (run.outcome == null && !run.waiting && !run.childPaused && !now.isBefore(run.deadline)) {
        try {
          timeout(run.runId);
        } catch (RuntimeException failure) {
          // 单个运行的行缺失不能阻断同一轮里其它到期运行的收敛。
          LOG.warn(
              "到期运行收敛失败（继续检查其它运行）：runId={} error={}",
              safe(run.runId),
              sanitize(failure.getMessage()));
        }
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
        terminalPayload(record, summaryOf(record.runId())));
  }

  /** 035：读取摘要；读取失败不影响终态发布，摘要退化为 null。 */
  private RunSummary summaryOf(String runId) {
    RunSummaryReader reader = summaryReader;
    if (reader == null) {
      return null;
    }
    try {
      return reader.readByRunId(runId);
    } catch (RuntimeException unavailable) {
      LOG.warn("运行摘要读取失败（终态照常发布）：runId={}", safe(runId));
      return null;
    }
  }

  @Override
  public void close() {
    open = false;
    if (watchdog != null) {
      watchdog.interrupt();
    }
  }

  /**
   * 没有活跃句柄时的终态迁移（重启后的对账 / 外部取消）。
   *
   * <p>与活跃路径共用同一套条件更新语义，只是没有内存句柄可计数与广播。057 在这里补一份收尾快照——否则重启后被外部收尾的运行会 「有过程快照、没有结论」，下次恢复判定会误以为它仍可尝试。
   */
  private TerminalResult finishDetached(
      String runId, RunStatus status, String reason, String error) {
    RunRecord existing = store.findById(runId).orElse(null);
    if (existing == null) {
      // 没有任何持久化行可迁移：只记安全日志并返回「未迁移」，绝不把异常抛给 watchdog。
      LOG.warn("运行行缺失，终态未迁移：runId={} status={}", safe(runId), safe(status.name()));
      return new TerminalResult(null, false);
    }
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
    if (won && status != RunStatus.CANCELLED) {
      // 057：重启后由对账 / 外部取消触发的终态同样留一份收尾快照（已有 COMPLETE 时存储层会拒绝第二条）。
      checkpointTerminal(runId, com.sableos.core.checkpoint.CheckpointKind.TERMINAL, status);
    }
    return new TerminalResult(store.findById(runId).orElse(existing), won);
  }

  private TerminalResult finish(String runId, RunStatus status, String reason, String error) {
    ActiveRun run = active.get(runId);
    if (run == null) {
      return finishDetached(runId, status, reason, error);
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
      return awaitTerminal(runId, run);
    }
    TerminalResult result;
    RunRecord runEndRecord = null;
    RunEvent runEndEvent = null;
    try {
      boolean won =
          store.transitionToTerminal(
              runId, status, reason, sanitize(error), partial, seq, clock.instant());
      RunRecord record = store.findById(runId).orElse(null);
      if (record == null) {
        // 行在终态写入后仍不可见（例如受理事务回滚前的残留活跃句柄）：返回「未迁移」的内存终态，
        // 释放等待者并让 watchdog 继续处理后续运行，绝不 orElseThrow 杀死巡检线程。
        LOG.warn("运行行在终态写入后不可见，终态未迁移：runId={} status={}", safe(runId), safe(status.name()));
        record =
            terminalRecord(run.acceptedRecord, status, reason, sanitize(error), clock.instant());
        won = false;
      }
      if (won) {
        RunEvent terminal =
            event(run, seq, RunEventType.RUN_TERMINAL, terminalPayload(record, summaryOf(runId)));
        bus.publish(terminal);
        LOG.info(
            "运行终态：runId={} status={} reason={}", safe(runId), safe(status.name()), safe(reason));
        // 029：仅在赢得唯一终态 CAS 并发布唯一 RUN_TERMINAL 后触发一次；Hook 失败不改变终态。
        runEndRecord = record;
        runEndEvent = terminal;
        // 057：取消除外——取消路径在 cancel() 里单独写 CANCEL 快照，避免同一次取消写两份收尾。
        if (status != RunStatus.CANCELLED) {
          checkpointTerminal(runId, com.sableos.core.checkpoint.CheckpointKind.TERMINAL, status);
        }
      }
      result = new TerminalResult(record, won);
      run.outcome = result;
    } finally {
      run.done.countDown();
      active.remove(runId, run);
      checkpointSessions.remove(runId);
    }
    // RUN_END 分发放在释放终态等待者之后：后置 Hook 有自身超时窗口，绝不能让 watchdog 或并发终态竞争方被拖住。
    if (runEndRecord != null) {
      dispatchRunEnd(runEndRecord, runEndEvent);
    }
    return result;
  }

  /** 非 owner 等待已有终态；等待被中断或 owner 异常退出时回退到已持久化视图，绝不解引用空 outcome。 */
  private TerminalResult awaitTerminal(String runId, ActiveRun run) {
    boolean completed = await(run);
    TerminalResult outcome = run.outcome;
    if (completed && outcome != null) {
      return new TerminalResult(outcome.record(), false);
    }
    // 终态仍由 owner 的唯一 CAS 迁移，取消 / 超时信号不会丢失。
    return new TerminalResult(store.findById(runId).orElse(null), false);
  }

  private static boolean await(ActiveRun run) {
    try {
      run.done.await();
      return true;
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      return false;
    }
  }

  /** 029：RUN_END Hook 只在唯一终态已发布后触发一次；任何异常只记日志，绝不改写运行终态。 */
  private void dispatchRunEnd(RunRecord record, RunEvent terminalEvent) {
    if (lifecycleHookEngine == null) {
      return;
    }
    try {
      lifecycleHookEngine.dispatchRunEnd(
          new LifecycleHookEngine.RunEndHookRequest(
              terminalEvent.eventId(), record, terminalEvent));
    } catch (Throwable failure) {
      LOG.warn(
          "RUN_END Hook 分发失败（不改变终态）：runId={} error={}",
          safe(record.runId()),
          safe(failure.getMessage()));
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
    if (type != RunEventType.TOOL_OUTPUT) {
      // 045：TOOL_OUTPUT 是行级高频事件，每条都 UPDATE 一次 runs.last_seq 会把 10k 行命令变成 10k 次写库。
      // last_seq 只服务「重连 / 重启后判断是否有部分输出」，紧随其后的 TOOL_FINISHED 会把它一次性追上，
      // 因此这里跳过进度回写；其余事件类型的口径不变。
      store.noteProgress(run.runId, seq, run.context.hasEmittedText());
    }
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

  private static Map<String, Object> terminalPayload(RunRecord record, RunSummary summary) {
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("status", record.status().name());
    payload.put("terminalReason", record.terminalReason());
    payload.put("errorMessage", record.errorMessage());
    payload.put("partialOutputIncomplete", record.partialOutputIncomplete());
    payload.put("finishedAt", record.finishedAt() == null ? null : record.finishedAt().toString());
    if (summary != null) {
      // 035：摘要只增不改既有 5 个键，消费方按需读取。
      payload.put("summary", summary);
    }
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

  static final String REASON_INTERNAL_ERROR = "INTERNAL_ERROR";

  private static String reasonOf(Throwable error) {
    Throwable current = error;
    while (current != null) {
      if (current instanceof UnattendedInteractionException) {
        // 033：无人值守 ask_user / 审批是终态信号，绝不能被折叠成 INTERNAL_ERROR。
        return UnattendedInteractionException.REASON_CODE;
      }
      if (current instanceof com.sableos.core.provider.ModelCapabilityViolationException) {
        // 020：能力门禁拒绝是可诊断的稳定终态原因。
        return com.sableos.core.run.SingleRunError.MODEL_CAPABILITY_VIOLATION;
      }
      if (current instanceof com.sableos.core.prompt.BudgetExceededException) {
        // 019：必需输入超限属于可读失败，零次模型调用；终态原因固定为 CONTEXT_BUDGET_EXCEEDED。
        return com.sableos.core.prompt.BudgetExceededException.ERROR_CODE;
      }
      if (current instanceof com.sableos.core.context.ContextRuleFileTooLargeException) {
        // 046：规则文件超限同样零次模型调用，终态原因固定为 CONTEXT_RULE_FILE_TOO_LARGE。
        return com.sableos.core.context.ContextRuleFileTooLargeException.ERROR_CODE;
      }
      if (current instanceof ProviderRecoveryAbortException recoveryAbort) {
        // 032：恢复明确中止时沿用标准化原因码，便于重启后按终态原因对账。
        return recoveryAbort.reasonCode().name();
      }
      if (current instanceof ProviderFailureException) {
        return "PROVIDER_ERROR";
      }
      current = current.getCause();
    }
    return REASON_INTERNAL_ERROR;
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

  private BudgetSnapshot readBudget(String suspendedStateJson) {
    long fallback = defaultTimeout.toMillis();
    if (suspendedStateJson == null || suspendedStateJson.isBlank()) {
      return new BudgetSnapshot(fallback, 0L);
    }
    try {
      SuspendedRunState state =
          SUSPENSION_MAPPER.readValue(suspendedStateJson, SuspendedRunState.class);
      long budget = state.activeBudgetMs() > 0L ? state.activeBudgetMs() : fallback;
      long elapsed = Math.max(0L, Math.min(state.activeElapsedMs(), budget));
      return new BudgetSnapshot(budget, elapsed);
    } catch (JsonProcessingException ignored) {
      return new BudgetSnapshot(fallback, 0L);
    }
  }

  private static Map<String, Object> resumePayload(
      Map<String, Object> payload, long elapsedMs, long remainingMs, Instant deadline) {
    Map<String, Object> enriched = new LinkedHashMap<>();
    if (payload != null) {
      enriched.putAll(payload);
    }
    enriched.put("activeElapsedMs", elapsedMs);
    enriched.put("remainingActiveBudgetMs", remainingMs);
    enriched.put("segmentDeadlineAt", deadline.toString());
    return enriched;
  }

  private record BudgetSnapshot(long budgetMs, long elapsedMs) {}

  private static long budgetSpan(RunRecord record, RunCoordinator coordinator) {
    if (record.deadlineAt() == null || record.acceptedAt() == null) {
      return coordinator.defaultTimeout.toMillis();
    }
    try {
      long span = record.deadlineAt().toEpochMilli() - record.acceptedAt().toEpochMilli();
      return Math.max(1L, span);
    } catch (ArithmeticException | java.time.DateTimeException ex) {
      return coordinator.defaultTimeout.toMillis();
    }
  }

  /** 运行行已不可见时，用受理时固化的数据构造只存在于内存的终态视图。 */
  private static RunRecord terminalRecord(
      RunRecord base, RunStatus status, String reason, String error, Instant finishedAt) {
    if (base == null) {
      return null;
    }
    return new RunRecord(
        base.runId(),
        base.sessionId(),
        base.parentRunId(),
        base.profileName(),
        base.entryPoint(),
        base.mode(),
        base.ownerPrincipalId(),
        base.traceId(),
        status,
        reason,
        error,
        base.partialOutputIncomplete(),
        Math.max(base.lastSeq(), 1),
        base.acceptedAt(),
        base.startedAt(),
        base.deadlineAt(),
        finishedAt,
        finishedAt,
        base.waitingRequestId(),
        base.suspendedStateJson());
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
      String parentRunId,
      boolean interactive,
      Duration waitTimeout,
      com.sableos.core.interaction.InteractionPolicy interactionPolicy) {

    /** 018 既有构造兼容：默认非交互。 */
    public Request(
        String sessionId,
        String profileName,
        String entryPoint,
        RunMode mode,
        String ownerPrincipalId,
        String traceId,
        Duration timeout,
        String parentRunId) {
      this(
          sessionId,
          profileName,
          entryPoint,
          mode,
          ownerPrincipalId,
          traceId,
          timeout,
          parentRunId,
          false,
          null,
          null);
    }
  }

  /** 取消结果。重复取消和已经终态都不再发第二条终态事件。 */
  public record CancelOutcome(
      RunRecord record, boolean cancelAccepted, boolean alreadyTerminal, Boolean progressSaved) {

    /** 018 既有构造兼容（未装配快照服务时进度状态为未知）。 */
    public CancelOutcome(RunRecord record, boolean cancelAccepted, boolean alreadyTerminal) {
      this(record, cancelAccepted, alreadyTerminal, null);
    }

    public static CancelOutcome already(RunRecord record) {
      return new CancelOutcome(record, false, true, null);
    }
  }

  /** 一次终态尝试。只有赢得条件更新的调用方 {@code transitioned=true}。 */
  public record TerminalResult(RunRecord record, boolean transitioned) {}

  /**
   * 已落库但尚未登记活跃表的运行句柄（030 受理事务）。
   *
   * <p>对外只暴露运行标识与记录；活跃句柄由协调器在提交成功后自行登记。
   */
  public static final class PreparedRun {

    private final RunRecord record;
    private final ActiveRun run;

    private PreparedRun(RunRecord record, ActiveRun run) {
      this.record = record;
      this.run = run;
    }

    public String runId() {
      return record.runId();
    }

    public RunRecord record() {
      return record;
    }
  }

  private static final class ActiveRun {
    private final RunRecord acceptedRecord;
    private final String runId;
    private final String sessionId;
    private final String parentRunId;
    private final String profileName;
    private final String entryPoint;
    private final String traceId;
    private volatile Instant deadline;
    private long activeBudgetMs;
    private volatile long activeElapsedMs;
    private volatile Instant segmentStartedAt;
    private volatile boolean waiting;
    private volatile boolean childPaused;
    private volatile String waitingRequestId;
    private final CancellationToken token = new CancellationToken();
    private final RunContext context;
    private final AtomicLong seq = new AtomicLong();
    private final CountDownLatch done = new CountDownLatch(1);
    private volatile boolean acceptedPublished;
    private volatile boolean terminalClaimed;
    private volatile TerminalResult outcome;
    private volatile Thread worker;

    private ActiveRun(RunRecord record, RunCoordinator coordinator) {
      this.acceptedRecord = record;
      this.runId = record.runId();
      this.sessionId = record.sessionId();
      this.parentRunId = record.parentRunId();
      this.profileName = record.profileName();
      this.entryPoint = record.entryPoint();
      this.traceId = record.traceId();
      this.deadline = record.deadlineAt();
      this.activeBudgetMs = budgetSpan(record, coordinator);
      this.segmentStartedAt = record.acceptedAt();
      this.seq.set(record.lastSeq());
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
      this.context.activeBudgetMs(activeBudgetMs);
      if (record.acceptedAt() != null) {
        this.context.segmentStartedAtEpochMs(record.acceptedAt().toEpochMilli());
      }
    }
  }
}
