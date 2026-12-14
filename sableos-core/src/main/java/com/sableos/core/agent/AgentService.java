package com.sableos.core.agent;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.core.interaction.ExecutionOutcome;
import com.sableos.core.interaction.ExecutionPhase;
import com.sableos.core.interaction.InteractionIds;
import com.sableos.core.interaction.InteractionPolicy;
import com.sableos.core.interaction.InteractionQuestionPayload;
import com.sableos.core.interaction.InteractionStatus;
import com.sableos.core.interaction.InteractionStore;
import com.sableos.core.interaction.InteractionType;
import com.sableos.core.interaction.ResolvedTarget;
import com.sableos.core.interaction.RunInteraction;
import com.sableos.core.interaction.RunSuspendException;
import com.sableos.core.interaction.SuspendedRunState;
import com.sableos.core.memory.MemoryExtractor;
import com.sableos.core.memory.PostRunMemoryExtractionListener;
import com.sableos.core.profile.Profile;
import com.sableos.core.profile.ProfileContext;
import com.sableos.core.profile.ProfileRegistry;
import com.sableos.core.react.ReActLoop;
import com.sableos.core.run.RunCancelledException;
import com.sableos.core.run.RunContext;
import com.sableos.core.run.RunCoordinator;
import com.sableos.core.run.RunMode;
import com.sableos.core.run.RunStatus;
import com.sableos.core.run.RunTimedOutException;
import com.sableos.core.session.Session;
import com.sableos.core.session.SessionStore;
import com.sableos.core.trace.TraceContext;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 统一处理入口（FR-011）：三种触发源（CLI / Web / 定时）复用同一入口。
 *
 * <p>职责：取当前 Agent 运行配置 → 放入线程级上下文（供工具执行按当前 Agent 取值）→ 跑循环 → 保存会话 → {@code finally} 清理
 * 线程级上下文（异常路径也必须清，SC-005）。
 *
 * <p>同时用 {@link TraceContext} 把 sessionId/profileName/channel 投影进 MDC 业务键：{@code openIfAbsent()}
 * 保证「外层入口已开 链路则复用、否则新开根链路」（research D-06）。两个作用域与 {@code ProfileContext} 收口于同一处，异常也清。
 */
public final class AgentService {

  private static final Logger LOG = LoggerFactory.getLogger(AgentService.class);

  /**
   * 会话级串行化锁的分条数（条纹锁）。
   *
   * <p><b>为什么需要</b>：每个请求各自从存储加载独立的 {@link Session} 快照，处理完再整行保存。 同一会话的两个并发请求会各自 append
   * 再各自覆盖，后写盖掉前写——先完成的那一轮对话直接丢失。30 节的 {@code AgentScheduler} 已对此加过会话锁，但 CLI / Web 路径当时漏了。
   *
   * <p><b>为什么用条纹而非按会话 id 建 map</b>：按 id 建的 {@code Map<String, Lock>} 只增不删（会话 id 是无限集），是确定的内存泄露;
   * 而收尾时删锁又会与「同时刻第三个请求刚拿到旧锁」競争。固定条纹数无泄露、无清理逻辑， 代价只是不同会话哈希到同一条时多串行一次——64 条足够稀。
   */
  private static final int LOCK_STRIPES = 64;

  private static final long QUEUE_SLICE_MS = 50L;

  private final ProfileRegistry profileRegistry;
  private final ReActLoop reActLoop;
  private final SessionStore sessionStore;
  private final RunCoordinator runCoordinator;
  private final InteractionStore interactionStore;
  private final Clock clock;
  private final ObjectMapper suspensionMapper;

  /** 027：终态后候选提取钩子；null 时完全不影响既有行为。 */
  private final PostRunMemoryExtractionListener memoryExtractionListener;

  /** 条纹锁：按下标取，永不增长，无需清理。 */
  private final ReentrantLock[] sessionLocks = new ReentrantLock[LOCK_STRIPES];

