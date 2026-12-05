package com.sableos.core.task;

import com.sableos.core.delegation.WorkOrderStore;
import com.sableos.core.run.RunRecord;
import com.sableos.core.run.RunStore;
import com.sableos.core.security.ForbiddenException;
import com.sableos.core.security.Principal;
import com.sableos.core.trace.TraceContext;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/**
 * {@link TeamTaskService} 默认实现（024）。
 *
 * <p>单次变更的固定判定顺序：<b>身份与范围授权 → 幂等查重（先于版本 CAS）→ 期望版本预检 → 状态机与前置守卫 → 依赖图判环 → 版本 CAS → 审计落库</b>。依赖边变更在按
 * {@code scopeId} 分条的 {@link ReentrantLock} 内串行化到 CAS 结束（防并发合流成环）， 绝不使用 {@code synchronized}（JDK 21
 * 虚拟线程会被钉住）；不涉及依赖的更新完全不取范围锁。
 *
 * <p>{@code WorkOrderStore} / {@code RunStore} 为可选只读依赖：缺省时对账视图不填工单与子运行摘要，其余事实源不变。
 */
public final class DefaultTeamTaskServiceImpl implements TeamTaskService {

  /** 标题长度上限。 */
  public static final int MAX_TITLE_LENGTH = 256;

  /** 说明长度上限。 */
  public static final int MAX_DESCRIPTION_LENGTH = 8192;

  /** 阻塞原因长度上限。 */
  public static final int MAX_BLOCKED_REASON_LENGTH = 1024;

  /** 范围标识长度上限。 */
  public static final int MAX_SCOPE_ID_LENGTH = 128;

  /** 幂等键长度上限。 */
  public static final int MAX_IDEMPOTENCY_KEY_LENGTH = 128;

  /** 主体标识长度上限。 */
  public static final int MAX_PRINCIPAL_ID_LENGTH = 128;

  /** 运行 / 工单标识长度上限。 */
  public static final int MAX_RUN_ID_LENGTH = 64;

  /** 会话标识长度上限。 */
  public static final int MAX_SESSION_ID_LENGTH = 255;

  /** 对账视图返回的审计条数上限（范围内全部任务合计），超出只保留最近若干条。 */
  public static final int MAX_RECONCILE_AUDIT_ENTRIES = 500;

  /** 对账视图单个任务返回的审计条数上限。 */
  public static final int MAX_TASK_AUDIT_ENTRIES = 100;

  /** 按范围分条的锁条数。 */
  static final int LOCK_STRIPES = 64;

  private static final String ACTION_CREATED = "CREATED";
  private static final String ACTION_CLAIMED = "CLAIMED";
  private static final String ACTION_ASSIGNED = "ASSIGNED";
  private static final String ACTION_STATUS_CHANGED = "STATUS_CHANGED";
  private static final String ACTION_DEPENDENCIES_UPDATED = "DEPENDENCIES_UPDATED";
  private static final String ACTION_CANCELLED = "CANCELLED";
  private static final String ACTION_UPDATED = "UPDATED";

