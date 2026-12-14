package com.sableos.core.checkpoint;

import com.sableos.core.checkpoint.verify.ResumeVerdict;
import com.sableos.core.profile.ProfileRegistry;
import com.sableos.core.run.RunRecord;
import com.sableos.core.run.RunStore;
import com.sableos.core.run.SingleRunError;
import com.sableos.core.security.SensitiveDataSanitizer;
import com.sableos.core.session.MessageRole;
import com.sableos.core.session.Session;
import com.sableos.core.session.SessionManager;
import com.sableos.core.session.SessionMessage;
import com.sableos.core.tool.ToolGrant;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Optional;

/**
 * 恢复前的只读规划（057 FR-007、FR-008、FR-009）。
 *
 * <p>把「这一次恢复能不能做、接着跑什么、预算剩多少、要不要向模型交代中断」全部算成一份不可变的 {@link Plan}，交给 {@code DefaultSingleRunService}
 * 去真正发起运行。拆成两段的原因是可测性与职责：规划全是只读判定（要能单独断言每一种拒绝），而执行要走 018 的受理 / 事件 / 终态链路。
 *
 * <p><b>双恢复防重放</b>：执行入口在受理新运行后原子认领原运行，并尽量把原运行的快照链收尾。规划可能早于认领完成，此时 {@link
 * RunCheckpointService#markResumed(String, String)} 的原子检查仍只放行一个接手者；后续任何 {@code --resume} 同一 {@code
 * runId} 都会看到交接标记或「已有确定结论」而被拦下。没有这一步，同一个中断任务可以被恢复两次，写入就会发生两次。
 */
public final class RunResumePlanner {

  private final ProfileRegistry profileRegistry;
  private final SessionManager sessionManager;
  private final RunStore runStore;
  private final RunCheckpointService checkpointService;
  private final ResumePreflight preflight;
  private final Clock clock;