  /**
   * 023：委派子运行专用的条纹锁池。
   *
   * <p><b>为什么必须与父池隔离</b>：同步委派时父线程持有父会话的某条纹锁并阻塞等待子线程结束；若子线程去取子会话的锁时两者哈希到同一条纹（1/64 概率），
   * 就构成死锁。两套互不相交的锁池从数学上消除该碰撞，同时对既有顶层并发串行化零破坏。
   */
  private final ReentrantLock[] childSessionLocks = new ReentrantLock[LOCK_STRIPES];

  /**
   * 第 29 节起 {@code ProfileRegistry} 支持运行期 {@code remove}，SpotBugs 据此把它判为可变类型， 于是「构造器持有它」被报
   * EI_EXPOSE_REP2。
   *
   * <p>确认误报：注册表是依赖注入的协作者，本类无任何返回它的 getter、也不对外暴露其内部集合；
   * 共享同一份注册表正是本节的设计目标（启动扫描与运行期新增走同一索引）。撤销条件：一旦本类新增 暴露该字段的 getter 或 public 字段，须重新评估。
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：ProfileRegistry 是注入的协作者引用，本类不暴露它也不返回其内部集合；"
              + "共享同一份注册表是第 29 节「启动扫描与运行期新增走同一索引」的设计要求。"
              + "撤销条件：新增暴露该字段的 getter 或 public 字段。")
  public AgentService(
      ProfileRegistry profileRegistry, ReActLoop reActLoop, SessionStore sessionStore) {
    this(profileRegistry, reActLoop, sessionStore, null);
  }

  /** 带运行协调器的入口。没有协调器时行为和原来一样。 */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification = "确认误报：RunCoordinator 是注入的协作者，本类不暴露它。" + "撤销条件：新增暴露该字段的 getter 或 public 字段。")
  public AgentService(
      ProfileRegistry profileRegistry,
      ReActLoop reActLoop,
      SessionStore sessionStore,
      RunCoordinator runCoordinator) {
    this(profileRegistry, reActLoop, sessionStore, runCoordinator, null, null);
  }

  /**
   * 022 生产装配：增加交互挂起持久化能力。交互存储或时钟为空时退回 018/021 的同步行为。
   *
   * @param interactionStore 等待请求持久化
   * @param clock 可控时钟
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：ProfileRegistry 与 InteractionStore 是注入的协作者引用，本类不暴露它们也不返回其内部集合；"
              + "撤销条件：新增暴露上述字段的 getter 或 public 字段。")
  public AgentService(
      ProfileRegistry profileRegistry,
      ReActLoop reActLoop,
      SessionStore sessionStore,
      RunCoordinator runCoordinator,
      InteractionStore interactionStore,
      Clock clock) {
    this(profileRegistry, reActLoop, sessionStore, runCoordinator, interactionStore, clock, null);
  }

  /**
   * 027 完整装配：额外注入终态后候选提取钩子。
   *
   * @param memoryExtractionListener 终态后触发；可为 null（既有行为完全不变）
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：全部参数均为注入的协作者引用，本类不暴露它们也不返回其内部集合。" + "撤销条件：新增暴露这些字段的 getter 或 public 字段。")
  public AgentService(
      ProfileRegistry profileRegistry,
      ReActLoop reActLoop,
      SessionStore sessionStore,
      RunCoordinator runCoordinator,
      InteractionStore interactionStore,
      Clock clock,
      PostRunMemoryExtractionListener memoryExtractionListener) {
    this.profileRegistry = profileRegistry;
    this.reActLoop = reActLoop;
    this.sessionStore = sessionStore;
    this.runCoordinator = runCoordinator;
    this.interactionStore = interactionStore;
    this.clock = clock == null ? Clock.systemUTC() : clock;
    this.memoryExtractionListener = memoryExtractionListener;
    this.suspensionMapper =
        new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
    for (int i = 0; i < LOCK_STRIPES; i++) {
      sessionLocks[i] = new ReentrantLock();
      childSessionLocks[i] = new ReentrantLock();
    }
  }

  /**
   * 取会话对应的条纹锁（哈希取模，稳定且无界不增长）。
   *
   * <p>023：当前运行是委派子运行（{@code RunContext.parentRunId() != null}）时改用子锁池，避免与父线程持有的父条纹锁碰撞死锁。
   */
  private Lock lockFor(String sessionId) {
    RunContext context = RunContext.current();
    ReentrantLock[] pool =
        (context != null && context.parentRunId() != null) ? childSessionLocks : sessionLocks;
    return pool[Math.floorMod(sessionId.hashCode(), LOCK_STRIPES)];
  }

  /**
   * 处理一条用户消息。
   *
   * <p><b>失败兜底覆盖整段流程</b>：只有在 {@link RunContext} 存在时才登记运行。任何在进入 {@link #runLocked} 之前抛出的异常（Agent
   * 未注册、存储刷新失败、取锁期间中断）都必须在这里收敛成失败终态，否则运行会一直停在 {@code ACCEPTED}，只能等来电看门狗在 60 秒后收成 {@code
   * TIMED_OUT}——终态错误、延迟 60 秒，且对外表现为超时而非真实原因。
   *
   * @param session 本次会话（{@code profileName()} 决定用哪个 Agent 的运行配置）
   * @param userMessage 本条用户消息
   * @return 最终答复文本（透传 {@link ReActLoop#run}）
   * @throws IllegalArgumentException 会话声明的 Agent 未在注册表登记（点名 profile 名）
   */
  public String process(Session session, String userMessage) {
    boolean queued = runCoordinator != null && RunContext.current() != null;
    String runId = queued ? RunContext.current().runId() : null;
    try {
      return processChecked(session, userMessage, queued);
    } catch (RunCancelledException | RunTimedOutException stopped) {
      // 排队阶段取消/超时：尚未进入 runLocked，由这里补一次终态迁移。
      if (queued) {
        runCoordinator.convergeFromToken(runId);
      }
      return "";
    } catch (RuntimeException error) {
      if (queued) {
        runCoordinator.fail(runId, error);
      }
      throw error;
    }
  }

  private String processChecked(Session session, String userMessage, boolean queued) {
    Profile profile = profileRegistry.get(session.profileName());
    if (profile == null) {
      throw new IllegalArgumentException("未注册的 Agent：" + session.profileName());
    }

    Lock lock = lockFor(session.id());
    if (!acquire(lock, queued)) {
      return "";
    }
    try {
      refreshFromStore(session);
      if (queued && !runCoordinator.markRunning(RunContext.current().runId())) {
        return "";
      }
      if (queued) {
        runCoordinator.bindWorker(RunContext.current().runId(), Thread.currentThread());
        // 057：把会话快照交给协调器。受理（activate）时还拿不到 Session，此刻补登记，
        // 后续的工具边界与终态快照才有「原任务 / 消息数 / 待办」可写。
        runCoordinator.bindCheckpointSession(RunContext.current().runId(), session);
      }
      ProfileContext.set(profile);
      try (TraceContext.Scope ignored = TraceContext.openIfAbsent();
          TraceContext.Scope business =
              TraceContext.attachBusiness(session.id(), profile.name(), session.channel())) {
        return runLocked(session, userMessage, profile, queued);
      } finally {
        ProfileContext.clear();
      }
    } finally {
      lock.unlock();
    }
  }

  private String runLocked(Session session, String userMessage, Profile profile, boolean queued) {
    String runId = queued ? RunContext.current().runId() : null;
    RunContext context = RunContext.current();
    if (queued
        && context != null
        && context.interactiveEnabled()
        && interactionStore != null
        && runCoordinator != null) {
      ReActLoop.ReActOutcome outcome = reActLoop.runInterruptible(session, userMessage, profile);
      return completeOutcome(session, profile, outcome, runId);
    }
    ReActLoop.ReActOutcome.Finished finished =
        reActLoop.runWithReason(session, userMessage, profile);
    String reply = finished.reply();
    if (queued && cancelledOrExpired()) {
      runCoordinator.convergeFromToken(runId);
      return reply == null ? "" : reply;
    }
    sessionStore.save(session);
    if (queued) {
      // 035 US3：重复失败提前收尾的明细（工具调用 ID + 脱敏摘要）随终态一起回查；其余原因由协调器丢弃。
      runCoordinator.complete(runId, finished.stopReason(), finished.detail());
    }
    notifyMemoryExtraction(session, profile, runId);
    return reply;
  }

  /**
   * 057：从断点快照续跑同一运行（恢复入口调用）。
   *
   * <p>与 {@link #process} 共用同一条 {@code runLocked} 链路（同样的条纹锁、存储刷新、{@code ProfileContext}、 {@link
   * TraceContext}），只把「append 新用户消息再从头跑」换成「接在已有历史后面继续跑」——已确认的工具结果因此不会被重放。
   *
   * <p>调用方（{@code DefaultSingleRunService} 的恢复分支）负责受理新运行并把 {@link RunContext} 装好；本方法不自行受理、不改终态，
   * 终态仍由 {@code runCoordinator.complete(...)} 写一次。
   *
   * @param session 已并入历史尾部的会话
   * @param runId 本次恢复运行标识（新 runId，与原运行的关联记录在快照链上）
   * @return 最终答复文本
   * @throws IllegalArgumentException 会话声明的 Agent 未在注册表登记
   */
  public String resumeFromCheckpoint(Session session, String runId) {
    return resumeFromCheckpoint(session, runId, java.util.Set.of());
  }

  /**
   * 058：从断点快照续跑，并按核对结论给缺结果的调用补中断说明。
   *
   * <p>说明只写进<b>模型可见副本</b>：标识挂在本次 {@link RunContext} 上，由 {@code PromptBuilder} 在组装提示时按标识现算；
   * 会话历史与审计原文一字不动，重复恢复也不会重复补写，更不会因此执行任何工具。
   *
   * @param session 已并入历史尾部的会话
   * @param runId 本次恢复运行标识
   * @param noticeToolCallIds 需要补中断说明的调用标识（空集 = 不补）
   * @return 最终答复文本
   */
  public String resumeFromCheckpoint(
      Session session, String runId, java.util.Set<String> noticeToolCallIds) {
    RunContext context = RunContext.current();
    if (context == null) {
      throw new IllegalArgumentException("恢复运行缺少运行上下文");
    }
    context.resumeNoticeToolCallIds(noticeToolCallIds);
    boolean queued = runCoordinator != null;
    try {
      Profile profile = profileRegistry.get(session.profileName());
      if (profile == null) {
        throw new IllegalArgumentException("未注册的 Agent：" + session.profileName());
      }
      Lock lock = lockFor(session.id());
      if (!acquire(lock, queued)) {
        return "";
      }
      try {
        refreshFromStore(session);
        if (queued && !runCoordinator.markRunning(runId)) {
          return "";
        }
        if (queued) {
          runCoordinator.bindWorker(runId, Thread.currentThread());
          runCoordinator.bindCheckpointSession(runId, session);
        }
        ProfileContext.set(profile);
        try (TraceContext.Scope ignored = TraceContext.openIfAbsent();
            TraceContext.Scope business =
                TraceContext.attachBusiness(session.id(), profile.name(), session.channel())) {
          ReActLoop.ReActOutcome.Finished finished = reActLoop.resumeFromHistory(session, profile);
          String reply = finished.reply();
          if (cancelledOrExpired()) {
            runCoordinator.convergeFromToken(runId);
            return reply == null ? "" : reply;
          }
          sessionStore.save(session);
          runCoordinator.complete(runId, finished.stopReason(), finished.detail());
          notifyMemoryExtraction(session, profile, runId);
          return reply;
        } finally {
          ProfileContext.clear();
        }
      } finally {
        lock.unlock();
      }
    } catch (RunCancelledException | RunTimedOutException stopped) {
      runCoordinator.convergeFromToken(runId);
      return "";
    } catch (RuntimeException error) {
      runCoordinator.fail(runId, error);
      throw error;
    }
  }

  /**
   * 022：从挂起快照恢复同一运行。重新获取会话条纹锁、校验历史版本后继续；二次挂起会落新的等待请求。
   *
   * @param session 调度器从存储重新加载的会话
   * @param state 挂起快照
   * @param interaction 已决定的人机交互
   * @return 正常结束的答复；再次挂起时为空串
   */
  public String resume(Session session, SuspendedRunState state, RunInteraction interaction) {
    RunContext context = RunContext.current();
    if (context == null) {
      throw new IllegalArgumentException("恢复运行缺少运行上下文");
    }
    String runId = context.runId();
    context.interactiveEnabled(true);
    if (context.interactionPolicy() == null) {
      context.interactionPolicy(InteractionPolicy.defaults());
    }
    if (state != null) {
      context.activeElapsedMs(Math.max(context.activeElapsedMs(), state.activeElapsedMs()));
      if (context.activeBudgetMs() <= 0L && state.activeBudgetMs() > 0L) {
        context.activeBudgetMs(state.activeBudgetMs());
      }
    }
    Profile profile = profileRegistry.get(session.profileName());
    if (profile == null) {
      throw new IllegalArgumentException("未注册的 Agent：" + session.profileName());
    }
    Lock lock = lockFor(session.id());
    lock.lock();
    try {
      refreshFromStore(session);
      if (state == null
          || state.schemaVersion() != SuspendedRunState.CURRENT_SCHEMA_VERSION
          || session.historyVersion() != state.expectedSessionHistoryVersion()) {
        throw new IllegalStateException("RESUME_STATE_INVALID");
      }
      if (state.toolGrant() != null) {
        context.toolGrant(state.toolGrant().toGrant());
      }
      ProfileContext.set(profile);
      try (TraceContext.Scope ignored = TraceContext.openIfAbsent();
          TraceContext.Scope business =
              TraceContext.attachBusiness(session.id(), profile.name(), session.channel())) {
        ReActLoop.ReActOutcome outcome = reActLoop.resume(session, profile, state, interaction);
        return completeOutcome(session, profile, outcome, runId);
      } finally {
        ProfileContext.clear();
      }
    } catch (RunCancelledException | RunTimedOutException stopped) {
      runCoordinator.convergeFromToken(runId);
      return "";
    } catch (RuntimeException error) {
      runCoordinator.fail(runId, error);
      throw error;
    } finally {
      lock.unlock();
    }
  }

  private String completeOutcome(
      Session session, Profile profile, ReActLoop.ReActOutcome outcome, String runId) {
    if (outcome instanceof ReActLoop.ReActOutcome.Suspended suspended) {
      suspend(session, suspended.state(), suspended.signal(), runId);
      return "";
    }
    ReActLoop.ReActOutcome.Finished finished = (ReActLoop.ReActOutcome.Finished) outcome;
    String reply = finished.reply();
    if (cancelledOrExpired()) {
      runCoordinator.convergeFromToken(runId);
      return reply == null ? "" : reply;
    }
    sessionStore.save(session);
    // 035 US3：重复失败提前收尾的明细（工具调用 ID + 脱敏摘要）随终态一起回查；其余原因由协调器丢弃。
    runCoordinator.complete(runId, finished.stopReason(), finished.detail());
    notifyMemoryExtraction(session, profile, runId);
    return reply;
  }

  /**
   * 027：主运行已终态且会话已落库后触发后台候选提取。
   *
   * <p><b>异常隔离是硬要求</b>：本方法吞掉一切 {@link
   * Throwable}（仅记日志），提取提交失败、执行器饱和或提取模型故障都绝不能改写主运行的返回值、终态、事件流或会话历史。是否真的提取由 {@code MemoryExtractor}
   * 按开关、运行模式与终态自行判定。
   */
  private void notifyMemoryExtraction(Session session, Profile profile, String runId) {
    if (memoryExtractionListener == null) {
      return;
    }
    RunContext context = RunContext.current();
    RunMode mode = context == null ? RunMode.NORMAL : context.mode();
    if (mode == RunMode.PREFLIGHT) {
      // 030：试跑只在隔离临时会话内执行，自动记忆候选绝不进入正式长期记忆。
      return;
    }
    try {
      memoryExtractionListener.onRunTerminated(
          new MemoryExtractor.ExtractionRequest(
              runId, mode, RunStatus.COMPLETED, session, profile));
    } catch (Throwable extractionFailure) {
      LOG.warn(
          "记忆候选提取提交失败（不影响主运行终态）：sessionId={} runId={}",
          session.id().replaceAll("[\r\n]", "_"),
          runId == null ? null : runId.replaceAll("[\r\n]", "_"));
    }
  }

  private void suspend(
      Session session, SuspendedRunState state, RunSuspendException signal, String runId) {
    sessionStore.save(session);
    SuspendedRunState persisted = state.withExpectedSessionHistoryVersion(session.historyVersion());
    RunContext context = RunContext.current();
    InteractionPolicy policy =
        context != null && context.interactionPolicy() != null
            ? context.interactionPolicy()
            : InteractionPolicy.defaults();
    Duration wait =
        context != null && context.waitTimeout() != null
            ? context.waitTimeout()
            : policy.defaultWaitTimeout();
    Instant now = clock.instant();
    String requestId = InteractionIds.newRequestId(clock);
    String initiator =
        runCoordinator.find(runId).map(record -> record.ownerPrincipalId()).orElse(null);
    ResolvedTarget target = signal.resolvedTarget();
    String toolCallId = signal.toolCall() == null ? null : signal.toolCall().id();
    String toolName = signal.toolCall() == null ? null : signal.toolCall().name();
    RunInteraction interaction =
        new RunInteraction(
            requestId,
            runId,
            session.id(),
            runCoordinator.find(runId).map(record -> record.traceId()).orElse(null),
            signal.interactionType(),
            InteractionStatus.PENDING,
            initiator,
            signal.interactionType() == InteractionType.QUESTION && initiator != null
                ? Set.of(initiator)
                : Set.of(),
            signal.interactionType() == InteractionType.APPROVAL
                ? policy.approverRoles()
                : Set.of(),
            toolCallId,
            toolName,
            target == null ? null : target.logicalTarget(),
            target == null ? null : target.resolvedTarget(),
            target == null ? null : target.targetVersion(),
            target == null ? null : target.paramsHash(),
            target == null ? null : target.paramsSummary(),
            signal.promptPayloadJson(),
            null,
            null,
            null,
            null,
            ExecutionPhase.NONE,
            ExecutionOutcome.NONE,
            null,
            null,
            0L,
            now.plus(wait),
            now,
            now);
    interactionStore.insert(interaction);
    Map<String, Object> payload = waitingPayload(interaction, signal, context);
    if (!runCoordinator.markWaiting(runId, requestId, serialize(persisted), payload)) {
      closeDanglingInteraction(interaction);
      throw new IllegalStateException("运行已无法进入等待状态");
    }
  }

  /** markWaiting 输掉条件更新时，把已经插入的 PENDING 行收成 CANCELLED，避免对已终态运行继续审批。 */
  private void closeDanglingInteraction(RunInteraction interaction) {
    interactionStore.casTransitionFromPending(
        interaction.requestId(),
        interaction.version(),
        InteractionStatus.CANCELLED,
        null,
        null,
        null,
        ExecutionPhase.NONE,
        "RUN_NOT_WAITING",
        clock.instant());
  }

  private String serialize(SuspendedRunState state) {
    try {
      return suspensionMapper.writeValueAsString(state);
    } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
      throw new IllegalStateException("挂起快照序列化失败", e);
    }
  }

  private Map<String, Object> waitingPayload(
      RunInteraction interaction, RunSuspendException signal, RunContext context) {
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("requestId", interaction.requestId());
    payload.put("interactionType", interaction.type().name());
    payload.put("toolCallId", interaction.toolCallId());
    payload.put("toolName", interaction.toolName());
    InteractionQuestionPayload question = signal.questionPayload();
    payload.put("prompt", question == null ? null : question.prompt());
    payload.put("options", question == null ? List.of() : question.options());
    payload.put("allowNote", question != null && question.allowNote());
    payload.put("logicalTarget", interaction.logicalTarget());
    payload.put("resolvedTarget", interaction.resolvedTarget());
    payload.put("targetVersion", interaction.targetVersion());
    payload.put("paramsHash", interaction.paramsHash());
    payload.put("paramsSummary", interaction.paramsSummary());
    // 042：审批的 diff 预览随 RUN_WAITING 一起下发，抽屉不必再多一次往返就能把增删行摆出来。
    // 没有预览（非文件类工具 / 旧载荷）时四个键都缺席，前端按「无预览」处理。
    com.sableos.core.interaction.ApprovalPreview.fromPayload(interaction.promptPayloadJson())
        .ifPresent(
            preview -> {
              payload.put("diffPreview", preview.diffPreview());
              payload.put("diffPreviewTruncated", preview.truncated());
              payload.put("diffPreviewRedacted", preview.redacted());
              payload.put("diffFingerprint", preview.diffFingerprint());
            });
    payload.put("expiresAt", interaction.expiresAt().toString());
    long now = clock.millis();
    long active = context == null ? 0L : context.currentActiveElapsedMs(now);
    long budget =
        context == null || context.activeBudgetMs() <= 0L ? 60_000L : context.activeBudgetMs();
    payload.put("activeElapsedMs", active);
    payload.put("remainingActiveBudgetMs", Math.max(0L, budget - active));
    return payload;
  }

  private boolean acquire(Lock lock, boolean queued) {
    if (!queued) {
      lock.lock();
      return true;
    }
    RunContext context = RunContext.current();
    while (!tryLock(lock)) {
      if (context.cancellationToken().isCancelled()
          || !runCoordinator.clock().instant().isBefore(context.deadlineAt())) {
        runCoordinator.convergeFromToken(context.runId());
        return false;
      }
    }
    return true;
  }

  private static boolean tryLock(Lock lock) {
    try {
      return lock.tryLock(QUEUE_SLICE_MS, TimeUnit.MILLISECONDS);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      return false;
    }
  }

  private static boolean cancelledOrExpired() {
    RunContext context = RunContext.current();
    return context != null
        && context.cancellationToken() != null
        && context.cancellationToken().isCancelled();
  }

  /**
   * 把入参 session 的历史刷成存储侧最新态（仅当存储实现了读能力时）。
   *
   * <p>不把 {@code SessionStore} 拓宽出 {@code get} 方法：17 节起的只写契约保持不变，运行期传入的是 {@code
   * SessionManager}（{@code JpaSessionManager}），此时才能读到权威快照。只写实现（如单测的假存储）跳过刷新， 行为与修复前一致。
   *
   * @param session 入口层传入的会话实例（可能已过期）
   */
  private void refreshFromStore(Session session) {
    if (sessionStore instanceof com.sableos.core.session.SessionManager manager) {
      manager.get(session.id()).ifPresent(latest -> session.replayHistory(latest.messages()));
    }
  }
}