  private final TeamTaskStore store;
  private final TaskScopeAuthorizer authorizer;
  private final WorkOrderStore workOrderStore;
  private final RunStore runStore;
  private final Clock clock;
  private final ReentrantLock[] scopeLocks;

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：四个入参都是注入的协作者（端口 / 授权器 / 只读存储 / 时钟），本类不暴露它们、也不返回其内部集合；"
              + "共享同一份实例正是 DI 装配的意图。撤销条件：新增暴露这些字段的 getter。")
  public DefaultTeamTaskServiceImpl(
      TeamTaskStore store,
      TaskScopeAuthorizer authorizer,
      WorkOrderStore workOrderStore,
      RunStore runStore,
      Clock clock) {
    this.store = store;
    this.authorizer = authorizer;
    this.workOrderStore = workOrderStore;
    this.runStore = runStore;
    this.clock = clock;
    this.scopeLocks = new ReentrantLock[LOCK_STRIPES];
    for (int i = 0; i < LOCK_STRIPES; i++) {
      this.scopeLocks[i] = new ReentrantLock();
    }
  }

  // ---------- 读路径 ----------

  @Override
  public TeamTask getTask(Principal principal, String taskId) {
    requireTaskId(taskId);
    TeamTask task = requireTask(taskId);
    authorizer.requireScopeAccess(
        principal, task.scopeId(), task.scopeType(), TaskAction.VIEW, task);
    return task;
  }

  @Override
  public List<TeamTask> listScopeTasks(Principal principal, String scopeId) {
    requireScopeId(scopeId);
    authorizer.requireScopeAccess(
        principal, scopeId, resolveScopeType(scopeId), TaskAction.VIEW, null);
    return store.findByScopeId(scopeId);
  }

  @Override
  public TeamTaskReconcileView reconcileScope(Principal principal, String scopeId) {
    requireScopeId(scopeId);
    TaskScopeType scopeType = resolveScopeType(scopeId);
    authorizer.requireScopeAccess(principal, scopeId, scopeType, TaskAction.RECONCILE, null);
    List<TeamTask> tasks = store.findByScopeId(scopeId);
    List<TeamTaskAuditEntry> audit = store.findAuditByScopeId(scopeId);
    Map<String, TeamTask> byId = indexById(tasks);
    Map<String, List<TeamTaskAuditEntry>> auditByTask = groupAudit(audit);
    List<TeamTaskReconcileView.ReconciledTaskItem> items = new ArrayList<>(tasks.size());
    for (TeamTask task : tasks) {
      items.add(
          reconcileOne(
              task,
              byId,
              tail(auditByTask.getOrDefault(task.taskId(), List.of()), MAX_TASK_AUDIT_ENTRIES)));
    }
    return new TeamTaskReconcileView(
        scopeId,
        scopeType,
        workOrderSummary(scopeId),
        items,
        tail(audit, MAX_RECONCILE_AUDIT_ENTRIES),
        clock.instant());
  }

  /** 保留最近 {@code limit} 条（入参按 {@code createdAt ASC, id ASC} 升序），避免长生命周期范围的响应体与内存无界。 */
  private static List<TeamTaskAuditEntry> tail(List<TeamTaskAuditEntry> entries, int limit) {
    if (entries.size() <= limit) {
      return entries;
    }
    return List.copyOf(entries.subList(entries.size() - limit, entries.size()));
  }

  // ---------- 创建 ----------

  @Override
  public TaskMutationResult createTask(Principal principal, CreateTeamTaskCommand command) {
    validateCreate(command);
    authorizer.requireScopeAccess(
        principal, command.scopeId(), command.scopeType(), TaskAction.CREATE, null);
    requireChildRunAccess(principal, command.scopeId(), command.scopeType(), command.childRunId());
    String key = normalizeIdempotencyKey(command.idempotencyKey());
    String fingerprint = createFingerprint(command);
    Optional<TaskMutationResult> replay = findReplay(command.scopeId(), key, fingerprint, null);
    if (replay.isPresent()) {
      return replay.get();
    }
    return withScopeLock(
        command.scopeId(), () -> createLocked(principal, command, key, fingerprint));
  }

  private TaskMutationResult createLocked(
      Principal principal, CreateTeamTaskCommand command, String key, String fingerprint) {
    String taskId = TeamTaskIds.newTaskId();
    Instant now = clock.instant();
    Map<String, TeamTask> scopeTasks = indexById(store.findByScopeId(command.scopeId()));
    requireScopeConsistency(command, scopeTasks.values());
    List<TeamTaskDependency> dependencies =
        validateDependencies(command.scopeId(), taskId, command.dependsOnTaskIds(), scopeTasks);
    TeamTask task =
        new TeamTask(
            taskId,
            command.scopeId(),
            command.scopeType(),
            command.workOrderId(),
            command.childRunId(),
            command.sessionId(),
            command.title(),
            command.description(),
            TeamTaskStatus.PENDING,
            command.assigneePrincipalId(),
            principal.id(),
            null,
            1L,
            dependencyIds(dependencies),
            now,
            now,
            null);
    TeamTaskAuditEntry audit =
        newAudit(
            taskId,
            command.scopeId(),
            ACTION_CREATED,
            principal.id(),
            null,
            TeamTaskStatus.PENDING,
            null,
            1L,
            createDetail(command),
            key,
            fingerprint,
            now);
    TeamTaskStore.CreateResult result = store.create(task, dependencies, audit);
    if (result.created()) {
      return new TaskMutationResult(result.task(), false);
    }
    return replayOrConflict(result.conflictingAudit(), fingerprint, null);
  }

  // ---------- 领取 ----------

  @Override
  public TaskMutationResult claimTask(Principal principal, ClaimTeamTaskCommand command) {
    requireTaskId(command.taskId());
    requireVersion(command.expectedVersion());
    String key = normalizeIdempotencyKey(command.idempotencyKey());
    TeamTask task = requireTask(command.taskId());
    authorizer.requireScopeAccess(
        principal, task.scopeId(), task.scopeType(), TaskAction.CLAIM, task);
    String fingerprint =
        TaskFingerprint.of(
            List.of("CLAIM", task.taskId(), TaskFingerprint.text(command.startImmediately())));
    Optional<TaskMutationResult> replay =
        findReplay(task.scopeId(), key, fingerprint, task.taskId());
    if (replay.isPresent()) {
      return replay.get();
    }
    requireExpectedVersion(task, command.expectedVersion());
    TeamTaskStatus target =
        command.startImmediately() ? TeamTaskStatus.IN_PROGRESS : TeamTaskStatus.CLAIMED;
    requireTransition(task, target);
    if (target == TeamTaskStatus.IN_PROGRESS) {
      requireDependenciesMet(task.taskId(), task.dependsOnTaskIds(), task.scopeId());
    }
    Instant now = clock.instant();
    TeamTask updated =
        task.withMutation(
            task.title(),
            task.description(),
            target,
            principal.id(),
            task.blockedReason(),
            task.childRunId(),
            task.dependsOnTaskIds(),
            now,
            task.completedAt());
    return applyUpdate(
        task, updated, null, ACTION_CLAIMED, principal.id(), key, fingerprint, claimDetail(target));
  }

  // ---------- 更新 ----------

  @Override
  public TaskMutationResult updateTask(Principal principal, UpdateTeamTaskCommand command) {
    requireTaskId(command.taskId());
    requireVersion(command.expectedVersion());
    validateUpdateFields(command);
    String key = normalizeIdempotencyKey(command.idempotencyKey());
    TeamTask task = requireTask(command.taskId());
    requireUpdateAccess(principal, command, task);
    String fingerprint = updateFingerprint(command);
    Optional<TaskMutationResult> replay =
        findReplay(task.scopeId(), key, fingerprint, task.taskId());
    if (replay.isPresent()) {
      return replay.get();
    }
    requireExpectedVersion(task, command.expectedVersion());
    TeamTaskStatus target = command.status() == null ? task.status() : command.status();
    requireTransition(task, target);
    if (target == TeamTaskStatus.BLOCKED) {
      requireBlockedReason(command, task);
    }
    String action = auditAction(command, task);
    Map<String, Object> detail = updateDetail(command, target);
    if (command.dependsOnTaskIds() == null) {
      return mutateWithoutDependencies(
          task, command, target, action, principal, key, fingerprint, detail);
    }
    return withScopeLock(
        task.scopeId(),
        () ->
            mutateWithDependencies(
                task, command, target, action, principal, key, fingerprint, detail));
  }

  private TaskMutationResult mutateWithoutDependencies(
      TeamTask task,
      UpdateTeamTaskCommand command,
      TeamTaskStatus target,
      String action,
      Principal principal,
      String key,
      String fingerprint,
      Map<String, Object> detail) {
    TeamTask updated = buildUpdated(task, command, target, clock.instant());
    if (target == TeamTaskStatus.IN_PROGRESS) {
      requireDependenciesMet(task.taskId(), updated.dependsOnTaskIds(), task.scopeId());
    }
    return applyUpdate(task, updated, null, action, principal.id(), key, fingerprint, detail);
  }

  private TaskMutationResult mutateWithDependencies(
      TeamTask task,
      UpdateTeamTaskCommand command,
      TeamTaskStatus target,
      String action,
      Principal principal,
      String key,
      String fingerprint,
      Map<String, Object> detail) {
    Instant now = clock.instant();
    Map<String, TeamTask> scopeTasks = indexById(store.findByScopeId(task.scopeId()));
    List<TeamTaskDependency> replacement =
        validateDependencies(task.scopeId(), task.taskId(), command.dependsOnTaskIds(), scopeTasks);
    TeamTask updated = buildUpdated(task, command, target, now);
    updated =
        updated.withMutation(
            updated.title(),
            updated.description(),
            updated.status(),
            updated.assigneePrincipalId(),
            updated.blockedReason(),
            updated.childRunId(),
            dependencyIds(replacement),
            now,
            updated.completedAt());
    if (target == TeamTaskStatus.IN_PROGRESS) {
      requireDependenciesMet(task.taskId(), updated.dependsOnTaskIds(), scopeTasks);
    }
    return applyUpdate(
        task, updated, replacement, action, principal.id(), key, fingerprint, detail);
  }

  private void requireUpdateAccess(
      Principal principal, UpdateTeamTaskCommand command, TeamTask task) {
    authorizer.requireScopeAccess(
        principal, task.scopeId(), task.scopeType(), TaskAction.UPDATE, task);
    if (command.assigneePrincipalId() != null || command.clearAssignee()) {
      authorizer.requireScopeAccess(
          principal, task.scopeId(), task.scopeType(), TaskAction.ASSIGN, task);
    }
    if (command.dependsOnTaskIds() != null) {
      authorizer.requireScopeAccess(
          principal, task.scopeId(), task.scopeType(), TaskAction.ADJUST_DEPENDENCIES, task);
    }
    if (command.status() == TeamTaskStatus.CANCELLED) {
      authorizer.requireScopeAccess(
          principal, task.scopeId(), task.scopeType(), TaskAction.CANCEL, task);
    }
    requireChildRunAccess(principal, task.scopeId(), task.scopeType(), command.childRunId());
  }

  /**
   * 关联子运行必须归属当前主体，或当前主体是范围 {@code LEAD} / 系统管理员。
   *
   * <p>不校验时，范围内任一 {@code MEMBER} 都能把任意 {@code runId} 挂到任务上，随后范围内 {@code VIEWER}
   * 通过对账视图读到该运行的状态、终止原因与 {@code sessionId}——018 的运行级属主隔离被绕过。运行不存在同样拒绝， 不给存在性探针。
   */
  private void requireChildRunAccess(
      Principal principal, String scopeId, TaskScopeType scopeType, String childRunId) {
    if (childRunId == null) {
      return;
    }
    if (runStore == null) {
      throw new ForbiddenException("Access denied");
    }
    Optional<RunRecord> record = runStore.findById(childRunId);
    if (record.isEmpty()) {
      throw new ForbiddenException("Access denied");
    }
    if (principal.isAdmin() || principal.id().equals(record.get().ownerPrincipalId())) {
      return;
    }
    // 范围 LEAD 可关联本范围内成员创建的子运行（023 委派）；ASSIGN 的所需角色正是 LEAD。
    authorizer.requireScopeAccess(principal, scopeId, scopeType, TaskAction.ASSIGN, null);
  }

  /**
   * 范围类型一致性：同一 {@code scopeId} 下的任务必须同类型，且 {@code WORK_ORDER} 范围的 {@code scopeId} 必须是真实存在的工单。
   *
   * <p>不校验就会让授权随数据漂移——LEAD 在工单范围里用 {@code TEAM} 建任务后，读取侧按任务自身的 {@code scopeType} 解析成员，配置里查不到即
   * 403，范围属主反而访问不到自己范围里的任务；{@code listScopeTasks} / {@code reconcileScope}
   * 取首个任务的类型，同一范围的授权结果还会变得不确定。
   */
  private void requireScopeConsistency(
      CreateTeamTaskCommand command, Collection<TeamTask> existing) {
    for (TeamTask task : existing) {
      if (task.scopeType() != command.scopeType()) {
        throw new IllegalArgumentException("scopeType 与该范围已有任务不一致");
      }
    }
    if (command.scopeType() != TaskScopeType.WORK_ORDER) {
      if (command.workOrderId() != null) {
        throw new IllegalArgumentException("scopeType=TEAM 时不得提供 workOrderId");
      }
      return;
    }
    if (workOrderStore == null || workOrderStore.findById(command.scopeId()).isEmpty()) {
      throw new IllegalArgumentException("scopeType=WORK_ORDER 时 scopeId 必须是已存在的工单");
    }
    if (command.workOrderId() != null && !command.workOrderId().equals(command.scopeId())) {
      throw new IllegalArgumentException("workOrderId 必须与 scopeId 一致");
    }
  }

  // ---------- 幂等 ----------

  private Optional<TaskMutationResult> findReplay(
      String scopeId, String key, String fingerprint, String taskId) {
    if (key == null) {
      return Optional.empty();
    }
    return store
        .findAuditByIdempotencyKey(scopeId, key)
        .map(existing -> replayOrConflict(existing, fingerprint, taskId));
  }

  private TaskMutationResult replayOrConflict(
      TeamTaskAuditEntry existing, String fingerprint, String taskId) {
    boolean sameTask = taskId == null || taskId.equals(existing.taskId());
    boolean sameFingerprint = fingerprint.equals(existing.requestFingerprint());
    if (!sameTask || !sameFingerprint) {
      throw TaskConflictException.idempotencyKeyConflict(taskId);
    }
    TeamTask task = requireTask(existing.taskId());
    return new TaskMutationResult(task, true);
  }

  // ---------- 状态机与依赖 ----------

  private static void requireTransition(TeamTask task, TeamTaskStatus target) {
    if (!task.status().canTransitionTo(target)) {
      throw TaskDependencyException.invalidTransition(task.taskId(), task.status(), target);
    }
  }

  private static void requireExpectedVersion(TeamTask task, long expectedVersion) {
    if (task.version() != expectedVersion) {
      throw TaskConflictException.versionConflict(task.taskId(), expectedVersion, task.version());
    }
  }

  private void requireDependenciesMet(
      String taskId, List<String> dependsOnTaskIds, String scopeId) {
    requireDependenciesMet(taskId, dependsOnTaskIds, indexById(store.findByScopeId(scopeId)));
  }

  private static void requireDependenciesMet(
      String taskId, List<String> dependsOnTaskIds, Map<String, TeamTask> scopeTasks) {
    List<TeamTaskReconcileView.UnmetDependency> unmet =
        TeamTaskDagValidator.unmetDependencies(dependsOnTaskIds, scopeTasks);
    if (unmet.isEmpty()) {
      return;
    }
    List<String> descriptions = new ArrayList<>(unmet.size());
    List<String> relatedIds = new ArrayList<>(unmet.size());
    for (TeamTaskReconcileView.UnmetDependency item : unmet) {
      descriptions.add(TeamTaskDagValidator.describe(item));
      relatedIds.add(item.taskId());
    }
    throw TaskDependencyException.unmet(taskId, descriptions, relatedIds);
  }

  private List<TeamTaskDependency> validateDependencies(
      String scopeId,
      String taskId,
      List<String> dependsOnTaskIds,
      Map<String, TeamTask> scopeTasks) {
    List<String> wanted = normalizeDependencyIds(dependsOnTaskIds);
    List<TeamTaskDependency> candidate = new ArrayList<>(wanted.size());
    Instant now = clock.instant();
    for (String dependencyId : wanted) {
      requireDependencyInScope(taskId, dependencyId, scopeTasks);
      candidate.add(new TeamTaskDependency(taskId, dependencyId, scopeId, now));
    }
    List<TeamTaskDependency> merged = new ArrayList<>();
    for (TeamTaskDependency edge : store.findDependenciesByScopeId(scopeId)) {
      if (!edge.taskId().equals(taskId)) {
        merged.add(edge);
      }
    }
    merged.addAll(candidate);
    String cycle = TeamTaskDagValidator.findCycle(merged);
    if (cycle != null) {
      throw TaskDependencyException.cycle(taskId, cycle);
    }
    return List.copyOf(candidate);
  }

  private static void requireDependencyInScope(
      String taskId, String dependencyId, Map<String, TeamTask> scopeTasks) {
    if (taskId.equals(dependencyId)) {
      throw TaskDependencyException.invalidDependency(taskId, "任务不能依赖自己", List.of(dependencyId));
    }
    if (!scopeTasks.containsKey(dependencyId)) {
      throw TaskDependencyException.invalidDependency(
          taskId, "前置任务不存在或不属于同一范围", List.of(dependencyId));
    }
  }

  // ---------- 落库 ----------

  private TaskMutationResult applyUpdate(
      TeamTask task,
      TeamTask updated,
      List<TeamTaskDependency> replacement,
      String action,
      String actorId,
      String key,
      String fingerprint,
      Map<String, Object> detail) {
    TeamTaskAuditEntry audit =
        newAudit(
            task.taskId(),
            task.scopeId(),
            action,
            actorId,
            task.status(),
            updated.status(),
            task.version(),
            task.version() + 1,
            detail,
            key,
            fingerprint,
            clock.instant());
    TeamTaskStore.UpdateResult result =
        store.compareAndUpdate(task.taskId(), task.version(), updated, replacement, audit);
    if (result.updated()) {
      return new TaskMutationResult(result.task(), false);
    }
    if (result.conflictingAudit() != null) {
      return replayOrConflict(result.conflictingAudit(), fingerprint, task.taskId());
    }
    TeamTask latest = requireTask(task.taskId());
    throw TaskConflictException.versionConflict(task.taskId(), task.version(), latest.version());
  }

  // ---------- 对账 ----------

  private TeamTaskReconcileView.ReconciledTaskItem reconcileOne(
      TeamTask task, Map<String, TeamTask> byId, List<TeamTaskAuditEntry> auditEntries) {
    List<TeamTaskReconcileView.UnmetDependency> unmet =
        TeamTaskDagValidator.unmetDependencies(task.dependsOnTaskIds(), byId);
    List<String> reasons = new ArrayList<>();
    if (task.status() == TeamTaskStatus.BLOCKED) {
      reasons.add("任务被手工标记为阻塞：" + nullToDash(task.blockedReason()));
    }
    for (TeamTaskReconcileView.UnmetDependency item : unmet) {
      reasons.add("前置任务尚未完成：" + TeamTaskDagValidator.describe(item));
    }
    boolean effectiveBlocked = task.status() == TeamTaskStatus.BLOCKED || !unmet.isEmpty();
    return new TeamTaskReconcileView.ReconciledTaskItem(
        task, effectiveBlocked, unmet, reasons, childRunSummary(task.childRunId()), auditEntries);
  }

  private TeamTaskReconcileView.WorkOrderSummary workOrderSummary(String scopeId) {
    if (workOrderStore == null) {
      return null;
    }
    return workOrderStore
        .findById(scopeId)
        .map(
            order ->
                new TeamTaskReconcileView.WorkOrderSummary(
                    order.workOrderId(),
                    order.status().name(),
                    order.parentRunId(),
                    order.childSessionId(),
                    order.childRunId()))
        .orElse(null);
  }

  private TeamTaskReconcileView.ChildRunSummary childRunSummary(String childRunId) {
    if (runStore == null || childRunId == null || childRunId.isBlank()) {
      return null;
    }
    Optional<RunRecord> record = runStore.findById(childRunId);
    if (record.isEmpty()) {
      return null;
    }
    RunRecord run = record.get();
    return new TeamTaskReconcileView.ChildRunSummary(
        run.runId(), run.status().name(), run.terminalReason(), run.sessionId(), run.finishedAt());
  }

  // ---------- 组装 ----------

  private static TeamTask buildUpdated(
      TeamTask task, UpdateTeamTaskCommand command, TeamTaskStatus target, Instant now) {
    String title = command.title() == null ? task.title() : command.title();
    String description = command.description() == null ? task.description() : command.description();
    String assignee = resolveAssignee(task, command);
    String blockedReason = resolveBlockedReason(task, command, target);
    String childRunId = command.childRunId() == null ? task.childRunId() : command.childRunId();
    Instant completedAt = target == TeamTaskStatus.COMPLETED ? now : task.completedAt();
    return task.withMutation(
        title,
        description,
        target,
        assignee,
        blockedReason,
        childRunId,
        task.dependsOnTaskIds(),
        now,
        completedAt);
  }

  private static String resolveAssignee(TeamTask task, UpdateTeamTaskCommand command) {
    if (command.clearAssignee()) {
      return null;
    }
    return command.assigneePrincipalId() == null
        ? task.assigneePrincipalId()
        : command.assigneePrincipalId();
  }

  /**
   * 阻塞原因只在任务处于 {@code BLOCKED} 时保留：离开阻塞态（含转 {@code IN_PROGRESS} / 终态）即清空， 否则任务视图与工具 JSON
   * 会一直带着过期的阻塞原因，而对账视图只在 {@code status == BLOCKED} 时展示它，看不出不一致。
   */
  private static String resolveBlockedReason(
      TeamTask task, UpdateTeamTaskCommand command, TeamTaskStatus target) {
    if (command.clearBlockedReason()) {
      return null;
    }
    if (command.blockedReason() != null) {
      return command.blockedReason();
    }
    if (target == TeamTaskStatus.BLOCKED && task.status() == TeamTaskStatus.BLOCKED) {
      return task.blockedReason();
    }
    return null;
  }

  private static void requireBlockedReason(UpdateTeamTaskCommand command, TeamTask task) {
    String next = command.clearBlockedReason() ? null : command.blockedReason();
    String effective = next == null ? task.blockedReason() : next;
    if (effective == null || effective.isBlank()) {
      throw new IllegalArgumentException("进入 BLOCKED 状态必须提供 blockedReason");
    }
  }

  private static TeamTaskAuditEntry newAudit(
      String taskId,
      String scopeId,
      String action,
      String actorId,
      TeamTaskStatus fromStatus,
      TeamTaskStatus toStatus,
      Long fromVersion,
      long toVersion,
      Map<String, Object> detail,
      String key,
      String fingerprint,
      Instant now) {
    return new TeamTaskAuditEntry(
        0L,
        taskId,
        scopeId,
        action,
        actorId,
        fromStatus,
        toStatus,
        fromVersion,
        toVersion,
        detail,
        key,
        fingerprint,
        TraceContext.traceId(),
        now);
  }

  private static Map<String, Object> createDetail(CreateTeamTaskCommand command) {
    Map<String, Object> detail = new LinkedHashMap<>();
    detail.put("scopeType", TaskFingerprint.text(command.scopeType()));
    detail.put("workOrderId", TaskFingerprint.text(command.workOrderId()));
    detail.put("assigneePrincipalId", TaskFingerprint.text(command.assigneePrincipalId()));
    detail.put(
        "dependsOnTaskIds",
        TaskFingerprint.text(normalizeDependencyIds(command.dependsOnTaskIds())));
    return detail;
  }

  private static Map<String, Object> claimDetail(TeamTaskStatus target) {
    Map<String, Object> detail = new LinkedHashMap<>();
    detail.put("targetStatus", target.name());
    return detail;
  }

  private static Map<String, Object> updateDetail(
      UpdateTeamTaskCommand command, TeamTaskStatus target) {
    Map<String, Object> detail = new LinkedHashMap<>();
    detail.put("status", target.name());
    if (command.assigneePrincipalId() != null) {
      detail.put("assigneePrincipalId", command.assigneePrincipalId());
    }
    if (command.clearAssignee()) {
      detail.put("clearAssignee", Boolean.TRUE);
    }
    if (command.dependsOnTaskIds() != null) {
      detail.put(
          "dependsOnTaskIds",
          TaskFingerprint.text(normalizeDependencyIds(command.dependsOnTaskIds())));
    }
    if (command.childRunId() != null) {
      detail.put("childRunId", command.childRunId());
    }
    return detail;
  }

  private static String auditAction(UpdateTeamTaskCommand command, TeamTask task) {
    if (command.status() == TeamTaskStatus.CANCELLED) {
      return ACTION_CANCELLED;
    }
    if (command.dependsOnTaskIds() != null) {
      return ACTION_DEPENDENCIES_UPDATED;
    }
    if (command.assigneePrincipalId() != null || command.clearAssignee()) {
      return ACTION_ASSIGNED;
    }
    if (command.status() != null && command.status() != task.status()) {
      return ACTION_STATUS_CHANGED;
    }
    return ACTION_UPDATED;
  }

  // ---------- 校验 ----------

  private static void validateCreate(CreateTeamTaskCommand command) {
    requireScopeId(command.scopeId());
    if (command.scopeType() == null) {
      throw new IllegalArgumentException("scopeType 不能为空");
    }
    requireTitle(command.title());
    requireMaxLength(command.description(), MAX_DESCRIPTION_LENGTH, "description");
    requireMaxLength(command.assigneePrincipalId(), MAX_PRINCIPAL_ID_LENGTH, "assigneePrincipalId");
    requireMaxLength(command.workOrderId(), MAX_RUN_ID_LENGTH, "workOrderId");
    requireMaxLength(command.childRunId(), MAX_RUN_ID_LENGTH, "childRunId");
    requireMaxLength(command.sessionId(), MAX_SESSION_ID_LENGTH, "sessionId");
  }

  private static void validateUpdateFields(UpdateTeamTaskCommand command) {
    if (command.title() != null) {
      requireTitle(command.title());
    }
    requireMaxLength(command.description(), MAX_DESCRIPTION_LENGTH, "description");
    requireMaxLength(command.blockedReason(), MAX_BLOCKED_REASON_LENGTH, "blockedReason");
    requireMaxLength(command.assigneePrincipalId(), MAX_PRINCIPAL_ID_LENGTH, "assigneePrincipalId");
    requireMaxLength(command.childRunId(), MAX_RUN_ID_LENGTH, "childRunId");
  }

  private static void requireScopeId(String scopeId) {
    if (scopeId == null || scopeId.isBlank()) {
      throw new IllegalArgumentException("scopeId 不能为空");
    }
    requireMaxLength(scopeId, MAX_SCOPE_ID_LENGTH, "scopeId");
  }

  private static void requireTaskId(String taskId) {
    if (taskId == null || taskId.isBlank()) {
      throw new IllegalArgumentException("taskId 不能为空");
    }
  }

  private static void requireTitle(String title) {
    if (title == null || title.isBlank()) {
      throw new IllegalArgumentException("title 不能为空");
    }
    requireMaxLength(title, MAX_TITLE_LENGTH, "title");
  }

  private static void requireVersion(long expectedVersion) {
    if (expectedVersion < 1) {
      throw new IllegalArgumentException("expectedVersion 必须是正整数");
    }
  }

  private static void requireMaxLength(String value, int max, String field) {
    if (value != null && value.length() > max) {
      throw new IllegalArgumentException(field + " 超过长度上限 " + max);
    }
  }

  private static String normalizeIdempotencyKey(String key) {
    if (key == null) {
      return null;
    }
    String trimmed = key.trim();
    if (trimmed.isEmpty()) {
      return null;
    }
    if (trimmed.length() > MAX_IDEMPOTENCY_KEY_LENGTH) {
      throw new IllegalArgumentException("Idempotency-Key 超过长度上限 " + MAX_IDEMPOTENCY_KEY_LENGTH);
    }
    for (int i = 0; i < trimmed.length(); i++) {
      char c = trimmed.charAt(i);
      if (c <= ' ' || c > '~') {
        throw new IllegalArgumentException("Idempotency-Key 只允许可见 ASCII 字符");
      }
    }
    return trimmed;
  }

  private static List<String> normalizeDependencyIds(List<String> ids) {
    if (ids == null) {
      return List.of();
    }
    LinkedHashSet<String> unique = new LinkedHashSet<>();
    for (String id : TeamTaskService.requireDependencyIds(ids)) {
      unique.add(id.trim());
    }
    return List.copyOf(unique);
  }

  private static List<String> dependencyIds(List<TeamTaskDependency> dependencies) {
    List<String> ids = new ArrayList<>(dependencies.size());
    for (TeamTaskDependency dependency : dependencies) {
      ids.add(dependency.dependsOnTaskId());
    }
    return List.copyOf(ids);
  }

  private static Map<String, TeamTask> indexById(List<TeamTask> tasks) {
    Map<String, TeamTask> byId = new LinkedHashMap<>();
    for (TeamTask task : tasks) {
      byId.put(task.taskId(), task);
    }
    return byId;
  }

  private static Map<String, List<TeamTaskAuditEntry>> groupAudit(
      List<TeamTaskAuditEntry> entries) {
    Map<String, List<TeamTaskAuditEntry>> grouped = new LinkedHashMap<>();
    for (TeamTaskAuditEntry entry : entries) {
      grouped.computeIfAbsent(entry.taskId(), key -> new ArrayList<>()).add(entry);
    }
    return grouped;
  }

  private static String nullToDash(String value) {
    return (value == null || value.isBlank()) ? "-" : value;
  }

  // ---------- 指纹 ----------

  private static String createFingerprint(CreateTeamTaskCommand command) {
    return TaskFingerprint.of(
        List.of(
            "CREATE",
            TaskFingerprint.text(command.scopeId()),
            TaskFingerprint.text(command.scopeType()),
            TaskFingerprint.text(command.workOrderId()),
            TaskFingerprint.text(command.childRunId()),
            TaskFingerprint.text(command.sessionId()),
            TaskFingerprint.text(command.title()),
            TaskFingerprint.text(command.description()),
            TaskFingerprint.text(command.assigneePrincipalId()),
            TaskFingerprint.text(normalizeDependencyIds(command.dependsOnTaskIds()))));
  }

  private static String updateFingerprint(UpdateTeamTaskCommand command) {
    return TaskFingerprint.of(
        List.of(
            "UPDATE",
            TaskFingerprint.text(command.taskId()),
            TaskFingerprint.text(command.title()),
            TaskFingerprint.text(command.description()),
            TaskFingerprint.text(command.status()),
            TaskFingerprint.text(command.assigneePrincipalId()),
            TaskFingerprint.text(command.clearAssignee()),
            TaskFingerprint.text(command.blockedReason()),
            TaskFingerprint.text(command.clearBlockedReason()),
            TaskFingerprint.text(command.childRunId()),
            command.dependsOnTaskIds() == null
                ? "<unchanged>"
                : TaskFingerprint.text(normalizeDependencyIds(command.dependsOnTaskIds()))));
  }

  // ---------- 范围与锁 ----------

  private TaskScopeType resolveScopeType(String scopeId) {
    List<TeamTask> tasks = store.findByScopeId(scopeId);
    if (!tasks.isEmpty()) {
      return tasks.get(0).scopeType();
    }
    if (workOrderStore != null && workOrderStore.findById(scopeId).isPresent()) {
      return TaskScopeType.WORK_ORDER;
    }
    return TaskScopeType.TEAM;
  }

  private TeamTask requireTask(String taskId) {
    return store.findById(taskId).orElseThrow(() -> new TaskNotFoundException(taskId));
  }

  private <T> T withScopeLock(String scopeId, Supplier<T> action) {
    ReentrantLock lock = scopeLocks[Math.floorMod(scopeId.hashCode(), LOCK_STRIPES)];
    lock.lock();
    try {
      return action.get();
    } finally {
      lock.unlock();
    }
  }
}
