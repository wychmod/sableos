package com.sableos.core.checkpoint;

import com.sableos.core.filechange.TaskWorkspaceContext;
import com.sableos.core.run.RunContext;
import com.sableos.core.run.RunCoordinator;
import com.sableos.core.run.RunStatus;
import com.sableos.core.run.RuntimeContextSnapshot;
import com.sableos.core.security.SensitiveDataSanitizer;
import com.sableos.core.session.Session;
import com.sableos.core.task.SessionTodoItem;
import com.sableos.core.task.SessionTodoStore;
import com.sableos.core.tool.ToolExecutionAttributes;
import com.sableos.core.tool.ToolGrant;
import com.sableos.core.tool.ToolResult;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 运行快照的写入编排（057 FR-001、FR-005、FR-006、FR-012、FR-014）。
 *
 * <p><b>主路径绝不等快照</b>：过程快照（任务开始 / 工具前 / 工具后）fire-and-forget 提交到专用虚拟线程执行器，异常只记日志。只有
 * 「进度是否保存成功」需要对外承诺的两种场景（终态、取消）才用 {@link Future#get} 带**有界超时**等一个确定结论——超时按「未保存」回报， 绝不伪装成功。
 *
 * <p><b>跨线程不靠继承</b>：提交前用 {@link RuntimeContextSnapshot#capture()} 抓六份上下文，工作线程 {@code
 * openInCurrentThread()} 安装并在 {@code finally} 恢复。不注册第二个 {@code TaskDecorator}，不用 {@code
 * InheritableThreadLocal}（AGENTS.md §5.2）。
 *
 * <p><b>已派发 / 已确认两本账都在内存里</b>：{@link #isConfirmed} 在每次工具派发前被调用，绝不能每次查库；收尾快照又必须把「已派发但从未 回填结果」的调用标
 * {@link ToolActionOutcome#UNKNOWN}（FR-012）。两本账按 {@code runId} 存放、终态时清除，恢复时由 {@link #loadConfirmed}
 * 从最新快照重建，上限 {@value #MAX_TRACKED_RUNS} 个运行（按访问序淘汰）。
 */
public final class RunCheckpointService {

  /** 内存里最多跟踪多少个未收尾运行的状态。 */
  static final int MAX_TRACKED_RUNS = 256;

  /** 终态 / 取消等待快照落库的有界超时：超过即按「未保存」回报，绝不让取消请求被磁盘拖住。 */
  static final long DURABLE_WAIT_TIMEOUT_MS = 500L;

  /** 版本冲突时重新取号并重建快照的次数；每次都会拿到新的 {@code nextVersion(runId)}。 */
  static final int MAX_SNAPSHOT_APPEND_ATTEMPTS = 3;

  /** 恢复交接标记里的「接手运行标识」键。 */
  static final String MARKER_RESUMED_BY = "resumedByRunId";

  /** 恢复交接标记里的「交接时刻」键。 */
  static final String MARKER_RESUMED_AT = "resumedAtEpochMs";

  private static final Logger LOG = LoggerFactory.getLogger(RunCheckpointService.class);

  private final RunCheckpointStore store;
  private final RunCheckpointCollector collector;
  private final SessionTodoStore todoStore;
  private final RunCoordinator coordinator;
  private final Clock clock;
  private final Executor executor;

  /** runId → 受理时注册的会话快照；工具边界与终态复用同一实例（其 messages 由 ReActLoop 就地追加）。 */
  private final Map<String, Session> sessions = boundedMap();

  /** runId → 会话标识；会话对象缺失时仍能按会话读待办与分类。 */
  private final Map<String, String> sessionIds = boundedMap();

  /** runId → 恢复交接标记（{@code resumedByRunId} / {@code resumedAtEpochMs}）。 */
  private final Map<String, Map<String, Object>> handoffMarkers = boundedMap();

  /** runId → 本次运行实际生效的工具授权；终态写入时即使运行上下文已关闭也按它落快照。 */
  private final Map<String, ToolGrant> runGrants = boundedMap();

  /**
   * runId → 已确认（已有结果）的调用状态（{@code toolCallId} → 动作状态）。
   *
   * <p>存整条状态而不是只存标识：收尾快照要求「已确认项也带工具名与副作用类别」，只留 id 会让恢复后看到一堆 {@code UNKNOWN}
   * 的空壳条目，判断不了「这次确认的到底是不是那个写文件的调用」。
   */
  private final Map<String, Map<String, ToolActionState>> confirmedCalls = boundedMap();

  /**
   * runId → 本次运行累计的已确认结果摘要。
   *
   * <p>过程快照只带「这一条新确认」，收尾快照必须给出「整段运行确认过什么」——否则最新一条快照里永远只剩最后一次调用的结果，恢复时看不到 前面已经完成的工作。累计值按 {@link
   * CheckpointPayload#MAX_CONFIRMED_RESULTS} 截断，与载荷上限同口径。
   */
  private final Map<String, List<CheckpointPayload.ConfirmedResult>> confirmedResults =
      boundedMap();

  /** runId → 已派发但尚无结果的调用状态（toolCallId → 动作状态）。收尾时全部改判 UNKNOWN。 */
  private final Map<String, Map<String, ToolActionState>> pendingCalls = boundedMap();

  /**
   * 生产装配。
   *
   * @param store 快照持久化；null 时 {@link #enabled()} 为 false，全部写入返回 false（轻量上下文零影响）
   * @param todoStore 会话待办读取口（可空）
   * @param coordinator 剩余预算与运行元信息读取口（可空）
   * @param sanitizer 脱敏器；null 时用空密钥集的默认实例
   * @param clock 时钟
   * @param executor 过程快照的异步执行器；null 时退化为同步执行（便于单测）
   */
  @edu.umd.cs.findbugs.annotations.SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：store / todoStore / coordinator 都是 Spring 注入的共享协作者，构造注入共享同一引用正是意图；"
              + "本类不返回它们，也不暴露其内部集合。撤销条件：新增暴露这些字段的 getter 或 public 字段。")
  public RunCheckpointService(
      RunCheckpointStore store,
      SessionTodoStore todoStore,
      RunCoordinator coordinator,
      SensitiveDataSanitizer sanitizer,
      Clock clock,
      Executor executor) {
    this.store = store;
    this.collector = new RunCheckpointCollector(sanitizer);
    this.todoStore = todoStore;
    this.coordinator = coordinator;
    this.clock = clock == null ? Clock.systemUTC() : clock;
    this.executor = executor;
  }

  /** 是否装配了持久化。 */
  public boolean enabled() {
    return store != null;
  }

  // ---------------------------------------------------------------- 写入入口

  /**
   * {@code TASK_START}：受理成功后写第一份快照。
   *
   * @param session 会话（取原任务摘要与消息数）
   * @param runId 运行标识
   * @param remainingActiveBudgetMs 剩余活跃预算（毫秒）
   */
  public void taskStarted(Session session, String runId, long remainingActiveBudgetMs) {
    taskStarted(runId, null, session, remainingActiveBudgetMs);
  }

  /**
   * {@code TASK_START}：受理成功后写第一份快照（同时登记会话归属）。
   *
   * <p>{@code sessionId} 单独给一个参数，是因为受理（{@code activate}）发生在 {@link RunContext} 打开之前，而那一刻只有运行行里的
   * 会话标识——快照若退化成拿 {@code runId} 当会话标识，「按会话列可恢复运行」就永远查不到这次运行的第一份也是唯一一份快照。
   *
   * @param runId 运行标识
   * @param sessionId 会话标识（可空：回落为登记的会话对象或当前上下文）
   * @param session 会话对象（可空）
   * @param remainingActiveBudgetMs 剩余活跃预算（毫秒）
   */
  public void taskStarted(
      String runId, String sessionId, Session session, long remainingActiveBudgetMs) {
    if (!enabled() || runId == null) {
      return;
    }
    if (sessionId != null && !sessionId.isBlank()) {
      sessionIds.put(runId, sessionId);
    }
    register(session, runId);
    submit(
        () ->
            writeSnapshot(
                runId,
                session,
                CheckpointKind.TASK_START,
                CheckpointStatus.RUNNING,
                null,
                List.of(),
                List.of(),
                List.of(),
                remainingActiveBudgetMs,
                null,
                null));
  }

  /**
   * {@code PRE_TOOL}：工具真正进入 {@code execute()} 之前写，并把调用登记为「已派发、结果未知」。
   *
   * @param session 会话
   * @param runId 运行标识
   * @param toolCallId 调用标识
   * @param toolName 工具名
   * @param argumentsJson 模型给出的原始参数（内部最小化，不落原文）
   * @param attributes 工具执行属性（决定副作用类别）
   */
  public void preTool(
      Session session,
      String runId,
      String toolCallId,
      String toolName,
      String argumentsJson,
      ToolExecutionAttributes attributes) {
    if (!enabled() || runId == null || toolCallId == null) {
      return;
    }
    CheckpointPayload.PendingToolCall pending =
        collector.pendingCall(toolCallId, toolName, argumentsJson);
    ToolActionState action =
        RunCheckpointCollector.toolAction(
            toolCallId, toolName, attributes, ToolActionOutcome.UNKNOWN);
    rememberPending(runId, action);
    submit(
        () ->
            writeSnapshot(
                runId,
                session,
                CheckpointKind.PRE_TOOL,
                CheckpointStatus.RUNNING,
                null,
                List.of(pending),
                List.of(),
                List.of(action),
                remainingBudget(runId),
                null,
                null));
  }

  /**
   * {@code POST_TOOL_RESULT}：工具结果写回会话之后写，并把调用从「待定」移入「已确认」。
   *
   * @param session 会话（历史里已经包含本次结果）
   * @param runId 运行标识
   * @param toolCallId 调用标识
   * @param toolName 工具名
   * @param result 工具结果
   * @param attributes 工具执行属性
   */
  public void postToolResult(
      Session session,
      String runId,
      String toolCallId,
      String toolName,
      ToolResult result,
      ToolExecutionAttributes attributes) {
    if (!enabled() || runId == null || toolCallId == null) {
      return;
    }
    CheckpointPayload.ConfirmedResult confirmed =
        collector.confirmedResult(toolCallId, toolName, result);
    ToolActionState action =
        RunCheckpointCollector.toolAction(
            toolCallId, toolName, attributes, ToolActionOutcome.CONFIRMED);
    moveToConfirmed(runId, toolCallId, confirmed, action);
    submit(
        () ->
            writeSnapshot(
                runId,
                session,
                CheckpointKind.POST_TOOL_RESULT,
                CheckpointStatus.RUNNING,
                null,
                List.of(),
                accumulatedConfirmed(runId, confirmed),
                List.of(action),
                remainingBudget(runId),
                null,
                null));
  }

  /**
   * {@code PRE_TOOL} 的简化重载：会话从 {@link #register} 取（工具边界用，拿不到入口层对象）。
   *
   * @param runId 运行标识
   * @param toolCallId 调用标识
   * @param toolName 工具名
   * @param argumentsJson 原始参数（内部最小化）
   * @param attributes 工具执行属性
   */
  public void preTool(
      String runId,
      String toolCallId,
      String toolName,
      String argumentsJson,
      ToolExecutionAttributes attributes) {
    preTool(currentSession(runId), runId, toolCallId, toolName, argumentsJson, attributes);
  }

  /**
   * {@code POST_TOOL_RESULT} 的简化重载：会话从 {@link #register} 取。
   *
   * @param runId 运行标识
   * @param toolCallId 调用标识
   * @param toolName 工具名
   * @param result 工具结果
   * @param attributes 工具执行属性
   */
  public void postToolResult(
      String runId,
      String toolCallId,
      String toolName,
      ToolResult result,
      ToolExecutionAttributes attributes) {
    postToolResult(currentSession(runId), runId, toolCallId, toolName, result, attributes);
  }

  /**
   * 收尾快照的简化重载：会话从 {@link #register} 取。
   *
   * @param runId 运行标识
   * @param kind {@code TERMINAL} 或 {@code CANCEL}
   * @param phase 收尾阶段
   * @return 是否确认落库
   */
  public boolean finish(String runId, CheckpointKind kind, CheckpointTerminalPhase phase) {
    return finish(currentSession(runId), runId, kind, phase);
  }

  /** 读取登记过的会话快照；未登记时从当前 {@link RunContext} 判断是否同一运行并返回 null。 */
  private Session currentSession(String runId) {
    return runId == null ? null : sessions.get(runId);
  }

  /**
   * 收尾快照的**有条件等待**写入（{@code TERMINAL} 或 {@code CANCEL}）。
   *
   * <p>返回值就是「进度是否保存成功」的答案：{@code true} 表示已确认落库，{@code false} 表示失败、超时或未装配。调用方据此分两路提示
   * （FR-014）——绝不因为写不进去就谎报成功。
   *
   * <p>收尾快照把「已派发但从未回填结果」的调用全部标 {@link ToolActionOutcome#UNKNOWN}（FR-012）：进程没等到返回值的写 / 通知 / 脚本
   * 可能已经生效，恢复前必须核对。
   *
   * @param session 会话
   * @param runId 运行标识
   * @param kind {@link CheckpointKind#TERMINAL} 或 {@link CheckpointKind#CANCEL}
   * @param phase 收尾阶段
   * @return 是否确认落库
   */
  public boolean finish(
      Session session, String runId, CheckpointKind kind, CheckpointTerminalPhase phase) {
    if (!enabled() || runId == null) {
      return false;
    }
    if (kind == null || !kind.isTerminalKind()) {
      throw new IllegalArgumentException("只允许写入 TERMINAL / CANCEL 收尾快照");
    }
    CheckpointTerminalPhase resolved = phase == null ? CheckpointTerminalPhase.COMPLETED : phase;
    if (latestStatus(runId) == CheckpointStatus.COMPLETE) {
      // 并发的第二条终态竞争或重复取消：保持既有结论，不再写第二条。
      LOG.debug("已存在终态快照，跳过重复收尾写入：runId={}", safe(runId));
      release(runId);
      return true;
    }
    List<ToolActionState> unresolved = unresolvedActions(runId);
    boolean written =
        awaitWrite(
            () ->
                writeSnapshot(
                    runId,
                    session,
                    kind,
                    CheckpointStatus.COMPLETE,
                    resolved,
                    List.of(),
                    accumulatedConfirmed(runId, null),
                    unresolved,
                    remainingBudget(runId),
                    unresolved,
                    null));
    if (written) {
      release(runId);
    }
    return written;
  }

  /**
   * 记录「原运行已被另一次运行接手恢复」。
   *
   * <p>写在原运行的快照链上一条 {@code COMPLETE} 收尾快照：此后任何 {@code --resume} 同一标识都会被判定为「已有确定结论」而拒绝。
   * 没有这一步，同一个中断任务能被恢复两次，写入就会发生两次（FR-008 的边界）。
   *
   * @param originalRunId 被中断的原运行
   * @param resumingRunId 接手恢复的新运行
   * @return 是否认领成功；只有最新 COMPLETE 快照属于本次调用才为 true。交接快照写入失败且没有 COMPLETE 时保留内存认领，恢复仍继续
   */
  public boolean markResumed(String originalRunId, String resumingRunId) {
    if (!enabled() || originalRunId == null) {
      return false;
    }
    // 状态读取可能走数据库，必须在任何锁之外完成，避免锁住虚拟线程的载体线程。
    if (latestStatus(originalRunId) == CheckpointStatus.COMPLETE) {
      return false;
    }
    Map<String, Object> marker = new LinkedHashMap<>();
    marker.put(MARKER_RESUMED_BY, resumingRunId);
    marker.put(MARKER_RESUMED_AT, clock.millis());
    Map<String, Object> markerCopy = Map.copyOf(marker);
    // 认领必须在写快照之前原子完成：两个恢复都在 plan() 之后到达这里时，只能有一个拿到原运行。
    if (handoffMarkers.putIfAbsent(originalRunId, markerCopy) != null) {
      return false;
    }
    String claimCheckpointId = CheckpointIds.newCheckpointId();
    boolean written =
        awaitWrite(
            () ->
                writeSnapshot(
                    originalRunId,
                    sessions.get(originalRunId),
                    CheckpointKind.TERMINAL,
                    CheckpointStatus.COMPLETE,
                    CheckpointTerminalPhase.FAILED,
                    List.of(),
                    accumulatedConfirmed(originalRunId, null),
                    unresolvedActions(originalRunId),
                    remainingBudget(originalRunId),
                    unresolvedActions(originalRunId),
                    null,
                    claimCheckpointId));
    RunCheckpoint latest = latestSnapshot(originalRunId);
    if (latest != null && latest.status() == CheckpointStatus.COMPLETE) {
      if (claimCheckpointId.equals(latest.checkpointId())) {
        return true;
      }
      handoffMarkers.remove(originalRunId, markerCopy);
      LOG.warn("恢复交接快照已由另一 COMPLETE 占先，本次认领失败：runId={}", safe(originalRunId));
      return false;
    }
    if (!written) {
      LOG.warn("恢复交接快照未确认落库（内存认领仍生效，阻止本进程内重复恢复）：runId={}", safe(originalRunId));
    }
    // 没有可持久化的 COMPLETE 时保留既有口径：写失败仍继续恢复，同时本进程内不能再被第二次恢复。
    return true;
  }

  /** 原运行的恢复交接记录（只读，供诊断与 058 判别）。 */
  public Optional<String> resumedBy(String runId) {
    Map<String, Object> marker = runId == null ? null : handoffMarkers.get(runId);
    if (marker == null || !(marker.get(MARKER_RESUMED_BY) instanceof String resumingRunId)) {
      return Optional.empty();
    }
    return Optional.of(resumingRunId);
  }

  // ---------------------------------------------------------------- 读取入口

  /**
   * 某调用是否已有确定结果（恢复前的重放拦截，FR-008 的可测兜底）。
   *
   * @param runId 运行标识
   * @param toolCallId 调用标识
   * @return 已确认返回 true
   */
  public boolean isConfirmed(String runId, String toolCallId) {
    if (runId == null || toolCallId == null) {
      return false;
    }
    Map<String, ToolActionState> known = confirmedCalls.get(runId);
    if (known != null && known.containsKey(toolCallId)) {
      return true;
    }
    return loadConfirmed(runId).contains(toolCallId);
  }

  /**
   * 把原运行的已确认进度继承给接手恢复的新运行（FR-008 的必要一步）。
   *
   * <p><b>为什么必须显式继承</b>：恢复会用**新 runId** 受理运行（原运行可能已是终态，不能复用它的行），而 {@code ToolExecutor}
   * 的重放拦截是按「当前运行」查已确认集合的。不继承的话，新运行的集合是空的，模型重复请求同一个已完成的写入就会真的再执行一次—— 正是验收要求「写入恰好一次」要防的事。
   *
   * @param resumedRunId 新运行标识
   * @param originalRunId 被恢复的原运行标识
   * @return 继承到的已确认调用数
   */
  public int inheritProgress(String resumedRunId, String originalRunId) {
    if (!enabled() || resumedRunId == null || originalRunId == null) {
      return 0;
    }
    Set<String> confirmed = loadConfirmed(originalRunId);
    if (confirmed.isEmpty()) {
      return 0;
    }
    Map<String, ToolActionState> originalStates = confirmedCalls.get(originalRunId);
    synchronized (confirmedCalls) {
      Map<String, ToolActionState> existing = confirmedCalls.get(resumedRunId);
      Map<String, ToolActionState> next =
          existing == null ? new LinkedHashMap<>() : new LinkedHashMap<>(existing);
      if (originalStates != null) {
        next.putAll(originalStates);
      }
      confirmedCalls.put(resumedRunId, Collections.unmodifiableMap(next));
      confirmedCalls.remove(originalRunId);
    }
    List<CheckpointPayload.ConfirmedResult> originalResults = confirmedResults.get(originalRunId);
    if (originalResults != null) {
      synchronized (confirmedResults) {
        confirmedResults.put(resumedRunId, List.copyOf(originalResults));
        confirmedResults.remove(originalRunId);
      }
    }
    return confirmed.size();
  }

  /**
   * 从最新快照重建「已确认调用」集合并装入内存缓存（恢复路径调用）。
   *
   * @param runId 运行标识
   * @return 已确认调用标识集合（不可变）
   */
  public Set<String> loadConfirmed(String runId) {
    if (!enabled() || runId == null) {
      return Set.of();
    }
    RunCheckpoint latest;
    try {
      latest = store.findLatestByRunId(runId).orElse(null);
    } catch (RuntimeException failure) {
      LOG.warn("读取最新快照失败（按无快照处理）：runId={}", safe(runId));
      return Set.of();
    }
    Set<String> ids = RunCheckpointCollector.confirmedCallIds(latest);
    if (!ids.isEmpty()) {
      Map<String, ToolActionState> states = new LinkedHashMap<>();
      CheckpointPayload payload =
          latest == null ? null : CheckpointPayloadCodec.decode(latest.payloadJson());
      if (payload != null) {
        for (ToolActionState action : payload.toolActions()) {
          if (action.outcome() == ToolActionOutcome.CONFIRMED) {
            states.put(action.toolCallId(), action);
          }
        }
      }
      for (String id : ids) {
        states.putIfAbsent(
            id,
            new ToolActionState(
                id, null, ToolActionSideEffect.UNKNOWN, ToolActionOutcome.CONFIRMED));
      }
      synchronized (confirmedCalls) {
        confirmedCalls.put(runId, Collections.unmodifiableMap(states));
      }
    }
    return ids;
  }

  /**
   * 读取最新快照。
   *
   * @param runId 运行标识
   * @return 最新快照
   */
  public Optional<RunCheckpoint> latest(String runId) {
    if (!enabled()) {
      return Optional.empty();
    }
    return store.findLatestByRunId(runId);
  }

  /**
   * 列出某会话下所有运行的最新快照并按状态分类，按快照时间倒序。
   *
   * @param sessionId 会话标识
   * @return 可恢复运行视图
   */
  public List<ResumableRun> listResumable(String sessionId) {
    if (!enabled() || sessionId == null) {
      return List.of();
    }
    List<RunCheckpoint> latest = store.findLatestBySessionId(sessionId);
    List<ResumableRun> rows = new ArrayList<>(latest.size());
    for (RunCheckpoint checkpoint : latest) {
      CheckpointPayload payload = CheckpointPayloadCodec.decode(checkpoint.payloadJson());
      ResumeState state = ResumeState.of(checkpoint);
      if (checkpoint.status() != CheckpointStatus.COMPLETE && payload == null) {
        state = ResumeState.INVALID;
      }
      rows.add(
          new ResumableRun(
              checkpoint.runId(),
              checkpoint.sessionId(),
              profileNameOf(checkpoint.runId()),
              checkpoint.version(),
              checkpoint.kind(),
              state,
              describeTask(payload),
              payload == null ? 0 : payload.callsNeedingVerification().size(),
              checkpoint.createdAt(),
              runStatusOf(checkpoint.runId())));
    }
    return List.copyOf(rows);
  }

  /** 待核对项的人类可读描述（供只读端点与 058 展示）。 */
  public List<String> pendingVerification(String runId) {
    return latest(runId)
        .map(
            checkpoint ->
                CheckpointPayloadCodec.pendingVerificationItems(
                    CheckpointPayloadCodec.decode(checkpoint.payloadJson())))
        .orElse(List.of());
  }

  /**
   * 释放某运行的内存跟踪（终态后由调用方清理；{@link #finish} 也会清理）。
   *
   * @param runId 运行标识
   */
  public void release(String runId) {
    if (runId == null) {
      return;
    }
    confirmedCalls.remove(runId);
    confirmedResults.remove(runId);
    pendingCalls.remove(runId);
    runGrants.remove(runId);
    sessions.remove(runId);
    sessionIds.remove(runId);
  }

  /**
   * 登记某运行当前的会话快照。
   *
   * <p>工具边界（{@code ToolExecutor}）与终态路径拿不到入口层的 {@code Session} 对象，但都需要「当前历史」来写快照。登记一次即可，之后 {@link
   * #preTool} / {@link #postToolResult} / {@link #preTool(String, String, String, String, String,
   * com.sableos.core.tool.ToolExecutionAttributes)} 的简化重载都读这一份。
   *
   * @param session 会话快照（可空：空时按会话标识查待办、历史按空处理）
   * @param runId 运行标识
   */
  public void register(Session session, String runId) {
    if (runId == null) {
      return;
    }
    if (session != null) {
      sessions.put(runId, session);
      sessionIds.put(runId, session.id());
    }
  }

  // ---------------------------------------------------------------- 内部

  private boolean writeSnapshot(
      String runId,
      Session session,
      CheckpointKind kind,
      CheckpointStatus status,
      CheckpointTerminalPhase phase,
      List<CheckpointPayload.PendingToolCall> pending,
      List<CheckpointPayload.ConfirmedResult> confirmed,
      List<ToolActionState> actions,
      long remainingBudgetMs,
      List<ToolActionState> mergedActions,
      Set<String> previouslyConfirmed) {
    return writeSnapshot(
        runId,
        session,
        kind,
        status,
        phase,
        pending,
        confirmed,
        actions,
        remainingBudgetMs,
        mergedActions,
        previouslyConfirmed,
        null);
  }

  /**
   * @param claimCheckpointId 恢复认领预分配的快照标识；非 null 时，其他 COMPLETE 不能被当作本次写入成功
   */
  private boolean writeSnapshot(
      String runId,
      Session session,
      CheckpointKind kind,
      CheckpointStatus status,
      CheckpointTerminalPhase phase,
      List<CheckpointPayload.PendingToolCall> pending,
      List<CheckpointPayload.ConfirmedResult> confirmed,
      List<ToolActionState> actions,
      long remainingBudgetMs,
      List<ToolActionState> mergedActions,
      Set<String> previouslyConfirmed,
      String claimCheckpointId) {
    List<ToolActionState> effective =
        mergedActions != null ? mergedActions : mergeActions(runId, actions, previouslyConfirmed);
    CheckpointPayload payload =
        collector.collect(
            session,
            readTodos(session, runId),
            pending,
            confirmed,
            effective,
            remainingBudgetMs,
            TaskWorkspaceContext.current(),
            null,
            ConfigFingerprint.of(com.sableos.core.profile.ProfileContext.current()),
            snapshotGrant(runId));
    String checkpointId =
        claimCheckpointId == null ? CheckpointIds.newCheckpointId() : claimCheckpointId;
    String sessionId = sessionIdOf(session, runId);
    java.time.Instant createdAt = clock.instant();
    for (int attempt = 1; attempt <= MAX_SNAPSHOT_APPEND_ATTEMPTS; attempt++) {
      long version = store.nextVersion(runId);
      RunCheckpoint checkpoint =
          new RunCheckpoint(
              checkpointId,
              runId,
              sessionId,
              version,
              kind,
              status,
              phase,
              CheckpointPayloadCodec.encode(payload),
              createdAt);
      if (store.append(checkpoint)) {
        return true;
      }
      if (status == CheckpointStatus.COMPLETE && latestStatus(runId) == CheckpointStatus.COMPLETE) {
        // 并发的另一条终态已经赢下唯一 COMPLETE：本次收尾无需再写，且不能把「已有最终快照」报成未保存。
        return claimCheckpointId == null;
      }
      LOG.debug(
          "快照未写入（版本冲突或已有终态），准备重新取号：runId={} version={} attempt={}", safe(runId), version, attempt);
    }
    return false;
  }

  /** 本次运行实际生效的授权：优先同 runId 的运行上下文，其次记住的值，最后按当前 Profile 派生。 */
  private ToolGrant snapshotGrant(String runId) {
    RunContext context = RunContext.current();
    if (context != null && runId.equals(context.runId()) && context.toolGrant() != null) {
      ToolGrant grant = context.toolGrant();
      runGrants.put(runId, grant);
      return grant;
    }
    RunContext runContext = coordinator == null ? null : coordinator.contextOrNull(runId);
    if (runContext != null && runContext.toolGrant() != null) {
      ToolGrant grant = runContext.toolGrant();
      runGrants.put(runId, grant);
      return grant;
    }
    ToolGrant remembered = runGrants.get(runId);
    if (remembered != null) {
      return remembered;
    }
    com.sableos.core.profile.Profile profile = com.sableos.core.profile.ProfileContext.current();
    if (profile == null) {
      return null;
    }
    ToolGrant effective = ToolGrant.fromProfile(profile);
    runGrants.put(runId, effective);
    return effective;
  }

  /**
   * 过程快照的动作列表：本次新增动作 + 内存里仍然「已派发未回填」的旧调用（保持 UNKNOWN）。
   *
   * <p>过程快照不需要完整历史（恢复只读最新一条），但必须让「刷新后的最新快照」仍能看到尚未确认的调用，否则中途重启会丢掉「哪些调用在外」这一 事实。
   */
  private List<ToolActionState> mergeActions(
      String runId, List<ToolActionState> actions, Set<String> previouslyConfirmed) {
    Map<String, ToolActionState> merged = new LinkedHashMap<>();
    Map<String, ToolActionState> alreadyConfirmed = confirmedCalls.get(runId);
    if (alreadyConfirmed != null) {
      for (ToolActionState state : alreadyConfirmed.values()) {
        merged.put(state.toolCallId(), state);
      }
    }
    Map<String, ToolActionState> pending = pendingCalls.get(runId);
    if (pending != null) {
      for (ToolActionState state : pending.values()) {
        merged.put(state.toolCallId(), state);
      }
    }
    if (previouslyConfirmed != null) {
      for (String id : previouslyConfirmed) {
        merged.putIfAbsent(
            id,
            new ToolActionState(
                id, null, ToolActionSideEffect.UNKNOWN, ToolActionOutcome.CONFIRMED));
      }
    }
    if (actions != null) {
      for (ToolActionState action : actions) {
        merged.put(action.toolCallId(), action);
      }
    }
    return List.copyOf(merged.values());
  }

  /** 收尾快照的动作列表：已确认的（CONFIRMED）+ 仍然待定的（UNKNOWN），完整不裁剪。 */
  private List<ToolActionState> unresolvedActions(String runId) {
    Map<String, ToolActionState> merged = new LinkedHashMap<>();
    Map<String, ToolActionState> confirmed = confirmedCalls.get(runId);
    if (confirmed != null) {
      for (ToolActionState state : confirmed.values()) {
        merged.put(state.toolCallId(), state);
      }
    }
    Map<String, ToolActionState> pending = pendingCalls.get(runId);
    if (pending != null) {
      for (ToolActionState state : pending.values()) {
        // 已派发但从未回填：无论声明过什么副作用，结论都只能是 UNKNOWN（FR-012）。
        merged.put(
            state.toolCallId(),
            new ToolActionState(
                state.toolCallId(),
                state.toolName(),
                state.sideEffect(),
                ToolActionOutcome.UNKNOWN));
      }
    }
    return List.copyOf(merged.values());
  }

  private void rememberPending(String runId, ToolActionState action) {
    synchronized (pendingCalls) {
      Map<String, ToolActionState> existing = pendingCalls.get(runId);
      Map<String, ToolActionState> next =
          existing == null ? new LinkedHashMap<>() : new LinkedHashMap<>(existing);
      next.put(action.toolCallId(), action);
      pendingCalls.put(runId, Collections.unmodifiableMap(next));
    }
  }

  private void moveToConfirmed(
      String runId,
      String toolCallId,
      CheckpointPayload.ConfirmedResult confirmed,
      ToolActionState action) {
    synchronized (pendingCalls) {
      Map<String, ToolActionState> existing = pendingCalls.get(runId);
      if (existing != null && existing.containsKey(toolCallId)) {
        Map<String, ToolActionState> next = new LinkedHashMap<>(existing);
        next.remove(toolCallId);
        if (next.isEmpty()) {
          pendingCalls.remove(runId);
        } else {
          pendingCalls.put(runId, Collections.unmodifiableMap(next));
        }
      }
    }
    synchronized (confirmedCalls) {
      Map<String, ToolActionState> existing = confirmedCalls.get(runId);
      Map<String, ToolActionState> next =
          existing == null ? new LinkedHashMap<>() : new LinkedHashMap<>(existing);
      next.put(
          toolCallId,
          action == null
              ? new ToolActionState(
                  toolCallId, null, ToolActionSideEffect.UNKNOWN, ToolActionOutcome.CONFIRMED)
              : action);
      confirmedCalls.put(runId, Collections.unmodifiableMap(next));
    }
    if (confirmed != null) {
      synchronized (confirmedResults) {
        List<CheckpointPayload.ConfirmedResult> existing = confirmedResults.get(runId);
        List<CheckpointPayload.ConfirmedResult> next =
            existing == null ? new ArrayList<>() : new ArrayList<>(existing);
        next.removeIf(row -> row.toolCallId().equals(confirmed.toolCallId()));
        next.add(confirmed);
        confirmedResults.put(runId, List.copyOf(trimConfirmed(next)));
      }
    }
  }

  /** 累计列表 + 本条（幂等：同 toolCallId 只留最新一条），并按载荷上限裁剪。 */
  private List<CheckpointPayload.ConfirmedResult> accumulatedConfirmed(
      String runId, CheckpointPayload.ConfirmedResult latest) {
    List<CheckpointPayload.ConfirmedResult> existing = confirmedResults.get(runId);
    List<CheckpointPayload.ConfirmedResult> next =
        existing == null ? new ArrayList<>() : new ArrayList<>(existing);
    if (latest != null) {
      next.removeIf(row -> row.toolCallId().equals(latest.toolCallId()));
      next.add(latest);
    }
    return List.copyOf(trimConfirmed(next));
  }

  private static List<CheckpointPayload.ConfirmedResult> trimConfirmed(
      List<CheckpointPayload.ConfirmedResult> rows) {
    if (rows.size() <= CheckpointPayload.MAX_CONFIRMED_RESULTS) {
      return rows;
    }
    return rows.subList(rows.size() - CheckpointPayload.MAX_CONFIRMED_RESULTS, rows.size());
  }

  private void submit(Runnable task) {
    if (executor == null) {
      runIsolated(task, RuntimeContextSnapshot.capture());
      return;
    }
    RuntimeContextSnapshot snapshot = RuntimeContextSnapshot.capture();
    try {
      executor.execute(() -> runIsolated(task, snapshot));
    } catch (RejectedExecutionException rejected) {
      LOG.warn("快照执行器已饱和，本次过程快照丢弃（不改变运行结果）");
    }
  }

  private boolean awaitWrite(java.util.function.BooleanSupplier writer) {
    RuntimeContextSnapshot snapshot = RuntimeContextSnapshot.capture();
    if (executor == null) {
      return runForResult(writer, snapshot);
    }
    Future<Boolean> future;
    try {
      future = CompletableFuture.supplyAsync(() -> runForResult(writer, snapshot), executor);
    } catch (RejectedExecutionException rejected) {
      LOG.warn("快照执行器已饱和，收尾快照未写入");
      return false;
    }
    try {
      return Boolean.TRUE.equals(future.get(DURABLE_WAIT_TIMEOUT_MS, TimeUnit.MILLISECONDS));
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      return false;
    } catch (ExecutionException | TimeoutException failure) {
      LOG.warn("收尾快照写入未确认（按未保存回报）：reason={}", safe(reasonOf(failure)));
      future.cancel(true);
      return false;
    } catch (RuntimeException failure) {
      LOG.warn("收尾快照写入异常（按未保存回报）：reason={}", safe(reasonOf(failure)));
      return false;
    }
  }

  private static void runIsolated(Runnable task, RuntimeContextSnapshot snapshot) {
    try (RuntimeContextSnapshot.Scope ignored = snapshot.openInCurrentThread()) {
      task.run();
    } catch (RuntimeException failure) {
      LOG.warn("快照写入失败（不改变运行结果）：reason={}", safe(reasonOf(failure)));
    }
  }

  private static boolean runForResult(
      java.util.function.BooleanSupplier writer, RuntimeContextSnapshot snapshot) {
    try (RuntimeContextSnapshot.Scope ignored = snapshot.openInCurrentThread()) {
      return writer.getAsBoolean();
    } catch (RuntimeException failure) {
      LOG.warn("快照写入失败（不改变运行结果）：reason={}", safe(reasonOf(failure)));
      return false;
    }
  }

  private List<SessionTodoItem> readTodos(Session session, String runId) {
    String sessionId = session != null ? session.id() : sessionIds.get(runId);
    if (todoStore == null || sessionId == null) {
      return List.of();
    }
    try {
      return todoStore.get(sessionId);
    } catch (RuntimeException failure) {
      LOG.debug("快照读取待办失败（按空处理）：sessionId={}", safe(sessionId));
      return List.of();
    }
  }

  private long remainingBudget(String runId) {
    if (coordinator == null) {
      return 0L;
    }
    try {
      return coordinator.remainingActiveBudgetMs(runId);
    } catch (RuntimeException failure) {
      return 0L;
    }
  }

  private CheckpointStatus latestStatus(String runId) {
    RunCheckpoint latest = latestSnapshot(runId);
    return latest == null ? null : latest.status();
  }

  private RunCheckpoint latestSnapshot(String runId) {
    try {
      return store.findLatestByRunId(runId).orElse(null);
    } catch (RuntimeException failure) {
      return null;
    }
  }

  private String sessionIdOf(Session session, String runId) {
    if (session != null && session.id() != null) {
      return session.id();
    }
    String registered = sessionIds.get(runId);
    if (registered != null) {
      return registered;
    }
    RunContext context = RunContext.current();
    if (context != null && context.sessionId() != null) {
      return context.sessionId();
    }
    // 重启后取消 / 收尾一条孤儿运行时，内存登记已经没了，只剩运行行可信。
    String fromRecord = recordSessionId(runId);
    return fromRecord == null ? runId : fromRecord;
  }

  private String recordSessionId(String runId) {
    if (coordinator == null) {
      return null;
    }
    try {
      return coordinator.find(runId).map(record -> record.sessionId()).orElse(null);
    } catch (RuntimeException failure) {
      return null;
    }
  }

  private String profileNameOf(String runId) {
    if (coordinator == null) {
      return null;
    }
    try {
      return coordinator.find(runId).map(record -> record.profileName()).orElse(null);
    } catch (RuntimeException failure) {
      return null;
    }
  }

  private String runStatusOf(String runId) {
    if (coordinator == null) {
      return null;
    }
    try {
      return coordinator.find(runId).map(record -> record.status().name()).orElse(null);
    } catch (RuntimeException failure) {
      return null;
    }
  }

  private static String describeTask(CheckpointPayload payload) {
    if (payload == null || payload.originalTask() == null) {
      return null;
    }
    return payload.originalTask().preview();
  }

  private static <V> Map<String, V> boundedMap() {
    return Collections.synchronizedMap(
        new LinkedHashMap<String, V>(16, 0.75f, false) {
          @Override
          protected boolean removeEldestEntry(Map.Entry<String, V> eldest) {
            return size() > MAX_TRACKED_RUNS;
          }
        });
  }

  private static String reasonOf(Throwable failure) {
    if (failure == null) {
      return "unknown";
    }
    Throwable cause = failure.getCause() == null ? failure : failure.getCause();
    return cause.getClass().getSimpleName();
  }

  private static String safe(String value) {
    return value == null ? null : value.replaceAll("[\r\n]", "_");
  }

  /** 收尾阶段推导的便捷入口（供协调器直接调用）。 */
  public static CheckpointTerminalPhase phaseOf(RunStatus status) {
    return CheckpointTerminalPhase.fromRunStatus(status);
  }
}
