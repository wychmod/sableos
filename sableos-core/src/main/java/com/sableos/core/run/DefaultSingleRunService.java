package com.sableos.core.run;

import com.sableos.core.agent.AgentService;
import com.sableos.core.checkpoint.DefaultResumePreflight;
import com.sableos.core.cost.RunCostEstimator;
import com.sableos.core.cost.RunCostReport;
import com.sableos.core.interaction.SessionBusyException;
import com.sableos.core.profile.Profile;
import com.sableos.core.profile.ProfileRegistry;
import com.sableos.core.prompt.BudgetExceededException;
import com.sableos.core.provider.Usage;
import com.sableos.core.security.SensitiveDataSanitizer;
import com.sableos.core.security.SessionVisibility;
import com.sableos.core.session.Session;
import com.sableos.core.session.SessionManager;
import com.sableos.core.skill.SkillSelection;
import com.sableos.core.task.SessionTodoStore;
import com.sableos.core.trace.TraceContext;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 018 运行协调器之上的单次非交互执行编排。
 *
 * <p>stage B 校验必须在 {@link SessionManager#open} 与 {@link RunCoordinator#accept}
 * 之前完成：任何前置拒绝都不产生会话、运行或审计行。 受理后的默认会话固定走独立渠道 {@code cli-run}，复用显式 {@code --session} 时绝不新建。
 */
// 规格与 plan 固定类名为 DefaultSingleRunService；PMD 的 Impl 后缀规则对「Default 前缀 + 接口名」属机械误报。
@SuppressWarnings("PMD.ServiceOrDaoClassShouldEndWithImplRule")
public final class DefaultSingleRunService implements SingleRunService {

  private static final Logger LOG = LoggerFactory.getLogger(DefaultSingleRunService.class);
  private static final String OPERATOR_PREFIX = "local:";
  private static final int ERROR_LIMIT = 512;

  /** 057：恢复运行的入口名（`runs.entry_point` 列宽 32，取值保持短小）。 */
  static final String RESUME_ENTRY_POINT = "cli_resume";

  /** 035：RUN_TERMINAL 负载里的摘要键（协调器与 CLI 终态增强共用同一字面量）。 */
  private static final String PAYLOAD_SUMMARY = "summary";

  /** 056：v2 RUN_TERMINAL 负载里的结果详情键。 */
  private static final String PAYLOAD_OUTCOME = "outcome";

  private static final List<String> TOKEN_FIELDS =
      List.of(
          "promptTokens", "completionTokens", "totalTokens", "cacheReadTokens", "cacheWriteTokens");

  private final ProfileRegistry profileRegistry;
  private final SessionManager sessionManager;
  private final AgentService agentService;
  private final RunCoordinator runCoordinator;
  private final RunEventBus runEventBus;
  private final RunAuditReader runAuditReader;
  private final SensitiveDataSanitizer sanitizer;
  private final Clock clock;

  /** 035：终态摘要与 {@code usage} 同源读取，避免两次审计快照不一致。 */
  private final RunSummaryReader runSummaryReader;

  /** 055：费用估算（可空 = 未装配费用能力）；与 usage / summary 共用同一次审计快照。 */
  private final RunCostEstimator costEstimator;

  /** 055：部署级默认开关（{@code sableos.run.cost.enabled}），CLI 未显式指定时使用。 */
  private final boolean costEnabledByDefault;

  /** 051：Skill 绑定解析；null 时点名的 Skill 一律 fail-closed 拒绝（轻量上下文不静默放行）。 */
  private final com.sableos.core.context.ContextLoader contextLoader;

  /**
   * 057：恢复编排的结果承载。
   *
   * <p>用可变引用而不是换接口返回类型：{@code SingleRunService.execute} 的签名是 033 的公开契约，改动它会让所有既有调用方与测试
   * 一起改。恢复分支只替换「这一次 execute 的输入来源」，输出形状完全不变。
   */
  private volatile com.sableos.core.checkpoint.RunResumePlanner resumePlanner;

  /** 057：快照写入口（恢复交接需要往原运行的快照链上记一笔）；null 时恢复整体不可用。 */
  private volatile com.sableos.core.checkpoint.RunCheckpointService checkpointService;

  /** 056：v2 结果的推导器；清单存储未装配时降级为 {@code NOT_AVAILABLE}。 */
  private final SingleRunOutcomeResolver outcomeResolver;

  public DefaultSingleRunService(
      ProfileRegistry profileRegistry,
      SessionManager sessionManager,
      AgentService agentService,
      RunCoordinator runCoordinator,
      RunEventBus runEventBus,
      RunAuditReader runAuditReader,
      SensitiveDataSanitizer sanitizer,
      Clock clock) {
    this(
        profileRegistry,
        sessionManager,
        agentService,
        runCoordinator,
        runEventBus,
        runAuditReader,
        new AuditRunSummaryReader(runAuditReader),
        sanitizer,
        clock,
        null,
        false,
        null,
        null);
  }

  /**
   * 035 装配：在既有终态视图里追加运行摘要。
   *
   * @param runSummaryReader 按 runId 汇总五项计数；null 时按 {@code runAuditReader} 现建一个，口径一致
   */
  public DefaultSingleRunService(
      ProfileRegistry profileRegistry,
      SessionManager sessionManager,
      AgentService agentService,
      RunCoordinator runCoordinator,
      RunEventBus runEventBus,
      RunAuditReader runAuditReader,
      RunSummaryReader runSummaryReader,
      SensitiveDataSanitizer sanitizer,
      Clock clock) {
    this(
        profileRegistry,
        sessionManager,
        agentService,
        runCoordinator,
        runEventBus,
        runAuditReader,
        runSummaryReader,
        sanitizer,
        clock,
        null,
        false,
        null,
        null);
  }

  /**
   * 055 装配：在 035 结果之上追加费用估算。
   *
   * <p>费用与 {@code usage} / {@code summary} 共用 {@link #outputOf} 里的同一次审计快照，避免并发写入让两个视图 互相矛盾；{@code
   * costEstimator} 为 null 时即使请求开了开关也不产生费用（退化为 055 之前的行为）。
   *
   * @param costEstimator 费用估算器；null = 本部署未装配费用能力
   * @param costEnabledByDefault 请求未显式指定开关时是否估算
   */
  public DefaultSingleRunService(
      ProfileRegistry profileRegistry,
      SessionManager sessionManager,
      AgentService agentService,
      RunCoordinator runCoordinator,
      RunEventBus runEventBus,
      RunAuditReader runAuditReader,
      RunSummaryReader runSummaryReader,
      SensitiveDataSanitizer sanitizer,
      Clock clock,
      RunCostEstimator costEstimator,
      boolean costEnabledByDefault) {
    this(
        profileRegistry,
        sessionManager,
        agentService,
        runCoordinator,
        runEventBus,
        runAuditReader,
        runSummaryReader,
        sanitizer,
        clock,
        costEstimator,
        costEnabledByDefault,
        null,
        null);
  }

  /**
   * 051 装配：在 035 结果之上追加 Skill 绑定解析。
   *
   * @param contextLoader 绑定解析器；null 时点名的 Skill 一律按 {@code INVALID_ARGUMENT} 拒绝（fail-closed，
   *     绝不跳过校验直接放行）
   */
  public DefaultSingleRunService(
      ProfileRegistry profileRegistry,
      SessionManager sessionManager,
      AgentService agentService,
      RunCoordinator runCoordinator,
      RunEventBus runEventBus,
      RunAuditReader runAuditReader,
      RunSummaryReader runSummaryReader,
      SensitiveDataSanitizer sanitizer,
      Clock clock,
      com.sableos.core.context.ContextLoader contextLoader) {
    this(
        profileRegistry,
        sessionManager,
        agentService,
        runCoordinator,
        runEventBus,
        runAuditReader,
        runSummaryReader,
        sanitizer,
        clock,
        null,
        false,
        contextLoader,
        null);
  }

  /**
   * 051 + 055 + 056 完整装配：费用估算、Skill 绑定解析与 v2 结果推导同时在场。
   *
   * <p>三个依赖各自可空、互不依赖：费用缺失只影响 {@code cost}，绑定解析缺失只让点名的 Skill 被拒， 清单存储缺失只让 v2 结果的 {@code taskSource}
   * 降级为 {@code NOT_AVAILABLE}；v1 输出一律不受影响。
   *
   * @param costEstimator 费用估算器；null = 本部署未装配费用能力
   * @param costEnabledByDefault 请求未显式指定开关时是否估算
   * @param contextLoader 绑定解析器；null 时点名的 Skill 一律按 {@code INVALID_ARGUMENT} 拒绝（fail-closed）
   * @param sessionTodoStore 024 会话清单存储；null = 本部署未装配
   */
  // 同一元素上不能重复 @SuppressFBWarnings（非 @Repeatable）；两条 justification 合并成一条。
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：ContextLoader 是无状态的只读协作者（final 类，仅持三个 final Path、一个不可变 List 与一个 int，"
              + "无任何 mutator）；SessionTodoStore 只被 SingleRunOutcomeResolver 只读调用。"
              + "两者都只注入共享引用、本类不返回它们，也不暴露其内部状态。"
              + "撤销条件：任一协作者变为可变（新增 setter / 非 final 可变字段），或本类新增暴露它们的 getter。")
  public DefaultSingleRunService(
      ProfileRegistry profileRegistry,
      SessionManager sessionManager,
      AgentService agentService,
      RunCoordinator runCoordinator,
      RunEventBus runEventBus,
      RunAuditReader runAuditReader,
      RunSummaryReader runSummaryReader,
      SensitiveDataSanitizer sanitizer,
      Clock clock,
      RunCostEstimator costEstimator,
      boolean costEnabledByDefault,
      com.sableos.core.context.ContextLoader contextLoader,
      SessionTodoStore sessionTodoStore) {
    this.profileRegistry = Objects.requireNonNull(profileRegistry, "profileRegistry 不能为空");
    this.sessionManager = Objects.requireNonNull(sessionManager, "sessionManager 不能为空");
    this.agentService = Objects.requireNonNull(agentService, "agentService 不能为空");
    this.runCoordinator = Objects.requireNonNull(runCoordinator, "runCoordinator 不能为空");
    this.runEventBus = Objects.requireNonNull(runEventBus, "runEventBus 不能为空");
    this.runAuditReader = Objects.requireNonNull(runAuditReader, "runAuditReader 不能为空");
    this.runSummaryReader =
        runSummaryReader == null ? new AuditRunSummaryReader(runAuditReader) : runSummaryReader;
    this.sanitizer = sanitizer == null ? new SensitiveDataSanitizer(List.of()) : sanitizer;
    this.clock = clock == null ? Clock.systemUTC() : clock;
    this.costEstimator = costEstimator;
    this.costEnabledByDefault = costEnabledByDefault;
    this.contextLoader = contextLoader;
    this.outcomeResolver = new SingleRunOutcomeResolver(sessionTodoStore, this.sanitizer);
  }

  /**
   * 057：安装恢复编排器。
   *
   * <p>未安装时 {@code SingleRunRequest.resume()} 为真的请求会被拒绝（{@code RESUME_UNAVAILABLE}），绝不静默按新任务执行——那会
   * 在用户以为「接着跑」时重新派发全部工具。
   *
   * @param planner 恢复编排器；null 时清除
   */
  public void installResumePlanner(com.sableos.core.checkpoint.RunResumePlanner planner) {
    this.resumePlanner = planner;
  }

  /**
   * 057：安装快照写入口（恢复交接时往原运行的快照链上记一笔）。
   *
   * @param service 快照服务；null 时恢复交接不写记录（恢复仍可进行，只是少了「同一任务不可恢复两次」这层保护）
   */
  @edu.umd.cs.findbugs.annotations.SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：service 是装配根注入的共享协作者，安装共享同一引用正是意图；本类不返回它，也不暴露其内部集合。" + "撤销条件：新增暴露该字段的 getter。")
  public void installCheckpointService(com.sableos.core.checkpoint.RunCheckpointService service) {
    this.checkpointService = service;
  }

  @Override
  public SingleRunOutput execute(
      SingleRunRequest request,
      CancellationToken externalCancellation,
      Consumer<RunEvent> eventListener) {
    Objects.requireNonNull(request, "request 不能为空");
    if (request.resume()) {
      return executeResume(request, externalCancellation, eventListener);
    }
    Prepared prepared = prepare(request);
    if (prepared.rejection() != null) {
      return prepared.rejection();
    }
    Session session = prepared.session();
    List<String> selectedSkills = prepared.selectedSkills();
    CancellationToken cancellation =
        externalCancellation == null ? new CancellationToken() : externalCancellation;
    try (TraceContext.Scope trace = TraceContext.openRoot(TraceContext.CHANNEL_CLI_RUN)) {
      String runId;
      try {
        runId =
            runCoordinator.accept(
                new RunCoordinator.Request(
                    session.id(),
                    request.agentName(),
                    ENTRY_POINT,
                    RunMode.NORMAL,
                    OPERATOR_PREFIX + request.operatorId(),
                    trace.traceId(),
                    request.timeout(),
                    null));
      } catch (SessionBusyException busy) {
        // 受理前被 WAITING_INPUT 运行占用：属于阶段 B 拒绝（exit 2），不能折叠为执行失败。
        return rejected(request.agentName(), SingleRunError.SESSION_BUSY, busy.getMessage());
      }
      return drive(
          runId,
          session,
          request,
          selectedSkills,
          java.util.Set.of(),
          cancellation,
          eventListener,
          trace.traceId());
    }
  }

  /**
   * 受理之前的全部只读准备：阶段 A 校验、Agent 存在、会话归属与 051 的 Skill 绑定。
   *
   * <p>抽出来是为了让 {@link #execute} 保持「受理 + 驱动」的主线；这里任何一步失败都返回拒绝视图，**不产生**会话、运行或审计行。
   *
   * @param request 单次执行请求
   * @return 会话与点名 Skill，或原样返回的拒绝
   */
  private Prepared prepare(SingleRunRequest request) {
    Instant now = clock.instant();
    SingleRunError stageA = request.stageOneInputError();
    if (stageA != null) {
      return new Prepared(
          null, List.of(), SingleRunOutput.rejected(request.agentName(), stageA, now));
    }
    Profile profile = profileRegistry.get(request.agentName());
    if (profile == null) {
      return rejectedPrepared(
          request.agentName(),
          SingleRunError.AGENT_NOT_FOUND,
          "Agent not found: " + safeDetail(request.agentName()));
    }
    Session existing = null;
    if (request.sessionId() != null && !request.sessionId().isBlank()) {
      Optional<Session> found = sessionManager.get(request.sessionId());
      if (found.isEmpty()) {
        return rejectedPrepared(
            request.agentName(),
            SingleRunError.SESSION_NOT_FOUND,
            "Session not found: " + safeDetail(request.sessionId()));
      }
      existing = found.get();
      if (!request.agentName().equals(existing.profileName())) {
        return rejectedPrepared(
            request.agentName(),
            SingleRunError.SESSION_AGENT_MISMATCH,
            "Session belongs to a different agent: " + safeDetail(request.sessionId()));
      }
    }

    // 051：点名 Skill 的绑定校验必须早于会话创建与运行受理——失败时零会话、零运行、零审计、零模型调用。
    // 放在会话校验之后：会话不存在 / Agent 不匹配是更前置的事实，先报它们才不会把两件事混成「Skill 未绑定」。
    // 语法校验已在 stageOneInputError 完成，这里只做需要读盘的绑定判定。
    SkillSelection.Result skillSelection =
        SkillSelection.checkBindings(contextLoader, request.agentName(), request.skills());
    if (skillSelection.failed()) {
      return rejectedPrepared(
          request.agentName(), skillSelection.errorCode(), skillSelection.error());
    }
    List<String> selectedSkills = skillSelection.skills();

    Session session =
        existing != null
            ? existing
            : sessionManager.openOwned(
                TraceContext.CHANNEL_CLI_RUN,
                request.operatorId(),
                request.agentName(),
                SessionManager.OpenIntent.NEW,
                OPERATOR_PREFIX + request.operatorId(),
                SessionVisibility.UNPROTECTED);
    return new Prepared(session, selectedSkills, null);
  }

  /** 准备阶段的拒绝：包成 {@link Prepared}，让 {@link #prepare} 只有一个返回形状。 */
  private Prepared rejectedPrepared(String agent, String code, String message) {
    return new Prepared(null, List.of(), rejected(agent, code, message));
  }

  /** 受理之前的准备结果：会话与点名 Skill，或一个原样返回的拒绝视图。 */
  private record Prepared(
      Session session, List<String> selectedSkills, SingleRunOutput rejection) {}

  /**
   * 057：恢复分支。
   *
   * <p>顺序：先规划（只读，逐项拒绝）→ 用**新 runId** 受理一次运行（原运行可能已是终态，不能复用它的行）→ 原子认领原运行 → 恢复授权、继承已确认进度 → 走与正常运行相同的
   * {@link #drive} 收尾。已确认工具不重放靠两层：会话里已经有结果（模型看得到），以及 {@code ToolExecutor} 的逐调用拦截。
   *
   * @return 终态视图；任何前置拒绝返回 {@code REJECTED}（退出码 2）且不产生会话、运行或审计行
   */
  private SingleRunOutput executeResume(
      SingleRunRequest request,
      CancellationToken externalCancellation,
      Consumer<RunEvent> eventListener) {
    com.sableos.core.checkpoint.RunResumePlanner planner = resumePlanner;
    if (planner == null) {
      return rejected(request.agentName(), SingleRunError.RESUME_UNAVAILABLE, "本次部署未启用断点续执行");
    }
    com.sableos.core.checkpoint.RunResumePlanner.Result planned =
        planner.plan(request.resumeRunId());
    if (planned instanceof com.sableos.core.checkpoint.RunResumePlanner.Rejected denial) {
      return rejected(request.agentName(), denial.code(), denial.message());
    }
    com.sableos.core.checkpoint.RunResumePlanner.Planned plan =
        (com.sableos.core.checkpoint.RunResumePlanner.Planned) planned;
    // Agent 名只能取自原运行记录：CLI 的 --resume 不要求 --agent（阶段 A 没有存储可查），
    // 若沿用请求里可能为空的 agentName，受理时会拿不到 Profile。
    String agentName =
        plan.originalRecord() == null || plan.originalRecord().profileName() == null
            ? request.agentName()
            : plan.originalRecord().profileName();
    if (plan.remainingBudgetMs() <= 0L) {
      // 0 是「预算已耗尽 / 无从得知」，绝不能用默认 60 秒把它重新补满（FR-009 / FR-018）。
      return rejected(agentName, SingleRunError.RESUME_BUDGET_EXHAUSTED, "原运行的剩余预算已耗尽，不能恢复执行");
    }
    Duration budget = Duration.ofMillis(plan.remainingBudgetMs());
    CancellationToken cancellation =
        externalCancellation == null ? new CancellationToken() : externalCancellation;
    try (TraceContext.Scope trace = TraceContext.openRoot(TraceContext.CHANNEL_CLI_RUN)) {
      String owner =
          plan.originalRecord() == null || plan.originalRecord().ownerPrincipalId() == null
              ? OPERATOR_PREFIX + request.operatorId()
              : plan.originalRecord().ownerPrincipalId();
      SingleRunRequest resumed =
          new SingleRunRequest(
              agentName,
              null,
              request.outputFormat(),
              budget,
              plan.session().id(),
              request.operatorId(),
              request.cost(),
              request.skills(),
              true,
              plan.originalRunId(),
              request.exitOnPartial());
      String runId;
      try {
        runId =
            runCoordinator.accept(
                new RunCoordinator.Request(
                    plan.session().id(),
                    agentName,
                    RESUME_ENTRY_POINT,
                    RunMode.NORMAL,
                    owner,
                    trace.traceId(),
                    budget,
                    null),
                null,
                plan.originalGrant());
      } catch (SessionBusyException busy) {
        return rejected(agentName, SingleRunError.SESSION_BUSY, busy.getMessage());
      }
      // 057：认领必须发生在继承进度与驱动之前。两个恢复都可能先完成只读 plan()，这里只允许一个拿到原运行。
      if (!recordResumeHandoff(plan, runId)) {
        failAcceptedResume(runId);
        return rejected(
            agentName, DefaultResumePreflight.REASON_NOT_RESUMABLE, "该运行已被另一次恢复接手，已有确定结论，不能再次恢复");
      }
      // 057：先把已确认进度继承给新运行——重放拦截按「当前运行」判定，不继承就会把已完成的写入再执行一次。
      inheritProgress(plan.originalRunId(), runId);
      return drive(
          runId,
          plan.session(),
          resumed,
          List.of(),
          plan.unconfirmedToolCallIds(),
          cancellation,
          eventListener,
          trace.traceId());
    }
  }

  /**
   * 把原运行的已确认进度继承给新运行。
   *
   * <p>继承失败不阻断恢复（只是少了一层防重放），但必须让恢复继续——宁可冒多执行一次的风险，也不能让用户卡在无法恢复的门口。
   */
  private void inheritProgress(String originalRunId, String runId) {
    com.sableos.core.checkpoint.RunCheckpointService service = checkpointService;
    if (service == null) {
      return;
    }
    try {
      service.inheritProgress(runId, originalRunId);
    } catch (RuntimeException failure) {
      LOG.warn("已确认进度继承失败（不阻断恢复）：originalRunId={}", safeDetail(originalRunId));
    }
  }

  /**
   * 在原运行的快照链上记一条收尾快照，声明「已由 runId 接手恢复」。
   *
   * <p>认领失败（另一个恢复已接手、原运行已有确定结论或快照服务异常）时拒绝本次恢复；交接快照本身写失败不撤销内存认领， 恢复仍继续，以免磁盘问题阻断本进程内唯一一次恢复。
   */
  private boolean recordResumeHandoff(
      com.sableos.core.checkpoint.RunResumePlanner.Planned plan, String runId) {
    com.sableos.core.checkpoint.RunCheckpointService service = checkpointService;
    if (service == null) {
      return true;
    }
    try {
      return service.markResumed(plan.originalRunId(), runId);
    } catch (RuntimeException failure) {
      LOG.warn("恢复交接认领失败（按已拒绝处理）：originalRunId={}", safeDetail(plan.originalRunId()));
      return false;
    }
  }

  /** 第二个恢复在 accept 之后才输掉认领：把已经落库的新运行收敛为 FAILED，绝不留 ACCEPTED 孤儿。 */
  private void failAcceptedResume(String runId) {
    try {
      RunRecord record = runCoordinator.find(runId).orElse(null);
      if (record == null || !record.status().isTerminal()) {
        runCoordinator.fail(runId, new IllegalStateException("重复恢复已由另一运行接手"));
      }
    } catch (RuntimeException failure) {
      LOG.warn("重复恢复的已受理运行收敛失败：runId={}", safeDetail(runId));
    }
  }

  private SingleRunOutput drive(
      String runId,
      Session session,
      SingleRunRequest request,
      List<String> selectedSkills,
      java.util.Set<String> resumeNoticeIds,
      CancellationToken cancellation,
      Consumer<RunEvent> eventListener,
      String traceId) {
    TerminalCapture capture = new TerminalCapture(eventListener);
    AutoCloseable subscription = null;
    AtomicBoolean terminalForwarded = new AtomicBoolean();
    try {
      subscription = runEventBus.subscribe(runId, capture);
      AutoCloseable cancelLink = cancellation.onCancel(() -> runCoordinator.cancel(runId));
      String reply = "";
      try {
        runCoordinator.publishAccepted(runId);
        if (cancellation.isCancelled()) {
          runCoordinator.cancel(runId);
        }
        try (RunContext.Scope ignored = RunContext.open(runCoordinator.context(runId))) {
          // 051：点名只在「本轮」生效——挂到本次运行的 RunContext 上，运行结束随作用域一起失效。
          // 必须在 agentService.process 之前设置（提示在 process 内部组装）；恢复分支不带点名。
          markSelectedSkills(selectedSkills);
          reply =
              request.resume()
                  ? agentService.resumeFromCheckpoint(session, runId, resumeNoticeIds)
                  : agentService.process(session, request.message());
        }
      } catch (RuntimeException failure) {
        RunRecord current = runCoordinator.find(runId).orElse(null);
        if (current == null || !current.status().isTerminal()) {
          runCoordinator.fail(runId, failure);
        }
      } finally {
        closeQuietly(cancelLink);
      }

      RunRecord record = settleTerminal(runId);
      if (record == null) {
        // 受理已发生但终态记录不可见：保留已知标识的 FAILED(1)，并补发唯一 RUN_TERMINAL。
        SingleRunOutput output =
            failed(
                request.agentName(),
                runId,
                session.id(),
                traceId,
                formatted(SingleRunError.EXECUTION_FAILED, "运行记录不可见"));
        forwardTerminal(
            capture,
            output,
            eventListener,
            terminalForwarded,
            runId,
            session.id(),
            traceId,
            request);
        return output;
      }
      SingleRunOutput output = outputOf(record, reply, request);
      forwardTerminal(capture, record, output, eventListener, terminalForwarded, request);
      return output;
    } catch (RuntimeException failure) {
      RunRecord record = findQuietly(runId);
      if (record != null && record.status().isTerminal()) {
        SingleRunOutput output = outputOf(record, "", request);
        forwardTerminal(capture, record, output, eventListener, terminalForwarded, request);
        return output;
      }
      return failAfterAccept(
          runId, session, request, failure, capture, eventListener, terminalForwarded, traceId);
    } finally {
      closeQuietly(subscription);
    }
  }

  /** 受理后的未恢复异常：尽量先收敛运行终态，再返回 FAILED(1)；绝不向上抛给 CLI 兜底。 */
  private SingleRunOutput failAfterAccept(
      String runId,
      Session session,
      SingleRunRequest request,
      RuntimeException failure,
      TerminalCapture capture,
      Consumer<RunEvent> eventListener,
      AtomicBoolean terminalForwarded,
      String traceId) {
    RunRecord record = findQuietly(runId);
    if (record == null || !record.status().isTerminal()) {
      try {
        runCoordinator.fail(runId, failure);
      } catch (RuntimeException ignored) {
        // 行缺失等收敛失败不能覆盖已确定的 FAILED/1 退出语义。
      }
    }
    RunRecord settled = null;
    try {
      settled = settleTerminal(runId);
    } catch (RuntimeException ignored) {
      // 终态不可见时退回 FAILED 视图并保留已知标识。
    }
    if (settled != null && settled.status().isTerminal()) {
      SingleRunOutput output = outputOf(settled, "", request);
      forwardTerminal(capture, settled, output, eventListener, terminalForwarded, request);
      return output;
    }
    SingleRunOutput output =
        failed(
            request.agentName(),
            runId,
            session.id(),
            traceId,
            formatted(SingleRunError.EXECUTION_FAILED, failureMessage(failure)));
    forwardTerminal(
        capture, output, eventListener, terminalForwarded, runId, session.id(), traceId, request);
    return output;
  }

  private SingleRunOutput failed(
      String agent, String runId, String sessionId, String traceId, SingleRunError error) {
    return SingleRunOutput.failed(
        agent, runId, sessionId, traceId, error, 0L, false, clock.instant());
  }

  private static String failureMessage(RuntimeException failure) {
    return failure == null || failure.getMessage() == null ? "执行失败" : failure.getMessage();
  }

  private RunRecord findQuietly(String runId) {
    try {
      return runCoordinator.find(runId).orElse(null);
    } catch (RuntimeException ignored) {
      return null;
    }
  }

  /**
   * 终态收敛：先清掉取消令牌留下的 worker 中断标记，避免 {@code awaitTerminal} 立刻回退到仍是 RUNNING 的旧快照；
   * 随后用令牌/截止时间补迁移，仍未终态时再兜底失败。
   */
  private RunRecord settleTerminal(String runId) {
    boolean interrupted = Thread.interrupted();
    try {
      RunRecord record = runCoordinator.find(runId).orElse(null);
      if (record == null || !record.status().isTerminal()) {
        RunRecord converged = runCoordinator.convergeFromToken(runId);
        if (converged != null) {
          record = converged;
        }
      }
      if (record == null || !record.status().isTerminal()) {
        runCoordinator.fail(runId, new IllegalStateException("运行未进入终态"));
        record = runCoordinator.find(runId).orElse(record);
      }
      return record;
    } finally {
      if (interrupted) {
        Thread.currentThread().interrupt();
      }
    }
  }

  /**
   * 汇总终态视图（055：可选带上费用报告）。
   *
   * <p>费用与 {@code usage} / {@code summary} 共用同一次审计快照：三者若各自查库，并发写入的新行会让「用量为
   * null」与「费用不可计价」对同一次运行给出互相矛盾的结论。
   */
  private SingleRunOutput outputOf(RunRecord record, String reply, SingleRunRequest request) {
    SingleRunUsage usage = null;
    RunSummary summary = null;
    RunCostReport cost = null;
    boolean costRequested = costRequested(request);
    try {
      // 一次读快照同时喂给用量、摘要与费用，保证三者看的是同一批审计行。
      RunAuditReader.RunAuditSnapshot snapshot = runAuditReader.readByRunId(record.runId());
      usage = aggregateUsage(snapshot.llmCalls());
      summary = RunSummary.aggregate(snapshot);
      if (costRequested && costEstimator != null) {
        cost = costEstimator.estimate(record.runId(), snapshot.llmCalls());
      }
    } catch (RuntimeException ignored) {
      // 终态与退出码优先；审计不可用时由 usage / summary / cost 保持 null 明示，不伪造零值。
    }
    return toOutput(record, reply, usage, summary, cost, exitOnPartial(request), version2(request));
  }

  /** v2 事件负载是否追加 outcome：只有显式选择的 json2 / jsonl2 才生效。 */
  private static boolean version2(SingleRunRequest request) {
    return request != null && request.outputFormat() != null && request.outputFormat().isVersion2();
  }

  /** 056：旧格式永不加成部分完成退出码；只有 v2 + 显式开关才生效。 */
  private static boolean exitOnPartial(SingleRunRequest request) {
    return request != null
        && request.outputFormat() != null
        && request.outputFormat().isVersion2()
        && request.exitOnPartialRequested();
  }

  /** 本次请求是否要估算费用：显式开关优先，未指定时取部署默认。 */
  private boolean costRequested(SingleRunRequest request) {
    if (request == null || request.cost() == null) {
      return costEnabledByDefault;
    }
    return request.cost().booleanValue();
  }

  /** JSONL 的唯一终态出口：正常与异常收尾共用，保证 enrich 后的 RUN_TERMINAL 恰好一次。 */
  private void forwardTerminal(
      TerminalCapture capture,
      RunRecord record,
      SingleRunOutput output,
      Consumer<RunEvent> eventListener,
      AtomicBoolean forwarded,
      SingleRunRequest request) {
    if (eventListener == null || !forwarded.compareAndSet(false, true)) {
      return;
    }
    RunEvent terminal = capture.terminal();
    if (terminal == null) {
      terminal = runCoordinator.terminalSnapshot(record);
    }
    eventListener.accept(enrich(terminal, output, version2(request)));
  }

  /** 运行记录不可见时的 JSONL 终态出口：有捕获的终态则复用，否则按已知标识合成唯一 RUN_TERMINAL。 */
  private void forwardTerminal(
      TerminalCapture capture,
      SingleRunOutput output,
      Consumer<RunEvent> eventListener,
      AtomicBoolean forwarded,
      String runId,
      String sessionId,
      String traceId,
      SingleRunRequest request) {
    if (eventListener == null || !forwarded.compareAndSet(false, true)) {
      return;
    }
    RunEvent terminal = capture.terminal();
    if (terminal == null) {
      terminal = syntheticTerminal(runId, sessionId, traceId, output);
    }
    eventListener.accept(enrich(terminal, output, version2(request)));
  }

  private RunEvent syntheticTerminal(
      String runId, String sessionId, String traceId, SingleRunOutput output) {
    Instant finished = output.finishedAt() == null ? clock.instant() : output.finishedAt();
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("status", output.status());
    payload.put("terminalReason", output.error() == null ? null : output.error().code());
    payload.put("errorMessage", output.error() == null ? null : output.error().message());
    payload.put("partialOutputIncomplete", output.partialOutputIncomplete());
    payload.put("finishedAt", finished.toString());
    if (output.summary() != null) {
      // 035：合成终态也带摘要（enrich 会覆盖为同一值，这里保证不依赖 enrich 顺序）。
      payload.put(PAYLOAD_SUMMARY, output.summary());
    }
    return new RunEvent(
        RunIds.newEventId(),
        runId,
        sessionId,
        traceId,
        1L,
        RunEventType.RUN_TERMINAL,
        finished,
        payload);
  }

  private SingleRunOutput toOutput(
      RunRecord record,
      String reply,
      SingleRunUsage usage,
      RunSummary summary,
      RunCostReport cost,
      boolean exitOnPartial,
      boolean version2) {
    RunStatus status = record.status();
    SingleRunExitCode exitCode = SingleRunExitCode.fromStatus(status);
    SingleRunError error = errorOf(record);
    String completedReply = status == RunStatus.COMPLETED ? reply : null;
    Instant accepted = record.acceptedAt();
    Instant finished = record.finishedAt() == null ? clock.instant() : record.finishedAt();
    long durationMs =
        accepted == null ? 0L : Math.max(0L, Duration.between(accepted, finished).toMillis());
    // 056：只有显式选择的 v2 才推导结果详情——旧格式连清单都不读，保证「零额外 IO、零行为变化」。
    SingleRunOutcomeDetail outcome = version2 ? outcomeResolver.resolve(record) : null;
    int exitCodeValue =
        exitOnPartial && outcome.outcome() == SingleRunOutcome.PARTIAL
            ? SingleRunExitCode.PARTIAL.code()
            : exitCode.code();
    return new SingleRunOutput(
        status.name(),
        exitCodeValue,
        record.profileName(),
        record.runId(),
        record.sessionId(),
        record.traceId(),
        completedReply,
        error,
        usage,
        durationMs,
        record.partialOutputIncomplete(),
        finished,
        record.terminalReason(),
        summary,
        cost,
        outcome);
  }

  private SingleRunError errorOf(RunRecord record) {
    RunStatus status = record.status();
    if (status == RunStatus.COMPLETED) {
      return null;
    }
    if (status == RunStatus.TIMED_OUT) {
      return formatted(
          SingleRunError.RUN_TIMED_OUT,
          record.errorMessage() == null ? "运行超过受理时限" : record.errorMessage());
    }
    if (status == RunStatus.CANCELLED) {
      return formatted(
          SingleRunError.RUN_CANCELLED,
          record.errorMessage() == null ? "运行已取消" : record.errorMessage());
    }
    String reason = record.terminalReason();
    String code;
    if (UnattendedInteractionException.REASON_CODE.equals(reason)) {
      code = SingleRunError.UNATTENDED_INTERACTION_UNSUPPORTED;
    } else if (SingleRunError.MODEL_CAPABILITY_VIOLATION.equals(reason)) {
      code = SingleRunError.MODEL_CAPABILITY_VIOLATION;
    } else if (BudgetExceededException.ERROR_CODE.equals(reason)) {
      code = BudgetExceededException.ERROR_CODE;
    } else if (com.sableos.core.context.ContextRuleFileTooLargeException.ERROR_CODE.equals(
        reason)) {
      // 046：规则文件超限是配置类可读失败，沿用稳定错误码（与 Web 400 同一口径）。
      code = com.sableos.core.context.ContextRuleFileTooLargeException.ERROR_CODE;
    } else if (RunCoordinator.REASON_INTERNAL_ERROR.equals(reason)) {
      code = SingleRunError.EXECUTION_FAILED;
    } else {
      code = SingleRunError.PROVIDER_FAILURE;
    }
    return formatted(code, record.errorMessage() == null ? "运行失败" : record.errorMessage());
  }

  private RunEvent enrich(RunEvent terminal, SingleRunOutput output, boolean version2) {
    Map<String, Object> payload = new LinkedHashMap<>(terminal.payload());
    payload.put("reply", output.reply());
    payload.put("usage", output.usage());
    // 035：摘要随唯一 RUN_TERMINAL 一起下发，JSONL 消费方无需再查审计接口。
    // 协调器已带 summary 时保留它（同一 runId 同一口径），避免把已序列化的 Map 再覆盖一层。
    if (!payload.containsKey(PAYLOAD_SUMMARY) && output.summary() != null) {
      payload.put(PAYLOAD_SUMMARY, output.summary());
    }
    payload.put("durationMs", output.durationMs());
    payload.put("exitCode", output.exitCode());
    payload.put("error", output.error());
    // 056：只有显式选择的 v2 才追加 outcome；旧 JSONL 的 payload 键集合逐字节不变。
    if (version2 && output.outcome() != null) {
      payload.put(PAYLOAD_OUTCOME, output.outcome());
    }
    return new RunEvent(
        terminal.eventId(),
        terminal.runId(),
        terminal.sessionId(),
        terminal.traceId(),
        terminal.seq(),
        terminal.type(),
        terminal.timestamp(),
        payload);
  }

  /**
   * 三态用量汇总。
   *
   * <p>{@code llmCallCount} 统计全部模型调用（含失败尝试）；token 指标只对成功调用求和。任一成功调用缺少某指标时，该指标整体为 null 并进入 {@code
   * missingFields}，显式零保留为 0。
   *
   * @param calls 归属同一 runId 的模型审计
   * @return 固定字段顺序的三态用量
   */
  public static SingleRunUsage aggregateUsage(List<RunAuditReader.LlmCallAuditRecord> calls) {
    List<RunAuditReader.LlmCallAuditRecord> records = calls == null ? List.of() : calls;
    int count = records.size();
    List<Usage> successful = new ArrayList<>();
    for (RunAuditReader.LlmCallAuditRecord call : records) {
      if (call != null && call.success() && call.usage() != null) {
        successful.add(call.usage());
      } else if (call != null && call.success()) {
        successful.add(new Usage(null, null, null, null, null));
      }
    }
    Integer prompt = sum(successful, 0);
    Integer completion = sum(successful, 1);
    Integer total = sum(successful, 2);
    Integer cacheRead = sum(successful, 3);
    Integer cacheWrite = sum(successful, 4);
    List<Integer> values =
        java.util.Arrays.asList(prompt, completion, total, cacheRead, cacheWrite);
    List<String> missing = new ArrayList<>();
    for (int index = 0; index < values.size(); index++) {
      if (values.get(index) == null) {
        missing.add(TOKEN_FIELDS.get(index));
      }
    }
    return new SingleRunUsage(prompt, completion, total, cacheRead, cacheWrite, count, missing);
  }

  private static Integer sum(List<Usage> successful, int metric) {
    if (successful.isEmpty()) {
      return null;
    }
    long sum = 0L;
    for (Usage usage : successful) {
      Integer value = metricValue(usage, metric);
      if (value == null || value < 0) {
        return null;
      }
      sum += value;
      if (sum > Integer.MAX_VALUE) {
        return null;
      }
    }
    return (int) sum;
  }

  private static Integer metricValue(Usage usage, int metric) {
    return switch (metric) {
      case 0 -> usage.promptTokens();
      case 1 -> usage.completionTokens();
      case 2 -> usage.totalTokens();
      case 3 -> usage.cacheReadTokens();
      case 4 -> usage.cacheWriteTokens();
      default -> null;
    };
  }

  /**
   * 051：把点名集合写入本轮运行上下文；运行上下文缺失（无协调器上下文）时静默跳过——此时也不会有人读它。
   *
   * <p>写的是<b>副本</b>（{@code RunContext} 内部再 {@code List.copyOf}），调用方之后修改原列表不会影响本轮提示。
   */
  private static void markSelectedSkills(List<String> selectedSkills) {
    if (selectedSkills == null || selectedSkills.isEmpty()) {
      return;
    }
    RunContext context = RunContext.current();
    if (context != null) {
      context.selectedSkills(selectedSkills);
    }
  }

  private SingleRunOutput rejected(String agent, String code, String message) {
    return SingleRunOutput.rejected(agent, formatted(code, message), clock.instant());
  }

  private SingleRunError formatted(String code, String message) {
    String text = sanitizer.sanitize(message == null ? "" : message).text();
    text = text.replaceAll("[\r\n]", "_");
    if (text.length() > ERROR_LIMIT) {
      text = text.substring(0, ERROR_LIMIT);
    }
    return new SingleRunError(code, text);
  }

  private String safeDetail(String value) {
    return value == null ? "" : sanitizer.sanitizeForLog(value);
  }

  private static void closeQuietly(AutoCloseable closeable) {
    if (closeable == null) {
      return;
    }
    try {
      closeable.close();
    } catch (Exception ignored) {
      // 订阅/回调摘除失败不改变运行终态。
      LOG.debug("运行收尾清理失败（不影响终态）：type={}", ignored.getClass().getSimpleName());
    }
  }

  /** 终态事件先截留，待运行返回并补齐 reply/usage 后由服务转发，确保 JSONL 唯一且最后。 */
  private static final class TerminalCapture implements RunEventSubscriber {

    private final Consumer<RunEvent> downstream;
    private volatile RunEvent terminal;

    private TerminalCapture(Consumer<RunEvent> downstream) {
      this.downstream = downstream;
    }

    private RunEvent terminal() {
      return terminal;
    }

    @Override
    public boolean offer(RunEvent event) {
      if (event != null && event.type() != null && event.type().isTerminal()) {
        terminal = event;
        return true;
      }
      if (downstream != null && event != null) {
        downstream.accept(event);
      }
      return true;
    }

    @Override
    public void closeOnOverflow() {
      // 同步转发不排队，不存在溢出。
    }

    @Override
    public void close() {
      // 无需清理。
    }
  }
}