  /**
   * 生产装配。
   *
   * @param profileRegistry Agent 注册表（校验原运行的 Agent 仍存在）
   * @param sessionManager 会话读取口（取原会话历史）
   * @param runStore 运行记录读取口（取会话标识、截止时间与属主）
   * @param checkpointService 快照读取口（取最新快照与待核对项）
   * @param preflight 恢复前校验 SPI；null 时用默认「全部通过」实现
   * @param unusedSanitizer 保留的构造参数（与既有装配签名一致）。本类对外文本只有固定短语 + 运行标识，不含用户可控内容， 因此不消费脱敏器
   * @param clock 时钟（按原截止时间回落剩余预算）
   */
  @edu.umd.cs.findbugs.annotations.SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：profileRegistry / runStore / checkpointService 都是 Spring 注入的共享协作者，"
              + "构造注入共享同一引用正是意图；本类不返回它们，也不暴露其内部集合。撤销条件：新增暴露这些字段的 getter。")
  public RunResumePlanner(
      ProfileRegistry profileRegistry,
      SessionManager sessionManager,
      RunStore runStore,
      RunCheckpointService checkpointService,
      ResumePreflight preflight,
      SensitiveDataSanitizer unusedSanitizer,
      Clock clock) {
    this.profileRegistry = profileRegistry;
    this.sessionManager = sessionManager;
    this.runStore = runStore;
    this.checkpointService = checkpointService;
    this.preflight = preflight == null ? new DefaultResumePreflight() : preflight;
    this.clock = clock == null ? Clock.systemUTC() : clock;
  }

  /**
   * 规划一次恢复。
   *
   * @param runId 被中断的运行标识
   * @return 拒绝视图或恢复计划
   */
  public Result plan(String runId) {
    if (checkpointService == null || !checkpointService.enabled()) {
      return new Rejected(SingleRunError.RESUME_UNAVAILABLE, "本次部署未启用断点续执行");
    }
    if (runId == null || runId.isBlank()) {
      return new Rejected(SingleRunError.INVALID_ARGUMENT, "必须指定 --resume <runId>");
    }
    RunRecord record = runStore.findById(runId).orElse(null);
    if (record == null) {
      return new Rejected(SingleRunError.RUN_NOT_FOUND, "运行不存在: " + safe(runId));
    }
    if (checkpointService.resumedBy(runId).isPresent()) {
      return new Rejected(
          DefaultResumePreflight.REASON_NOT_RESUMABLE, "该运行已被另一次恢复接手，已有确定结论，不能再次恢复");
    }
    RunCheckpoint latest = checkpointService.latest(runId).orElse(null);
    ResumeContext context =
        new ResumeContext(
            runId,
            record.sessionId(),
            record.profileName(),
            latest,
            ResumeState.of(latest),
            latest == null ? null : CheckpointPayloadCodec.decode(latest.payloadJson()),
            checkpointService.pendingVerification(runId));
    ResumePreflight.Decision decision = preflight.check(context);
    if (!decision.passed()) {
      return new Rejected(decision.reasonCode(), decision.detail());
    }
    if (context.payload() == null) {
      // 自定义 SPI 理论上可能只放行「可恢复」而对载荷不管；恢复必须知道接着做什么。
      return new Rejected(DefaultResumePreflight.REASON_PAYLOAD_INVALID, "快照内容不可解析，无法确定恢复位置");
    }
    Optional<Session> stored = sessionManager.get(record.sessionId());
    if (stored.isEmpty()) {
      return new Rejected(SingleRunError.SESSION_NOT_FOUND, "会话不存在: " + record.sessionId());
    }
    if (profileRegistry == null || profileRegistry.get(record.profileName()) == null) {
      return new Rejected(
          SingleRunError.AGENT_NOT_FOUND, "Agent not found: " + record.profileName());
    }
    Session session = mergeHistory(stored.get(), context.payload());
    if (lastUserMessage(session).isEmpty()) {
      // 没有原任务就无从「接着跑」——新开一轮对话属于用户的普通「继续」，不属于断点恢复。
      return new Rejected(SingleRunError.RESUME_NO_USER_MESSAGE, "会话里找不到原任务消息，无法恢复");
    }
    return new Planned(
        runId,
        record,
        session,
        resumeBudgetMs(context.payload(), record),
        decision.pendingVerificationCount(),
        context.payload().messagesTruncated(),
        decision.verdict(),
        context.payload().toolGrant());
  }

  /**
   * 把快照里的历史尾部并入会话，并声明「这些调用已有确定结果」。
   *
   * <p>返回新实例：合并只服务本次恢复的模型输入，是否落库仍由正常保存路径决定。
   *
   * @param stored 存储侧会话
   * @param payload 快照载荷
   * @return 合并后的会话
   */
  public static Session mergeHistory(Session stored, CheckpointPayload payload) {
    if (payload == null) {
      return stored;
    }
    List<SessionMessage> tail = SessionHistoryCodec.decode(payload.messagesJson());
    if (tail.isEmpty()) {
      return stored;
    }
    return Session.rehydrate(
        stored.id(),
        stored.profileName(),
        stored.channel(),
        stored.userId(),
        stored.status(),
        stored.createdAt(),
        stored.lastActiveAt(),
        SessionHistoryCodec.merge(stored.messages(), tail, payload.messageCount()),
        stored.ownerPrincipalId(),
        stored.visibility(),
        stored.historyVersion());
  }

  /** 会话里最后一条 USER 消息（恢复的「原任务」）。 */
  public static Optional<String> lastUserMessage(Session session) {
    if (session == null) {
      return Optional.empty();
    }
    List<SessionMessage> messages = session.messages();
    for (int i = messages.size() - 1; i >= 0; i--) {
      SessionMessage message = messages.get(i);
      if (message != null && message.role() == MessageRole.USER) {
        return Optional.ofNullable(message.content());
      }
    }
    return Optional.empty();
  }

  /** 恢复预算：优先取快照记录的剩余预算；缺失时按「原截止时间 − 现在」回落，**绝不重新给满**。 */
  private long resumeBudgetMs(CheckpointPayload payload, RunRecord record) {
    if (payload != null && payload.remainingActiveBudgetMs() > 0L) {
      return payload.remainingActiveBudgetMs();
    }
    if (record.deadlineAt() != null) {
      long remaining = Duration.between(clock.instant(), record.deadlineAt()).toMillis();
      if (remaining > 0L) {
        return remaining;
      }
    }
    return 0L;
  }

  private static String safe(String value) {
    return value == null ? null : value.replaceAll("[\r\n]", "_");
  }

  /** 规划结果的封闭祖先。 */
  public sealed interface Result permits Rejected, Planned {}

  /**
   * 拒绝视图。
   *
   * @param code 稳定错误码
   * @param message 人类可读说明（已脱敏）
   */
  public record Rejected(String code, String message) implements Result {}

  /**
   * 恢复计划。
   *
   * @param originalRunId 被恢复的运行标识（快照链的归属）
   * @param originalRecord 原运行行（取属主、会话回收等元信息）
   * @param session 已并入历史尾部的会话
   * @param remainingBudgetMs 剩余活跃预算（0 表示已耗尽或无从得知；调用方不得用默认预算补齐）
   * @param pendingVerificationCount 待核对项数
   * @param historyTruncated 历史尾部是否被截断
   * @param verdict 058 的完整核对结论（含逐项明细、已核实调用与缺结果调用）；057 的默认校验为 null
   * @param originalGrant 原运行实际生效的工具授权；旧快照为 null（无从比较）
   */
  @edu.umd.cs.findbugs.annotations.SuppressFBWarnings(
      value = {"EI_EXPOSE_REP", "EI_EXPOSE_REP2"},
      justification =
          "确认误报：session 是本类为「这一次恢复」新建的合并副本（Session.rehydrate 的产物），"
              + "不是存储里共享的那个实例；交给调用方去驱动运行正是它的用途。撤销条件：改为返回存储侧原对象。")
  public record Planned(
      String originalRunId,
      RunRecord originalRecord,
      Session session,
      long remainingBudgetMs,
      int pendingVerificationCount,
      boolean historyTruncated,
      ResumeVerdict verdict,
      ToolGrant originalGrant)
      implements Result {

    /** 057 兼容构造：没有 058 的核对结论。 */
    public Planned(
        String originalRunId,
        RunRecord originalRecord,
        Session session,
        long remainingBudgetMs,
        int pendingVerificationCount,
        boolean historyTruncated) {
      this(
          originalRunId,
          originalRecord,
          session,
          remainingBudgetMs,
          pendingVerificationCount,
          historyTruncated,
          null,
          null);
    }

    /** 057 兼容构造：没有 058 的核对结论，也没有授权快照。 */
    public Planned(
        String originalRunId,
        RunRecord originalRecord,
        Session session,
        long remainingBudgetMs,
        int pendingVerificationCount,
        boolean historyTruncated,
        ResumeVerdict verdict) {
      this(
          originalRunId,
          originalRecord,
          session,
          remainingBudgetMs,
          pendingVerificationCount,
          historyTruncated,
          verdict,
          null);
    }

    /**
     * 恢复时需要向模型补中断说明的调用标识（058）。
     *
     * <p>取核对结论里「缺结果」的集合；没有核对结论时退化为快照里的待执行调用——两者都不补造成功结果，只给固定说明。
     */
    public java.util.Set<String> unconfirmedToolCallIds() {
      if (verdict instanceof ResumeVerdict.Pass pass) {
        return pass.unconfirmedToolCallIds();
      }
      return java.util.Set.of();
    }

    /** 原运行是否仍处于可被再次恢复的状态（终态或未终止都不影响，规划阶段已由对上账）。 */
    public boolean originalTerminal() {
      return originalRecord != null && originalRecord.status().isTerminal();
    }
  }
}
