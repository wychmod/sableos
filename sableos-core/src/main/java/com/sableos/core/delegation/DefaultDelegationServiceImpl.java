package com.sableos.core.delegation;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.core.agent.AgentService;
import com.sableos.core.filechange.CreateTaskWorkspaceCommand;
import com.sableos.core.filechange.TaskWorkspace;
import com.sableos.core.filechange.TaskWorkspaceService;
import com.sableos.core.filechange.TaskWorkspaceType;
import com.sableos.core.interaction.InteractionService;
import com.sableos.core.profile.Profile;
import com.sableos.core.profile.ProfileContext;
import com.sableos.core.profile.ProfileRegistry;
import com.sableos.core.provider.Usage;
import com.sableos.core.run.CancellationToken;
import com.sableos.core.run.RunAuditReader;
import com.sableos.core.run.RunContext;
import com.sableos.core.run.RunCoordinator;
import com.sableos.core.run.RunIds;
import com.sableos.core.run.RunMode;
import com.sableos.core.run.RunRecord;
import com.sableos.core.run.RunStatus;
import com.sableos.core.run.RuntimeContextSnapshot;
import com.sableos.core.security.AccessAuthorizer;
import com.sableos.core.security.Principal;
import com.sableos.core.security.PrincipalContext;
import com.sableos.core.security.PrincipalType;
import com.sableos.core.security.RunAction;
import com.sableos.core.security.SensitiveDataSanitizer;
import com.sableos.core.security.SessionAction;
import com.sableos.core.session.MessageRole;
import com.sableos.core.session.Session;
import com.sableos.core.session.SessionManager;
import com.sableos.core.session.SessionMessage;
import com.sableos.core.tool.SableTool;
import com.sableos.core.tool.SideEffectClass;
import com.sableos.core.tool.ToolCatalog;
import com.sableos.core.tool.ToolGrant;
import com.sableos.core.trace.TraceContext;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 受控子 Agent 委派主编排（v1：同 Agent、只读、同步、depth = 1）。
 *
 * <p>关键不变量：
 *
 * <ul>
 *   <li><b>幂等零额外执行</b>：{@code child_run_id} 由调用方先确定，工单行是唯一裁决点；命中既有行时子会话 / 子运行尚未创建。
 *   <li><b>单终态</b>：工单只经 {@code transitionToTerminal} 的条件 CAS 进入终态，重复取消 / 迟到超时不会写第二条终态。
 *   <li><b>预算不双计</b>：同步委派期间父运行 {@code pauseForChild}，子运行活跃时间经 {@code resumeFromChild} 并入父预算；022
 *       等人期两侧都不计时。
 *   <li><b>跨线程显式传播</b>：子虚拟线程经 {@link RuntimeContextSnapshot} 安装上下文，禁 {@code
 *       InheritableThreadLocal}、禁第二个 {@code TaskDecorator}。
 *   <li><b>授权交集</b>：子运行 {@code ToolGrant} 只含 {@link DelegationGrant#effectiveTools()}，运行期仍逐次过 021
 *       {@code ToolAuthorizationService}。
 *   <li><b>写入门禁（{@code parallel-write-enabled}）</b>：关闭时工单恒为只读，不分配任务工作区；开启时每张工单在落单前先分配 025 任务工作区，把
 *       {@code workspaceId} 写进 {@link DelegationGrant} 与 {@code WorkOrder}，并在子线程以 {@link
 *       RuntimeContextSnapshot} 安装该工作区。含写工具却拿不到工作区即拒绝， 绝不让写工具在无目录隔离的情况下执行。
 * </ul>
 */
public final class DefaultDelegationServiceImpl
    implements DelegationService, ChildInteractionRouter, DelegationContinuationIndex {

  private static final Logger LOG = LoggerFactory.getLogger(DefaultDelegationServiceImpl.class);

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final long POLL_INTERVAL_MS = 20L;

  /** 子运行已终态后，等待子线程发布答复的有限窗口。 */
  private static final long CHILD_REPLY_GRACE_MS = 2_000L;

  private static final int MAX_EXITED_ROUNDS = 150;
  private static final int TITLE_LIMIT = 255;
  private static final int ERROR_LIMIT = 512;
  private static final String ENTRY_POINT = "delegation";
  private static final String ORIGIN_CHILD_WORK_ORDER = "CHILD_WORK_ORDER";
  private static final String CHILD_THREAD_PREFIX = "sableos-delegation-";
  private static final String ARCHIVED = "archived";

  private final ProfileRegistry profileRegistry;
  private final SessionManager sessionManager;
  private final AgentService agentService;
  private final RunCoordinator runCoordinator;
  private final WorkOrderStore workOrderStore;
  private final ToolCatalog toolCatalog;
  private final DelegationSettings settings;
  private final DelegationQuotaManager quotaManager;
  private final RunAuditReader auditReader;
  private final AccessAuthorizer authorizer;
  private final InteractionService interactionService;
  private final SensitiveDataSanitizer sanitizer;
  private final Clock clock;
  private final TaskWorkspaceService taskWorkspaceService;

  /**
   * 054：续派候选的运行期内存索引（父会话 → 最近一次可续派的工单）。
   *
   * <p>有界、启动不预热、索引缺失即回查数据库——数据库（{@code work_orders}）始终是事实源，索引只是少一次查询。
   */
  private final ConcurrentMap<String, ContinuationView> continuationIndex =
      new ConcurrentHashMap<>();

  private final ConcurrentMap<String, ChildLink> activeChildren = new ConcurrentHashMap<>();

  /** 054 索引容量上限：超限即整体丢弃（数据库是事实源，重建成本只是一次查询）。 */
  private static final int MAX_CONTINUATION_INDEX_ENTRIES = 512;

  /**
   * 无 025 任务工作区的装配（工单恒为只读；{@code parallel-write-enabled=true} 时任何写工具交集都会被拒）。
   *
   * <p>保留这个重载是为了让只读部署与既有测试不必构造工作区服务——生产装配一律使用带 {@link TaskWorkspaceService} 的 14 参构造。
   */
  public DefaultDelegationServiceImpl(
      ProfileRegistry profileRegistry,
      SessionManager sessionManager,
      AgentService agentService,
      RunCoordinator runCoordinator,
      WorkOrderStore workOrderStore,
      ToolCatalog toolCatalog,
      DelegationSettings settings,
      DelegationQuotaManager quotaManager,
      RunAuditReader auditReader,
      AccessAuthorizer authorizer,
      InteractionService interactionService,
      SensitiveDataSanitizer sanitizer,
      Clock clock) {
    this(
        profileRegistry,
        sessionManager,
        agentService,
        runCoordinator,
        workOrderStore,
        toolCatalog,
        settings,
        quotaManager,
        auditReader,
        authorizer,
        interactionService,
        sanitizer,
        clock,
        null);
  }

  /**
   * @param taskWorkspaceService 025 任务工作区服务；{@code null} 表示本次装配不具备工作区能力（写入门禁开启时写工单一律被拒）
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "编排服务持有这些单例/端口（ProfileRegistry、SessionManager、RunCoordinator、WorkOrderStore 等），"
              + "与 AgentService / ToolExecutor 既有装配口径一致；无按请求新建的短生命周期状态可被外部别名篡改。")
  public DefaultDelegationServiceImpl(
      ProfileRegistry profileRegistry,
      SessionManager sessionManager,
      AgentService agentService,
      RunCoordinator runCoordinator,
      WorkOrderStore workOrderStore,
      ToolCatalog toolCatalog,
      DelegationSettings settings,
      DelegationQuotaManager quotaManager,
      RunAuditReader auditReader,
      AccessAuthorizer authorizer,
      InteractionService interactionService,
      SensitiveDataSanitizer sanitizer,
      Clock clock,
      TaskWorkspaceService taskWorkspaceService) {
    this.profileRegistry = profileRegistry;
    this.sessionManager = sessionManager;
    this.agentService = agentService;
    this.runCoordinator = runCoordinator;
    this.workOrderStore = workOrderStore;
    this.toolCatalog = toolCatalog;
    this.settings = settings;
    this.quotaManager = quotaManager;
    this.auditReader = auditReader;
    this.authorizer = authorizer;
    this.interactionService = interactionService;
    this.sanitizer = sanitizer;
    this.clock = clock;
    this.taskWorkspaceService = taskWorkspaceService;
  }

  // ---------------------------------------------------------------- 派发

  @Override
  public WorkOrderOutcome dispatch(WorkOrderRequest request) {
    Objects.requireNonNull(request, "request 不能为空");
    RunContext parentContext = requireParentContext();
    Profile parent = ProfileContext.current();
    DelegationPolicy.requireEnabled(parent, settings);
    String parentRunId = parentContext.runId();
    List<String> ancestors =
        DelegationPolicy.ancestorChain(workOrderStore, parentRunId, settings.maxDepth() + 1);
    DelegationPolicy.requireDepth(ancestors.size(), settings);
    DelegationPolicy.requireMode(request, settings);

    DispatchPlan plan = plan(request, parent, parentContext);
    Optional<WorkOrder> existing = findByKey(parentRunId, plan.idempotencyKey());
    if (existing.isPresent()) {
      // 重放必须零副作用：命中既有工单时不再查父会话、不再分配新的任务工作区。
      return replay(existing.get(), plan.fingerprint());
    }

    Session parentSession =
        sessionManager
            .get(parentContext.sessionId())
            .orElseThrow(() -> new IllegalStateException("父会话不存在：" + parentContext.sessionId()));
    DelegationQuotaManager.requireWorkOrderQuota(workOrderStore, parent, parentRunId, settings);
    long remainingBudgetMs = runCoordinator.remainingActiveBudgetMs(parentRunId);
    String workOrderId = WorkOrderIds.newWorkOrderId();
    String childRunId = RunIds.newRunId();
    // 054：续派沿用来源工单的子会话，不新派生、也不分配新的任务工作区（来源工单必须只读）。
    ContinuationTarget continuation =
        request.isContinuation() ? resolveContinuation(request, parentSession, plan) : null;
    // 写工单在落单前先拿到任务工作区：工作区行的 workOrderId / runId 必须与工单行一致，
    // 否则子运行期 ToolExecutor 按 runId 找不到它。
    TaskWorkspace workspace =
        continuation == null
            ? allocateWorkspace(plan, parentSession, parentContext, workOrderId, childRunId)
            : null;
    DispatchPlan boundPlan = withWorkspace(plan, workspace);
    WorkOrder candidate =
        buildCandidate(
            request,
            parent,
            boundPlan,
            parentSession,
            parentRunId,
            ancestors.size() + 1,
            remainingBudgetMs,
            workOrderId,
            childRunId,
            continuation);

    WorkOrderStore.CreateResult created = workOrderStore.createOrGetExisting(candidate);
    if (!created.created()) {
      if (workspace != null) {
        // 并发同键派发：本方的任务工作区没有对应工单行，若留在库里会变成无人清理的孤儿目录。
        // 025 的清理门禁只管「谁都不能删运行中的目录」，管不到「行已落库但从未被语义使用」。
        discardWorkspace(workspace);
      }
      return replay(created.workOrder(), plan.fingerprint());
    }
    return runWithPermit(
        created.workOrder(), parentSession, boundPlan, parentContext, request, remainingBudgetMs);
  }

  private RunContext requireParentContext() {
    RunContext parentContext = RunContext.current();
    if (parentContext == null) {
      throw new DelegationConflictException(
          DelegationRejectionReason.DELEGATION_DISABLED, "委派必须在运行上下文内发起");
    }
    CancellationToken parentToken = parentContext.cancellationToken();
    if (parentToken != null && parentToken.isCancelled()) {
      throw new DelegationConflictException(
          DelegationRejectionReason.PARENT_RUN_CANCELLED, "父运行已取消，停止派发新工单");
    }
    return parentContext;
  }

  /**
   * 解析目标 Agent、交互能力、三方交集授权与幂等键。
   *
   * <p>「工作区能力是否可用」只看服务装配（不查父会话），这样幂等重放路径不必先查会话就能算出同一个指纹；真正的属主在 {@link #allocateWorkspace} 落单前解析一次。
   */
  private DispatchPlan plan(WorkOrderRequest request, Profile parent, RunContext parentContext) {
    String targetName =
        (request.targetProfileName() == null || request.targetProfileName().isBlank())
            ? parent.name()
            : request.targetProfileName().trim();
    Profile target = profileRegistry.get(targetName);
    Profile.DelegationTargetRule rule =
        DelegationPolicy.requireTarget(parent, request.targetProfileName(), target, settings);
    boolean interactive =
        parentContext.interactiveEnabled() && parent.delegation().allowInteraction();
    boolean workspaceAvailable = taskWorkspaceService != null;
    DelegationGrant grant =
        DelegationPolicy.resolveGrant(
            parent, target, rule, request, toolCatalog, interactive, settings, workspaceAvailable);
    String fingerprint = fingerprint(request, targetName);
    String idempotencyKey =
        (request.idempotencyKey() == null || request.idempotencyKey().isBlank())
            ? "auto-" + fingerprint
            : request.idempotencyKey().trim();
    return new DispatchPlan(target, grant, interactive, fingerprint, idempotencyKey, null);
  }

  /** 申请并发槽位并执行；槽位不足时把已落库工单收敛为失败终态（零子运行、零额外执行）。 */
  private WorkOrderOutcome runWithPermit(
      WorkOrder workOrder,
      Session parentSession,
      DispatchPlan plan,
      RunContext parentContext,
      WorkOrderRequest request,
      long remainingBudgetMs) {
    try (DelegationQuotaManager.Permit permit =
        quotaManager.acquire(workOrder.parentRunId(), Math.max(0L, remainingBudgetMs))) {
      return execute(
          workOrder,
          parentSession,
          plan.target(),
          parentContext,
          plan.grant(),
          plan.interactive(),
          request,
          plan.workspace());
    } catch (DelegationConflictException conflict) {
      workOrderStore.transitionToTerminal(
          workOrder.workOrderId(),
          WorkOrderStatus.FAILED,
          null,
          truncate(conflict.getMessage(), ERROR_LIMIT),
          0L,
          null,
          null,
          null,
          clock.instant());
      throw conflict;
    }
  }

  /** 派发计划：目标、授权快照、交互能力、幂等标识与（可选）任务工作区。 */
  private record DispatchPlan(
      Profile target,
      DelegationGrant grant,
      boolean interactive,
      String fingerprint,
      String idempotencyKey,
      TaskWorkspace workspace) {}

  /** 把已分配的工作区绑进授权快照（只读工单传 null，原样返回）。 */
  private DispatchPlan withWorkspace(DispatchPlan plan, TaskWorkspace workspace) {
    if (workspace == null) {
      return plan;
    }
    DelegationGrant grant = plan.grant();
    DelegationGrant bound =
        new DelegationGrant(
            grant.parentProfileName(),
            grant.targetProfileName(),
            grant.parentDelegatableTools(),
            grant.targetProfileTools(),
            grant.requestedTools(),
            grant.effectiveTools(),
            grant.allowedDataFields(),
            grant.readOnlyEnforced(),
            grant.interactionAllowed(),
            workspace.workspaceId());
    return new DispatchPlan(
        plan.target(),
        bound,
        plan.interactive(),
        plan.fingerprint(),
        plan.idempotencyKey(),
        workspace);
  }

  /** 组装待落库的工单行（CREATED）。子运行 / 子会话标识在此先确定，幂等冲突时零子运行、零额外执行。 */
  private WorkOrder buildCandidate(
      WorkOrderRequest request,
      Profile parent,
      DispatchPlan plan,
      Session parentSession,
      String parentRunId,
      int depth,
      long remainingBudgetMs,
      String workOrderId,
      String childRunId,
      ContinuationTarget continuation) {
    Profile target = plan.target();
    DelegationGrant grant = plan.grant();
    // 054：续派必须复用来源工单的子会话（同一 S 对应多张工单）；首次派工仍按 023 的公式派生。
    String childSessionId =
        continuation == null
            ? SessionManager.childSessionId(
                parentSession.channel(), parentSession.userId(), target.name(), workOrderId)
            : continuation.childSessionId();
    Map<String, Object> taskData =
        DelegationPolicy.filterTaskData(request.taskData(), grant.allowedDataFields());
    Instant now = clock.instant();
    return new WorkOrder(
        workOrderId,
        parentRunId,
        parentSession.id(),
        childRunId,
        childSessionId,
        plan.idempotencyKey(),
        plan.fingerprint(),
        parent.name(),
        target.name(),
        request.mode(),
        depth,
        parentSession.ownerPrincipalId(),
        TraceContext.traceId(),
        title(request.taskTitle()),
        taskInputJson(request.taskPrompt(), taskData),
        List.copyOf(new TreeSet<>(grant.effectiveTools())),
        plan.workspace() == null ? null : plan.workspace().workspaceId(),
        request.mode() == DelegationMode.ASYNC ? request.asyncBudgetMs() : remainingBudgetMs,
        WorkOrderStatus.CREATED,
        null,
        null,
        0L,
        null,
        null,
        null,
        now,
        null,
        null,
        now,
        continuation == null ? null : continuation.sourceWorkOrderId());
  }

  // ---------------------------------------------------------------- 054 续派

  /**
   * 续派解析结果：来源工单标识 + 复用的子会话。
   *
   * @param sourceWorkOrderId 被续派的上一张工单
   * @param childSessionId 原子子会话（本次追问在同一会话上追加）
   */
  private record ContinuationTarget(String sourceWorkOrderId, String childSessionId) {}

  /**
   * 校验续派来源并解析出要复用的子会话。
   *
   * <p>fail-closed：任一条件不成立都拒绝，绝不退化成「悄悄新开工单」——那会让主 Agent 以为在追问，实际拿到一个没有上文的新会话。 拒绝原因走 {@link
   * ContinuationRejectionReason}。
   *
   * <p>串行：同一子会话的并发追问不在这里拒绝，而是由 {@link AgentService} 的会话条纹锁排队——后者拿到锁后 先 {@code refreshFromStore}
   * 再追加，因此两条追问必然按取锁顺序串行落历史。这里绝不另造第二把会话锁。
   */
  private ContinuationTarget resolveContinuation(
      WorkOrderRequest request, Session parentSession, DispatchPlan plan) {
    String sourceId = request.sourceWorkOrderId();
    WorkOrder source =
        workOrderStore
            .findById(sourceId)
            .orElseThrow(
                () ->
                    continuationRejected(
                        ContinuationRejectionReason.SOURCE_NOT_FOUND, "来源工单不存在：" + sourceId));
    if (!source.parentSessionId().equals(parentSession.id())) {
      throw continuationRejected(
          ContinuationRejectionReason.SOURCE_SESSION_MISMATCH, "来源工单不属于当前主会话，不能据此续派");
    }
    requireSameOwner(source, parentSession);
    if (source.status() != WorkOrderStatus.COMPLETED) {
      throw continuationRejected(
          ContinuationRejectionReason.SOURCE_NOT_COMPLETED,
          "来源工单状态为 " + source.status() + "，只有 COMPLETED 的只读工单才能续派");
    }
    if (!isReadOnlyWorkOrder(source)) {
      throw continuationRejected(
          ContinuationRejectionReason.SOURCE_NOT_READ_ONLY, "来源工单含写工具，只读续派不适用");
    }
    requireSourceToolsStillGranted(source, plan);
    if (!source.targetProfileName().equals(plan.target().name())) {
      throw continuationRejected(
          ContinuationRejectionReason.TARGET_PROFILE_MISMATCH,
          "续派目标 Agent 必须与来源工单一致：" + source.targetProfileName());
    }
    Session childSession =
        sessionManager
            .get(source.childSessionId())
            .orElseThrow(
                () ->
                    continuationRejected(
                        ContinuationRejectionReason.CHILD_SESSION_UNUSABLE,
                        "来源工单的子会话不存在：" + source.childSessionId()));
    if (ARCHIVED.equals(childSession.status())) {
      throw continuationRejected(
          ContinuationRejectionReason.CHILD_SESSION_UNUSABLE, "来源工单的子会话已归档，不能续派");
    }
    return new ContinuationTarget(source.workOrderId(), source.childSessionId());
  }

  /**
   * 撤权 fail-closed：来源工单当时拿到的每个工具，本轮重新计算的三方交集里必须仍然都在。
   *
   * <p>少一个就拒绝，而不是「用剩下的工具接着跑」——主 Agent 会以为上下文权限没变，实际上一半材料已取不到； 按待办的口径，这种情况应改走新开工单流程（重新协商授权）。
   */
  private static void requireSourceToolsStillGranted(WorkOrder source, DispatchPlan plan) {
    Set<String> current = plan.grant().effectiveTools();
    for (String tool : source.grantedTools()) {
      if (!current.contains(tool)) {
        throw continuationRejected(
            ContinuationRejectionReason.SOURCE_GRANT_REVOKED,
            "来源工单的工具授权已失效（" + tool + "），续派必须重新协商授权");
      }
    }
  }

  /** 来源工单的属主必须与当前父会话一致（有属主时）；否则其他主体可借工单编号读到别人的历史。 */
  private static void requireSameOwner(WorkOrder source, Session parentSession) {
    String sourceOwner = source.ownerPrincipalId();
    String currentOwner = parentSession.ownerPrincipalId();
    if (sourceOwner != null
        && !sourceOwner.isBlank()
        && currentOwner != null
        && !currentOwner.isBlank()
        && !sourceOwner.equals(currentOwner)) {
      throw continuationRejected(
          ContinuationRejectionReason.SOURCE_OWNER_MISMATCH, "来源工单属于其他主体，不能续派");
    }
  }

  /** 只读判定：来源工单的授权快照不含任何写工具。 */
  private boolean isReadOnlyWorkOrder(WorkOrder source) {
    for (String name : source.grantedTools()) {
      SableTool tool = toolCatalog == null ? null : toolCatalog.find(name);
      if (tool == null) {
        // 目录里已不存在的工具无法确认只读性：fail-closed，按不可续派处理。
        return false;
      }
      if (!tool.executionAttributes().readOnly()
          || tool.executionAttributes().sideEffectClass() != SideEffectClass.READ_ONLY) {
        return false;
      }
    }
    return true;
  }

  private static DelegationConflictException continuationRejected(
      ContinuationRejectionReason detail, String message) {
    return new DelegationConflictException(
        DelegationRejectionReason.CONTINUATION_NOT_ELIGIBLE, detail, message);
  }

  private WorkOrderOutcome execute(
      WorkOrder workOrder,
      Session parentSession,
      Profile target,
      RunContext parentContext,
      DelegationGrant grant,
      boolean interactive,
      WorkOrderRequest request,
      TaskWorkspace workspace) {
    String parentRunId = workOrder.parentRunId();
    String childRunId = workOrder.childRunId();
    Instant startedAt = clock.instant();
    ToolGrant childGrant =
        new ToolGrant(Set.copyOf(grant.effectiveTools()), Set.of(), Set.of(), Set.of());
    Session childSession =
        openChildRun(workOrder, parentSession, target, interactive, parentContext, childGrant);
    RunContext childContext = runCoordinator.context(childRunId);
    workOrderStore.markRunning(workOrder.workOrderId(), startedAt, startedAt);

    AutoCloseable cascade = registerCascade(parentContext, childContext, workOrder);
    ChildLink link = new ChildLink(parentRunId, workOrder.workOrderId(), interactive);
    activeChildren.put(childRunId, link);
    boolean paused = runCoordinator.pauseForChild(parentRunId);
    long childActiveMs = 0L;
    try {
      CountDownLatch done = new CountDownLatch(1);
      AtomicReference<String> reply = new AtomicReference<>("");
      startChild(
          childSession,
          target,
          childContext,
          childTaskPrompt(request.taskPrompt()),
          reply,
          done,
          workspace);
      childActiveMs = awaitChild(parentRunId, childRunId, parentContext, done, link);
      return finish(workOrder, childSession, reply.get(), childActiveMs);
    } finally {
      activeChildren.remove(childRunId);
      closeQuietly(cascade);
      if (paused) {
        runCoordinator.resumeFromChild(parentRunId, childActiveMs);
      }
    }
  }

  /**
   * 建立子会话与子运行；任一步失败都把工单收敛为失败终态，避免永久停在 CREATED 占用配额。
   *
   * <p>052 抽自 {@code execute}，仅为满足 P3C 方法长度门槛，顺序与语义不变。
   *
   * <p>054：续派工单（{@code sourceWorkOrderId != null}）**复用**来源工单的子会话，从存储读回它的历史再追加本次追问； 首次派工仍走 023 的
   * {@code createChildSession}。两条路径都登记新的 {@code childRunId}。
   */
  private Session openChildRun(
      WorkOrder workOrder,
      Session parentSession,
      Profile target,
      boolean interactive,
      RunContext parentContext,
      ToolGrant childGrant) {
    String parentRunId = workOrder.parentRunId();
    try {
      Session childSession =
          workOrder.sourceWorkOrderId() == null
              ? sessionManager.createChildSession(
                  parentSession.channel(),
                  parentSession.userId(),
                  target.name(),
                  workOrder.workOrderId(),
                  parentSession.ownerPrincipalId(),
                  parentSession.visibility())
              : reopenContinuationSession(workOrder);
      long budgetMs =
          workOrder.budgetMs() == null
              ? runCoordinator.remainingActiveBudgetMs(parentRunId)
              : workOrder.budgetMs();
      runCoordinator.accept(
          new RunCoordinator.Request(
              childSession.id(),
              target.name(),
              ENTRY_POINT,
              RunMode.NORMAL,
              parentSession.ownerPrincipalId(),
              workOrder.traceId(),
              Duration.ofMillis(Math.max(1L, budgetMs)),
              parentRunId,
              interactive,
              parentContext.waitTimeout(),
              parentContext.interactionPolicy()),
          workOrder.childRunId(),
          childGrant);
      return childSession;
    } catch (RuntimeException error) {
      workOrderStore.transitionToTerminal(
          workOrder.workOrderId(),
          WorkOrderStatus.FAILED,
          null,
          truncate(safe(error.getMessage()), ERROR_LIMIT),
          0L,
          null,
          null,
          null,
          clock.instant());
      throw error;
    }
  }

  /**
   * 将续派工单绑定到来源工单的子会话上（加载历史，不改写历史）。
   *
   * <p>这里的结果会交给 {@link AgentService#process}，它在会话锁内再 {@code refreshFromStore} 一次：
   * 并发续派谁先拿到锁谁先追加，后者读到已经追加好的完整历史，因此两条追问天然串行落历史。
   */
  private Session reopenContinuationSession(WorkOrder workOrder) {
    return sessionManager
        .get(workOrder.childSessionId())
        .orElseThrow(
            () ->
                continuationRejected(
                    ContinuationRejectionReason.CHILD_SESSION_UNUSABLE,
                    "续派时子会话已不可用：" + workOrder.childSessionId()));
  }

  private void startChild(
      Session childSession,
      Profile target,
      RunContext childContext,
      String taskPrompt,
      AtomicReference<String> reply,
      CountDownLatch done,
      TaskWorkspace workspace) {
    RuntimeContextSnapshot snapshot =
        new RuntimeContextSnapshot(
            TraceContext.snapshot(),
            target,
            target.name(),
            PrincipalContext.currentOrNull(),
            childContext,
            workspace);
    Thread.ofVirtual()
        .name(CHILD_THREAD_PREFIX + childSession.id())
        .start(
            () -> {
              try (RuntimeContextSnapshot.Scope ignored = snapshot.openInCurrentThread()) {
                reply.set(agentService.process(childSession, taskPrompt));
              } catch (RuntimeException error) {
                // 终态由 AgentService / RunCoordinator 收敛，这里只保留可读原因供工单摘要兜底。
                LOG.info(
                    "委派子运行异常收敛：session={} reason={}",
                    safe(childSession.id()),
                    safe(error.getMessage()));
              } finally {
                done.countDown();
              }
            });
  }

  /** 父线程等待子运行：活跃时间按子运行「非等待且非终态」的时段累计，022 等人期两侧都不计时；子进入等待时父同步进入关联等待。 */
  private long awaitChild(
      String parentRunId,
      String childRunId,
      RunContext parentContext,
      CountDownLatch done,
      ChildLink link) {
    long childActiveMs = 0L;
    Instant last = clock.instant();
    boolean parentWaiting = false;
    String waitingRequestId = null;
    int exitedRounds = 0;
    while (true) {
      RunRecord record = runCoordinator.find(childRunId).orElse(null);
      boolean terminal = record == null || record.status().isTerminal();
      boolean childWaiting = !terminal && runCoordinator.isWaiting(childRunId);
      Instant now = clock.instant();
      if (!terminal && !childWaiting) {
        childActiveMs += Math.max(0L, now.toEpochMilli() - last.toEpochMilli());
      }
      last = now;
      link.activeMs().set(childActiveMs);
      if (childWaiting && !parentWaiting) {
        waitingRequestId = record.waitingRequestId();
        onChildWaiting(childRunId, waitingRequestId);
        parentWaiting = true;
      } else if (!childWaiting && parentWaiting) {
        onChildResumed(childRunId, waitingRequestId);
        parentWaiting = false;
        waitingRequestId = null;
      }
      if (terminal) {
        if (parentWaiting) {
          onChildResumed(childRunId, waitingRequestId);
        }
        // 子运行先写终态、子线程后发布答复：必须等子线程把 reply 落地，
        // 否则 finish() 会读到空摘要（慢机器上必然复现），父会话拿不到回传结果。
        awaitChildThreadExit(done);
        return childActiveMs;
      }
      if (done.getCount() == 0L && !childWaiting) {
        // 子线程已退出但记录尚未可见终态：给有限轮次让 RunCoordinator 收敛，超限则主动取消，避免父线程永久持锁。
        exitedRounds++;
        if (exitedRounds > MAX_EXITED_ROUNDS) {
          LOG.info(
              "子线程已退出但运行未收敛，主动取消：parentRun={} childRun={}", safe(parentRunId), safe(childRunId));
          try {
            runCoordinator.cancel(childRunId);
          } catch (RuntimeException error) {
            LOG.info("取消未收敛子运行失败：reason={}", safe(error.getMessage()));
          }
        }
        sleep(POLL_INTERVAL_MS);
        continue;
      }
      exitedRounds = 0;
      CancellationToken parentToken = parentContext.cancellationToken();
      if (parentToken != null && parentToken.isCancelled()) {
        LOG.info("父运行已取消，等待子运行收敛：parentRun={} childRun={}", safe(parentRunId), safe(childRunId));
      }
      sleep(POLL_INTERVAL_MS);
    }
  }

  private WorkOrderOutcome finish(
      WorkOrder workOrder, Session childSession, String reply, long childActiveMs) {
    Instant now = clock.instant();
    RunRecord childRun = runCoordinator.find(workOrder.childRunId()).orElse(null);
    WorkOrderStatus terminal = toWorkOrderStatus(childRun);
    String summary = summarize(childSession, reply);
    String error = errorMessage(childRun);
    int[] usage = usageOf(workOrder.childRunId());
    workOrderStore.transitionToTerminal(
        workOrder.workOrderId(),
        terminal,
        terminal == WorkOrderStatus.COMPLETED ? summary : null,
        error,
        childActiveMs,
        usage[0] < 0 ? null : usage[0],
        usage[1] < 0 ? null : usage[1],
        usage[2] < 0 ? null : usage[2],
        now);
    WorkOrder finalOrder = workOrderStore.findById(workOrder.workOrderId()).orElse(workOrder);
    // 终态 CAS 可能输给取消 / 迟到超时：只有工单真实终态是 COMPLETED 才把子答复回传父会话。
    String finalSummary =
        finalOrder.status() == WorkOrderStatus.COMPLETED
            ? summary
            : (finalOrder.resultSummary() == null ? "" : finalOrder.resultSummary());
    // 054：索引只缓存「可续派」的终态（COMPLETED + 只读）；其余终态从索引里摘掉，避免误报可续派。
    refreshContinuationIndex(finalOrder);
    return new WorkOrderOutcome(finalOrder, false, finalSummary);
  }

  private WorkOrderOutcome replay(WorkOrder existing, String fingerprint) {
    if (!existing.requestFingerprint().equals(fingerprint)) {
      throw new DelegationConflictException(
          DelegationRejectionReason.IDEMPOTENCY_KEY_CONFLICT, "同一幂等键已绑定不同请求参数，已拒绝重复派发");
    }
    return new WorkOrderOutcome(existing, true, existing.resultSummary());
  }

  private Optional<WorkOrder> findByKey(String parentRunId, String idempotencyKey) {
    for (WorkOrder order : workOrderStore.findByParentRunId(parentRunId)) {
      if (order.idempotencyKey().equals(idempotencyKey)) {
        return Optional.of(order);
      }
    }
    return Optional.empty();
  }

  // ---------------------------------------------------------------- 子交互路由（022 衔接）

  @Override
  public boolean isInteractiveSupported(String childRunId) {
    ChildLink link = activeChildren.get(childRunId);
    return link != null && link.interactive();
  }

  @Override
  public void onChildWaiting(String childRunId, String interactionRequestId) {
    ChildLink link = activeChildren.get(childRunId);
    if (link == null) {
      return;
    }
    Instant now = clock.instant();
    workOrderStore.markWaitingInput(link.workOrderId(), link.activeMs().get(), now);
    runCoordinator.markWaiting(
        link.parentRunId(),
        interactionRequestId,
        suspendedStateJson(link),
        Map.of(
            "origin", ORIGIN_CHILD_WORK_ORDER,
            "workOrderId", link.workOrderId(),
            "childRunId", childRunId));
    LOG.info(
        "委派子运行进入等待：workOrder={} childRun={} request={}",
        safe(link.workOrderId()),
        safe(childRunId),
        safe(interactionRequestId));
  }

  @Override
  public void onChildResumed(String childRunId, String interactionRequestId) {
    ChildLink link = activeChildren.get(childRunId);
    if (link == null) {
      return;
    }
    workOrderStore.resumeRunning(link.workOrderId(), clock.instant());
    runCoordinator.resumeFromWaiting(
        link.parentRunId(),
        interactionRequestId,
        Map.of(
            "origin", ORIGIN_CHILD_WORK_ORDER,
            "workOrderId", link.workOrderId(),
            "childRunId", childRunId));
    LOG.info(
        "委派子运行恢复：workOrder={} childRun={} request={}",
        safe(link.workOrderId()),
        safe(childRunId),
        safe(interactionRequestId));
  }

  // ---------------------------------------------------------------- 查询 / 取消

  @Override
  public List<ContinuationView> listContinuationCandidates(
      Principal principal, String parentSessionId) {
    Principal current = authorizer.requireAuthenticated(principal);
    if (parentSessionId == null || parentSessionId.isBlank()) {
      throw new IllegalArgumentException("parentSessionId 不能为空");
    }
    Optional<Session> parent = sessionManager.get(parentSessionId);
    if (parent.isEmpty()) {
      // 不泄露会话是否存在：不存在与不可见都按空列表返回。
      return List.of();
    }
    authorizer.requireSessionAccess(current, parent.get(), SessionAction.READ);
    // 先算一次数据库视图（事实源），命中索引只用于省掉这次查询；这里必须算，才能保证重启 / 索引缺失都正确。
    List<WorkOrder> orders = workOrderStore.findByParentSessionId(parentSessionId);
    return toCandidates(orders);
  }

  /** 从工单集合派生可续派候选：每个子会话只保留最近一张「COMPLETED 且只读」的工单，按完成时间倒序。 */
  private List<ContinuationView> toCandidates(List<WorkOrder> orders) {
    Map<String, List<WorkOrder>> bySession = new LinkedHashMap<>();
    for (WorkOrder order : orders) {
      bySession.computeIfAbsent(order.childSessionId(), key -> new ArrayList<>()).add(order);
    }
    List<ContinuationView> views = new ArrayList<>();
    for (Map.Entry<String, List<WorkOrder>> entry : bySession.entrySet()) {
      List<WorkOrder> chain = entry.getValue();
      chain.sort(Comparator.comparing(WorkOrder::createdAt));
      WorkOrder latestEligible = null;
      for (int index = chain.size() - 1; index >= 0; index--) {
        WorkOrder candidate = chain.get(index);
        if (candidate.status() == WorkOrderStatus.COMPLETED && isReadOnlyWorkOrder(candidate)) {
          latestEligible = candidate;
          break;
        }
      }
      if (latestEligible == null) {
        continue;
      }
      views.add(
          new ContinuationView(
              latestEligible.workOrderId(),
              entry.getKey(),
              latestEligible.status().name(),
              latestEligible.finishedAt(),
              truncate(latestEligible.resultSummary(), settings.summaryMaxChars()),
              chain.size()));
    }
    // 按完成时间倒序；完成时间缺失的排最后（用 createdAt 兜底，保持确定性）。
    views.sort(
        Comparator.comparing(
                (ContinuationView view) ->
                    view.finishedAt() == null ? Instant.EPOCH : view.finishedAt())
            .reversed());
    return List.copyOf(views);
  }

  /**
   * 刷新续派索引：可续派就写入（有界），否则摘除该父会话的旧条目。
   *
   * <p>条目按父会话存放「最近一次可续派工单」，与 {@link #listContinuationCandidates} 的语义对齐； 超出容量上限时整体清空（数据库重建只是一次查询）。
   */
  private void refreshContinuationIndex(WorkOrder order) {
    boolean eligible = order.status() == WorkOrderStatus.COMPLETED && isReadOnlyWorkOrder(order);
    if (!eligible) {
      // 同子会话曾作为候选的条目一并摘除：来源工单不可续派时，索引不能继续指向它。
      continuationIndex
          .entrySet()
          .removeIf(entry -> entry.getValue().childSessionId().equals(order.childSessionId()));
      return;
    }
    if (continuationIndex.size() >= MAX_CONTINUATION_INDEX_ENTRIES) {
      continuationIndex.clear();
    }
    String summary = truncate(order.resultSummary(), settings.summaryMaxChars());
    int count = workOrderStore.findByChildSessionId(order.childSessionId()).size();
    continuationIndex.put(
        order.parentSessionId(),
        new ContinuationView(
            order.workOrderId(),
            order.childSessionId(),
            order.status().name(),
            order.finishedAt(),
            summary,
            count));
  }

  /**
   * 054：当前运行期索引快照（只读副本），供诊断与测试核验「索引缺失 / 重启后从库补查」。
   *
   * @return 父会话 → 最近一次可续派工单的不可变副本
   */
  public Map<String, ContinuationView> continuationIndexSnapshot() {
    return Map.copyOf(continuationIndex);
  }

  @Override
  public WorkOrder getWorkOrder(Principal principal, String workOrderId) {
    Principal current = authorizer.requireAuthenticated(principal);
    WorkOrder order = requireWorkOrder(workOrderId);
    authorizeOnOrder(current, order, RunAction.READ);
    return order;
  }

  @Override
  public List<WorkOrder> listByParentRun(Principal principal, String parentRunId) {
    Principal current = authorizer.requireAuthenticated(principal);
    runCoordinator
        .find(parentRunId)
        .ifPresent(record -> authorizer.requireRunAccess(current, record, RunAction.READ));
    return workOrderStore.findByParentRunId(parentRunId);
  }

  @Override
  public WorkOrderAuditView readAudit(Principal principal, String workOrderId) {
    Principal current = authorizer.requireAuthenticated(principal);
    WorkOrder order = requireWorkOrder(workOrderId);
    authorizeOnOrder(current, order, RunAction.READ);
    RunRecord childRun = runCoordinator.find(order.childRunId()).orElse(null);
    return new WorkOrderAuditView(order, childRun, auditReader.readByRunId(order.childRunId()));
  }

  @Override
  public WorkOrder cancelWorkOrder(Principal principal, String workOrderId) {
    Principal current = authorizer.requireAuthenticated(principal);
    WorkOrder order = requireWorkOrder(workOrderId);
    authorizeOnOrder(current, order, RunAction.CANCEL);
    if (order.status().isTerminal()) {
      return order;
    }
    cancelChild(order, current.id());
    return workOrderStore.findById(workOrderId).orElse(order);
  }

  @Override
  public int cancelControlledChildren(String parentRunId, CancellationToken.Cause cause) {
    int cancelled = 0;
    for (WorkOrder order : workOrderStore.findByParentRunId(parentRunId)) {
      if (order.status().isTerminal()) {
        continue;
      }
      if (cancelChild(order, null)) {
        cancelled++;
      }
    }
    if (cancelled > 0) {
      LOG.info(
          "父运行取消已级联到子工单：parentRun={} count={} cause={}",
          safe(parentRunId),
          safe(String.valueOf(cancelled)),
          safe(String.valueOf(cause)));
    }
    return cancelled;
  }

  private boolean cancelChild(WorkOrder order, String principalId) {
    if (runCoordinator.find(order.childRunId()).isPresent()) {
      try {
        runCoordinator.cancel(order.childRunId());
      } catch (RuntimeException error) {
        LOG.info(
            "取消子运行失败：workOrder={} reason={}", safe(order.workOrderId()), safe(error.getMessage()));
      }
    }
    if (interactionService != null) {
      interactionService.onRunCancelled(order.childRunId(), principalId);
    }
    // 保留工单已累计的活跃耗时（等待 / 取消路径不得把它覆盖成 0）。
    return workOrderStore.transitionToTerminal(
        order.workOrderId(),
        WorkOrderStatus.CANCELLED,
        null,
        "USER_CANCELLED",
        order.activeDurationMs(),
        order.promptTokens(),
        order.completionTokens(),
        order.totalTokens(),
        clock.instant());
  }

  /** 鉴权 fail-closed：子 / 父运行记录都不存在时一律按工单不可见处理（404），绝不静默放行。 */
  private void authorizeOnOrder(Principal current, WorkOrder order, RunAction action) {
    Optional<RunRecord> child = runCoordinator.find(order.childRunId());
    if (child.isPresent()) {
      authorizer.requireRunAccess(current, child.get(), action);
      return;
    }
    Optional<RunRecord> parent = runCoordinator.find(order.parentRunId());
    if (parent.isPresent()) {
      authorizer.requireRunAccess(current, parent.get(), action);
      return;
    }
    throw new WorkOrderNotFoundException(order.workOrderId());
  }

  private WorkOrder requireWorkOrder(String workOrderId) {
    if (workOrderId == null || workOrderId.isBlank()) {
      throw new WorkOrderNotFoundException(workOrderId);
    }
    return workOrderStore
        .findById(workOrderId)
        .orElseThrow(() -> new WorkOrderNotFoundException(workOrderId));
  }

  // ---------------------------------------------------------------- 025 任务工作区

  /**
   * 为工单分配（或复用）025 任务工作区。
   *
   * <p>门禁关闭时工单只读，不分配工作区（{@code workspaceId} 保持 null）。门禁开启时每张工单都分配，工作区标识复用工单标识；
   * 若服务未装配或无法确定属主：只读工单退化为「无工作区」（没有写工具，不收紧沙箱边界），含写工具的工单直接以 {@link
   * DelegationRejectionReason#WRITE_REQUIRES_TASK_WORKSPACE} 拒绝——绝不让写工具在无隔离的目录里执行。
   *
   * <p>目录型工作区一律用 {@code DIRECTORY}：Git worktree 需要运维显式配置源仓库白名单，默认空列表即全部拒绝， 本方法不做放宽。
   */
  private TaskWorkspace allocateWorkspace(
      DispatchPlan plan,
      Session parentSession,
      RunContext parentContext,
      String workOrderId,
      String childRunId) {
    if (!settings.parallelWriteEnabled()) {
      return null;
    }
    boolean hasWriteTools = !plan.grant().readOnlyEnforced();
    if (taskWorkspaceService == null) {
      if (!hasWriteTools) {
        return null;
      }
      throw new DelegationConflictException(
          DelegationRejectionReason.WRITE_REQUIRES_TASK_WORKSPACE,
          "写工单必须绑定 025 任务工作区（TaskWorkspaceService 未装配），已拒绝派发");
    }
    Principal owner = workspaceOwner(parentSession, parentContext);
    if (owner == null) {
      if (!hasWriteTools) {
        return null;
      }
      throw new DelegationConflictException(
          DelegationRejectionReason.WRITE_REQUIRES_TASK_WORKSPACE,
          "写工单必须绑定 025 任务工作区，但父会话 / 父运行都没有可信属主，无法确定工作区所有权");
    }
    // 工作区标识直接复用工单标识（一对一）：WorkOrderIds 产出固定 35 字符的 [a-z0-9_] 串，
    // 天然满足 025 的 workspaceId 契约；不做截断——截断后的碰撞会静默指向别人的目录。
    return taskWorkspaceService.createOrBind(
        new CreateTaskWorkspaceCommand(
            workOrderId,
            workOrderId,
            childRunId,
            parentSession.id(),
            TaskWorkspaceType.DIRECTORY,
            null,
            null),
        owner);
  }

  /**
   * 工作区属主：优先父会话属主（子会话继承它），其次父运行属主；都为空时返回 null（由调用方 fail-closed）。
   *
   * <p>属主只用于 025 的删除保护与「清理前先看引用」，不参与任何执行授权。
   */
  private Principal workspaceOwner(Session parentSession, RunContext parentContext) {
    String ownerId = parentSession == null ? null : parentSession.ownerPrincipalId();
    if (ownerId == null || ownerId.isBlank()) {
      ownerId =
          runCoordinator.find(parentContext.runId()).map(RunRecord::ownerPrincipalId).orElse(null);
    }
    if (ownerId == null || ownerId.isBlank()) {
      return null;
    }
    return new Principal(ownerId, PrincipalType.USER, Set.of(), Set.of());
  }

  /**
   * 丢弃「工单行没落成」的多余工作区。
   *
   * <p>此时工作区尚未被任何运行引用（runId 是本方刚生成、从未受理），首选按 025 规则物理清理；清理被拦（例如部署侧调整了引用口径） 时退回「不自动删除」，目录留给既有的
   * {@code TaskWorkspaceService} 清理入口——两种情况都不掩盖原派发结果。
   */
  private void discardWorkspace(TaskWorkspace workspace) {
    try {
      Principal owner =
          new Principal(
              workspace.ownerPrincipalId() == null ? "system" : workspace.ownerPrincipalId(),
              PrincipalType.ADMIN,
              Set.of(),
              Set.of());
      taskWorkspaceService.cleanup(workspace.workspaceId(), true, owner);
    } catch (RuntimeException error) {
      LOG.info(
          "放弃的无主任务工作区未清理（按 025 规则保留，走既有清理入口）：workspace={} reason={}",
          safe(workspace.workspaceId()),
          safe(error.getMessage()));
    }
  }

  // ---------------------------------------------------------------- 辅助

  /**
   * 父取消级联：向子运行传播取消，并<b>立即</b>收口子运行、关闭子运行遗留的 PENDING 交互、把工单收敛为 CANCELLED。
   *
   * <p>只取消子令牌不够：子运行若正处于 022 WAITING_INPUT（子线程已退出、无人再轮询令牌），必须由本回调显式收口， 否则工单会挂到交互到期被误收成 TIMED_OUT。
   */
  private AutoCloseable registerCascade(
      RunContext parentContext, RunContext childContext, WorkOrder workOrder) {
    CancellationToken parentToken = parentContext.cancellationToken();
    CancellationToken childToken = childContext.cancellationToken();
    if (parentToken == null || childToken == null) {
      return () -> {};
    }
    return parentToken.onCancel(
        () -> {
          CancellationToken.Cause cause = parentToken.cause();
          childToken.cancel(
              cause == CancellationToken.Cause.NONE
                  ? CancellationToken.Cause.USER_CANCELLED
                  : cause);
          workOrderStore
              .findById(workOrder.workOrderId())
              .filter(order -> !order.status().isTerminal())
              .ifPresent(order -> cancelChild(order, null));
        });
  }

  private static WorkOrderStatus toWorkOrderStatus(RunRecord childRun) {
    if (childRun == null) {
      return WorkOrderStatus.FAILED;
    }
    RunStatus status = childRun.status();
    if (status == RunStatus.COMPLETED) {
      return WorkOrderStatus.COMPLETED;
    }
    if (status == RunStatus.TIMED_OUT) {
      return WorkOrderStatus.TIMED_OUT;
    }
    if (status == RunStatus.CANCELLED) {
      return WorkOrderStatus.CANCELLED;
    }
    return WorkOrderStatus.FAILED;
  }

  /** 终态可见后，给子线程一个有限的收尾窗口来发布答复；超时只记日志，不改变已确定的终态。 */
  private void awaitChildThreadExit(CountDownLatch done) {
    if (done.getCount() == 0L) {
      return;
    }
    try {
      if (!done.await(CHILD_REPLY_GRACE_MS, java.util.concurrent.TimeUnit.MILLISECONDS)) {
        LOG.info("子线程在终态后仍未发布答复，按空摘要收敛：waitedMs={}", CHILD_REPLY_GRACE_MS);
      }
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
    }
  }

  private String summarize(Session childSession, String reply) {
    String text = reply;
    if (text == null || text.isBlank()) {
      text = lastAssistantText(childSession);
    }
    if (text == null || text.isBlank()) {
      return "";
    }
    // 052：先脱敏，再判结构——顺序反了会出现「脱敏把标题吃掉 → 误报缺失依据」。
    String sanitized = redact(text);
    if (!settings.evidenceContractEnabled()) {
      return truncate(sanitized, settings.summaryMaxChars());
    }
    return DelegationResultSummary.render(sanitized, childSession.id(), settings.summaryMaxChars());
  }

  /** 交给子运行的任务指令：调用方原文 +（可选）调查类回传模板；不参与请求指纹。 */
  private String childTaskPrompt(String taskPrompt) {
    return settings.evidenceContractEnabled()
        ? DelegationTaskTemplate.apply(taskPrompt)
        : taskPrompt;
  }

  private String lastAssistantText(Session childSession) {
    Optional<Session> reloaded = sessionManager.get(childSession.id());
    if (reloaded.isEmpty()) {
      return null;
    }
    List<SessionMessage> messages = reloaded.get().messages();
    for (int i = messages.size() - 1; i >= 0; i--) {
      SessionMessage message = messages.get(i);
      if (message.role() == MessageRole.ASSISTANT
          && message.content() != null
          && !message.content().isBlank()) {
        return message.content();
      }
    }
    return null;
  }

  private String errorMessage(RunRecord childRun) {
    if (childRun == null) {
      return "子运行记录缺失";
    }
    String reason = childRun.errorMessage();
    if (reason == null || reason.isBlank()) {
      return null;
    }
    return truncate(redact(reason), ERROR_LIMIT);
  }

  /** 脱敏：摘要与错误原因进父会话前必须过一遍敏感值净化。 */
  private String redact(String text) {
    if (sanitizer == null || text == null) {
      return text;
    }
    return sanitizer.sanitize(text).text();
  }

  /** 按子 runId 汇总 token 用量；未上报时保持 null（与 020 口径一致）。 */
  private int[] usageOf(String childRunId) {
    int[] sums = {-1, -1, -1};
    RunAuditReader.RunAuditSnapshot snapshot = auditReader.readByRunId(childRunId);
    for (RunAuditReader.LlmCallAuditRecord record : snapshot.llmCalls()) {
      Usage usage = record.usage();
      if (usage == null) {
        continue;
      }
      sums[0] = add(sums[0], usage.promptTokens());
      sums[1] = add(sums[1], usage.completionTokens());
      sums[2] = add(sums[2], usage.totalTokens());
    }
    return sums;
  }

  private static int add(int current, Integer value) {
    if (value == null) {
      return current;
    }
    return current < 0 ? value : current + value;
  }

  private String title(String taskTitle) {
    String text = (taskTitle == null || taskTitle.isBlank()) ? "未命名工单" : taskTitle;
    return truncate(redact(text), TITLE_LIMIT);
  }

  private static String taskInputJson(String taskPrompt, Map<String, Object> taskData) {
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("prompt", taskPrompt == null ? "" : taskPrompt);
    payload.put("data", taskData == null ? Map.of() : taskData);
    try {
      return MAPPER.writeValueAsString(payload);
    } catch (JsonProcessingException e) {
      throw new IllegalArgumentException("任务输入无法序列化", e);
    }
  }

  /** 请求指纹：必须覆盖全部影响语义字段（含标题与任务数据的键值），否则同键异参会被误判为合法重放。 */
  private static String fingerprint(WorkOrderRequest request, String targetName) {
    StringBuilder builder = new StringBuilder();
    builder.append(targetName).append('|').append(request.mode()).append('|');
    builder.append(request.isContinuation()).append('|');
    builder
        .append(request.sourceWorkOrderId() == null ? "" : request.sourceWorkOrderId())
        .append('|');
    builder.append(request.taskTitle() == null ? "" : request.taskTitle()).append('|');
    builder.append(request.taskPrompt() == null ? "" : request.taskPrompt()).append('|');
    builder.append(new TreeSet<>(request.requestedTools())).append('|');
    builder.append(new TreeMap<>(request.taskData())).append('|');
    builder.append(request.asyncBudgetMs());
    return sha256Hex(builder.toString());
  }

  private static String sha256Hex(String text) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      byte[] hash = digest.digest(text.getBytes(StandardCharsets.UTF_8));
      StringBuilder hex = new StringBuilder(hash.length * 2);
      for (byte b : hash) {
        hex.append(String.format("%02x", b));
      }
      return hex.toString();
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 不可用", e);
    }
  }

  private String suspendedStateJson(ChildLink link) {
    Map<String, Object> state = new LinkedHashMap<>();
    state.put("origin", ORIGIN_CHILD_WORK_ORDER);
    state.put("workOrderId", link.workOrderId());
    state.put("parentRunId", link.parentRunId());
    try {
      return MAPPER.writeValueAsString(state);
    } catch (JsonProcessingException e) {
      return "{\"origin\":\"" + ORIGIN_CHILD_WORK_ORDER + "\"}";
    }
  }

  private static String truncate(String text, int limit) {
    if (text == null) {
      return null;
    }
    return text.length() <= limit ? text : text.substring(0, limit);
  }

  private static String safe(String value) {
    return value == null ? "" : value.replaceAll("[\r\n]", "_");
  }

  private static void sleep(long millis) {
    try {
      Thread.sleep(millis);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
    }
  }

  private static void closeQuietly(AutoCloseable closeable) {
    try {
      closeable.close();
    } catch (Exception error) {
      // 取消级联句柄释放失败不影响终态收敛，只留一条可读线索。
      LOG.debug("释放取消级联句柄失败：reason={}", safe(error.getMessage()));
    }
  }

  /** 活跃子运行与父运行 / 工单的映射（用于 022 交互路由与活跃耗时回写）。 */
  private record ChildLink(
      String parentRunId, String workOrderId, boolean interactive, AtomicLong activeMs) {

    private ChildLink(String parentRunId, String workOrderId, boolean interactive) {
      this(parentRunId, workOrderId, interactive, new AtomicLong());
    }
  }
}
