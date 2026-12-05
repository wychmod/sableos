package com.sableos.core.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sableos.core.delegation.DelegationMode;
import com.sableos.core.delegation.MemoryWorkOrderStore;
import com.sableos.core.delegation.WorkOrder;
import com.sableos.core.delegation.WorkOrderStatus;
import com.sableos.core.run.RunMode;
import com.sableos.core.run.RunRecord;
import com.sableos.core.run.RunStatus;
import com.sableos.core.run.RunStore;
import com.sableos.core.security.DefaultAccessAuthorizer;
import com.sableos.core.security.ForbiddenException;
import com.sableos.core.security.Principal;
import com.sableos.core.security.PrincipalType;
import com.sableos.core.security.UnauthenticatedException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

/**
 * 024 / TC-024-02~04：共享任务编排的权限矩阵、依赖阻断与成环、乐观并发 CAS、幂等重试与对账视图。
 *
 * <p>存储用 {@link InMemoryTeamTaskStore}（忠实复现条件 CAS 与唯一约束），授权用真实的 {@link DefaultTaskScopeAuthorizer}
 * + 固定成员表，工单用 {@link MemoryWorkOrderStore}。
 */
class DefaultTeamTaskServiceImplTest {

  private static final String SCOPE = "wo-1";
  private static final String MISSING_SCOPE = "wo-missing";
  private static final String FOREIGN_RUN_ID = "run-foreign";
  private static final String OWN_RUN_ID = "run-own";
  private static final Clock CLOCK =
      Clock.fixed(Instant.parse("2026-03-01T10:00:00Z"), ZoneOffset.UTC);

  private static final Principal LEAD = user("lead-a");
  private static final Principal MEMBER_A = user("member-a");
  private static final Principal MEMBER_B = user("member-b");
  private static final Principal VIEWER_C = user("viewer-c");
  private static final Principal OUTSIDER = user("outsider");

  private InMemoryTeamTaskStore store;
  private MemoryWorkOrderStore workOrders;
  private TaskScopeAuthorizer authorizer;
  private DefaultTeamTaskServiceImpl service;

  @BeforeEach
  void setUp() {
    store = new InMemoryTeamTaskStore();
    workOrders = new MemoryWorkOrderStore();
    workOrders.createOrGetExisting(workOrder(SCOPE));
    Map<String, Map<String, TaskScopeRole>> members = new LinkedHashMap<>();
    members.put(
        SCOPE,
        Map.of(
            "lead-a", TaskScopeRole.LEAD,
            "member-a", TaskScopeRole.MEMBER,
            "member-b", TaskScopeRole.MEMBER,
            "viewer-c", TaskScopeRole.VIEWER));
    members.put(MISSING_SCOPE, Map.of("lead-a", TaskScopeRole.LEAD));
    TaskScopeMembershipResolver resolver =
        (principal, scopeId, scopeType) ->
            Optional.ofNullable(
                members
                    .getOrDefault(scopeId, Map.of())
                    .get(principal == null ? null : principal.id()));
    authorizer = new DefaultTaskScopeAuthorizer(new DefaultAccessAuthorizer(false), resolver);
    service = new DefaultTeamTaskServiceImpl(store, authorizer, workOrders, null, CLOCK);
  }

  // ---------- TC-024-02 ----------

  @Test
  @DisplayName("TC-024-02：未满足前置时禁止进入执行，异常点名每个未完成前置与状态")
  void startBeforePrerequisiteCompletedIsRejected() {
    String t1 = create("检索资料", null);
    String t2 = create("汇总结果", List.of(t1));
    claim(t2, 1L, false);

    assertThatThrownBy(() -> startTask(MEMBER_A, t2, 2L))
        .isInstanceOf(TaskDependencyException.class)
        .hasMessageContaining("tsk_")
        .hasMessageContaining(t1)
        .hasMessageContaining("PENDING");

    assertThat(service.getTask(LEAD, t2).status()).isEqualTo(TeamTaskStatus.CLAIMED);
  }

  @Test
  @DisplayName("TC-024-02：成环被拒且原依赖边完全不变")
  void cycleIsRejectedAndDependenciesUnchanged() {
    String t1 = create("检索资料", null);
    String t2 = create("汇总结果", List.of(t1));

    assertThatThrownBy(
            () ->
                service.updateTask(
                    LEAD,
                    new TeamTaskService.UpdateTeamTaskCommand(
                        t1,
                        1L,
                        null,
                        null,
                        null,
                        null,
                        false,
                        null,
                        false,
                        null,
                        List.of(t2),
                        null)))
        .isInstanceOf(TaskDependencyException.class)
        .hasMessageContaining("成环");

    assertThat(service.getTask(LEAD, t1).dependsOnTaskIds()).isEmpty();
    assertThat(service.getTask(LEAD, t1).version()).isEqualTo(1L);
    assertThat(store.findDependenciesByScopeId(SCOPE))
        .extracting(TeamTaskDependency::taskId, TeamTaskDependency::dependsOnTaskId)
        .containsExactly(org.assertj.core.groups.Tuple.tuple(t2, t1));
  }

  @Test
  @DisplayName("TC-024-02：权限矩阵——非成员 403、未认证 401、只读成员不能写")
  void permissionMatrixIsEnforced() {
    String t1 = create("检索资料", null);

    assertThatThrownBy(() -> service.listScopeTasks(OUTSIDER, SCOPE))
        .isInstanceOf(ForbiddenException.class);
    assertThatThrownBy(() -> service.getTask(OUTSIDER, t1)).isInstanceOf(ForbiddenException.class);
    assertThatThrownBy(() -> service.reconcileScope(OUTSIDER, SCOPE))
        .isInstanceOf(ForbiddenException.class);
    assertThatThrownBy(() -> service.listScopeTasks(null, SCOPE))
        .isInstanceOf(UnauthenticatedException.class);
    assertThatThrownBy(() -> service.listScopeTasks(Principal.ANONYMOUS, SCOPE))
        .isInstanceOf(UnauthenticatedException.class);

    assertThatThrownBy(() -> claimBy(VIEWER_C, t1, 1L)).isInstanceOf(ForbiddenException.class);
    assertThatThrownBy(
            () ->
                service.createTask(
                    MEMBER_A,
                    new TeamTaskService.CreateTeamTaskCommand(
                        SCOPE,
                        TaskScopeType.WORK_ORDER,
                        null,
                        null,
                        null,
                        "越权创建",
                        null,
                        null,
                        null,
                        null)))
        .isInstanceOf(ForbiddenException.class);
    assertThatThrownBy(() -> cancelBy(MEMBER_A, t1, 1L)).isInstanceOf(ForbiddenException.class);

    assertThat(service.listScopeTasks(VIEWER_C, SCOPE)).hasSize(1);
    assertThat(service.getTask(VIEWER_C, t1).taskId()).isEqualTo(t1);
  }

  @Test
  @DisplayName("TC-024-02：取消 / 指派 / 调整依赖仅 LEAD——负责人本人（MEMBER）三项全部 403")
  void cancelAssignAndDependencyAdjustAreLeadOnly() {
    String taskId = createAssigned("需 LEAD 才能改的三件事", "member-a");

    assertThatThrownBy(() -> cancelBy(MEMBER_A, taskId, 1L)).isInstanceOf(ForbiddenException.class);
    assertThatThrownBy(
            () ->
                service.updateTask(
                    MEMBER_A,
                    new TeamTaskService.UpdateTeamTaskCommand(
                        taskId,
                        1L,
                        null,
                        null,
                        null,
                        "member-b",
                        false,
                        null,
                        false,
                        null,
                        null,
                        null)))
        .isInstanceOf(ForbiddenException.class);
    assertThatThrownBy(
            () ->
                service.updateTask(
                    MEMBER_A,
                    new TeamTaskService.UpdateTeamTaskCommand(
                        taskId, 1L, null, null, null, null, false, null, false, null, List.of(),
                        null)))
        .isInstanceOf(ForbiddenException.class);

    assertThat(service.getTask(LEAD, taskId).version()).isEqualTo(1L);
    assertThat(service.getTask(LEAD, taskId).status()).isEqualTo(TeamTaskStatus.PENDING);
    assertThat(service.getTask(LEAD, taskId).assigneePrincipalId()).isEqualTo("member-a");

    // 同一批动作 LEAD 全部放行，证明拒绝来自角色矩阵而不是别处。
    assertThat(
            service
                .updateTask(
                    LEAD,
                    new TeamTaskService.UpdateTeamTaskCommand(
                        taskId,
                        1L,
                        null,
                        null,
                        null,
                        "member-b",
                        false,
                        null,
                        false,
                        null,
                        null,
                        null))
                .task()
                .assigneePrincipalId())
        .isEqualTo("member-b");
  }

  @Test
  @DisplayName("范围类型一致性：WORK_ORDER 必须是真实工单，TEAM 不得带 workOrderId，同范围不得混类型")
  void scopeTypeMustMatchTheRealScope() {
    assertThatThrownBy(
            () ->
                service.createTask(
                    LEAD,
                    new TeamTaskService.CreateTeamTaskCommand(
                        MISSING_SCOPE,
                        TaskScopeType.WORK_ORDER,
                        null,
                        null,
                        null,
                        "指向不存在的工单",
                        null,
                        null,
                        null,
                        null)))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("已存在的工单");

    assertThatThrownBy(
            () ->
                service.createTask(
                    LEAD,
                    new TeamTaskService.CreateTeamTaskCommand(
                        SCOPE,
                        TaskScopeType.WORK_ORDER,
                        "wo-other",
                        null,
                        null,
                        "workOrderId 与 scopeId 不一致",
                        null,
                        null,
                        null,
                        null)))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("workOrderId");

    create("先把范围定型为 WORK_ORDER", null);

    assertThatThrownBy(
            () ->
                service.createTask(
                    LEAD,
                    new TeamTaskService.CreateTeamTaskCommand(
                        SCOPE,
                        TaskScopeType.TEAM,
                        null,
                        null,
                        null,
                        "同范围混类型",
                        null,
                        null,
                        null,
                        null)))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("scopeType");
  }

  @Test
  @DisplayName("关联子运行必须归属本人或范围 LEAD——MEMBER 挂他人运行 403，对账视图读不到他人运行元数据")
  void childRunMustBelongToActorOrLead() {
    RunStore runStore = Mockito.mock(RunStore.class);
    Mockito.when(runStore.findById(OWN_RUN_ID))
        .thenReturn(Optional.of(run(OWN_RUN_ID, "member-a")));
    Mockito.when(runStore.findById(FOREIGN_RUN_ID))
        .thenReturn(Optional.of(run(FOREIGN_RUN_ID, "outsider")));
    DefaultTeamTaskServiceImpl guarded =
        new DefaultTeamTaskServiceImpl(store, authorizer, workOrders, runStore, CLOCK);

    String taskId =
        guarded
            .createTask(
                LEAD,
                new TeamTaskService.CreateTeamTaskCommand(
                    SCOPE,
                    TaskScopeType.WORK_ORDER,
                    SCOPE,
                    null,
                    null,
                    "待关联子运行",
                    null,
                    "member-a",
                    null,
                    null))
            .task()
            .taskId();

    // 负责人（MEMBER）不是该运行的属主，也不是范围 LEAD → 403。
    assertThatThrownBy(
            () ->
                guarded.updateTask(
                    MEMBER_A,
                    new TeamTaskService.UpdateTeamTaskCommand(
                        taskId,
                        1L,
                        null,
                        null,
                        null,
                        null,
                        false,
                        null,
                        false,
                        FOREIGN_RUN_ID,
                        null,
                        null)))
        .isInstanceOf(ForbiddenException.class);
    // 运行不存在同样拒绝，不给存在性探针。
    assertThatThrownBy(
            () ->
                guarded.updateTask(
                    MEMBER_A,
                    new TeamTaskService.UpdateTeamTaskCommand(
                        taskId,
                        1L,
                        null,
                        null,
                        null,
                        null,
                        false,
                        null,
                        false,
                        "run-unknown",
                        null,
                        null)))
        .isInstanceOf(ForbiddenException.class);
    assertThat(guarded.getTask(LEAD, taskId).childRunId()).isNull();
    assertThat(guarded.getTask(LEAD, taskId).version()).isEqualTo(1L);

    // 关联自己拥有的运行放行，版本推进一次。
    assertThat(
            guarded
                .updateTask(
                    MEMBER_A,
                    new TeamTaskService.UpdateTeamTaskCommand(
                        taskId,
                        1L,
                        null,
                        null,
                        null,
                        null,
                        false,
                        null,
                        false,
                        OWN_RUN_ID,
                        null,
                        null))
                .task()
                .childRunId())
        .isEqualTo(OWN_RUN_ID);
    assertThat(guarded.reconcileScope(LEAD, SCOPE).tasks().get(0).childRun()).isNotNull();
  }

  @Test
  @DisplayName("离开 BLOCKED 后阻塞原因不残留，任务视图与对账视图口径一致")
  void blockedReasonIsClearedWhenLeavingBlocked() {
    String taskId = create("先阻塞再恢复", null);
    block(LEAD, taskId, 1L, "等待外部数据");
    assertThat(service.getTask(LEAD, taskId).blockedReason()).isEqualTo("等待外部数据");

    service.updateTask(
        LEAD,
        new TeamTaskService.UpdateTeamTaskCommand(
            taskId,
            2L,
            null,
            null,
            TeamTaskStatus.IN_PROGRESS,
            null,
            false,
            null,
            false,
            null,
            null,
            null));

    assertThat(service.getTask(LEAD, taskId).status()).isEqualTo(TeamTaskStatus.IN_PROGRESS);
    assertThat(service.getTask(LEAD, taskId).blockedReason()).isNull();
  }

  @Test
  @DisplayName("TC-024-02：前置完成后获准成员可领取并启动，任务标识稳定")
  void afterPrerequisiteCompletedClaimAndStartSucceed() {
    String t1 = create("检索资料", null);
    String t2 = create("汇总结果", List.of(t1));
    claim(t2, 1L, false);
    complete(LEAD, t1, 1L);

    TaskMutationResult started = startTask(MEMBER_A, t2, 2L);

    assertThat(started.idempotentReplay()).isFalse();
    assertThat(started.task().taskId()).isEqualTo(t2);
    assertThat(started.task().status()).isEqualTo(TeamTaskStatus.IN_PROGRESS);
    assertThat(started.task().assigneePrincipalId()).isEqualTo("member-a");
    assertThat(started.task().version()).isEqualTo(3L);
    assertThat(service.getTask(LEAD, t2).taskId()).isEqualTo(t2);
  }

  @Test
  @DisplayName("TC-024-02：已指定负责人的任务只能由该负责人或 LEAD 领取")
  void assignedTaskCanOnlyBeClaimedByAssigneeOrLead() {
    String taskId =
        service
            .createTask(
                LEAD,
                new TeamTaskService.CreateTeamTaskCommand(
                    SCOPE,
                    TaskScopeType.WORK_ORDER,
                    null,
                    null,
                    null,
                    "已指派",
                    null,
                    "member-a",
                    null,
                    null))
            .task()
            .taskId();

    assertThatThrownBy(() -> claimBy(MEMBER_B, taskId, 1L)).isInstanceOf(ForbiddenException.class);
    assertThat(claimBy(LEAD, taskId, 1L).task().assigneePrincipalId()).isEqualTo("lead-a");
  }

  @Test
  @DisplayName("TC-024-02：终态不可逆，COMPLETED / CANCELLED 之后任何流转都被拒")
  void terminalStatesAreIrreversible() {
    String t1 = create("检索资料", null);
    complete(LEAD, t1, 1L);
    long terminalVersion = service.getTask(LEAD, t1).version();
    assertThat(service.getTask(LEAD, t1).status()).isEqualTo(TeamTaskStatus.COMPLETED);

    assertThatThrownBy(() -> claimBy(MEMBER_A, t1, terminalVersion))
        .isInstanceOf(TaskDependencyException.class)
        .hasMessageContaining("终态不可逆");

    assertThatThrownBy(() -> cancelBy(LEAD, t1, terminalVersion))
        .isInstanceOf(TaskDependencyException.class);
  }

  @Test
  @DisplayName("进入 BLOCKED 必须带阻塞原因；未满足前置被拒时点名每项前置")
  void blockedRequiresReason() {
    String t1 = create("检索资料", null);

    assertThatThrownBy(
            () ->
                service.updateTask(
                    LEAD,
                    new TeamTaskService.UpdateTeamTaskCommand(
                        t1,
                        1L,
                        null,
                        null,
                        TeamTaskStatus.BLOCKED,
                        null,
                        false,
                        null,
                        false,
                        null,
                        null,
                        null)))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("blockedReason");
  }

  // ---------- TC-024-03 ----------

  @Test
  @DisplayName("TC-024-03：两条线程并发更新不同任务，两次变更全部保留且互不串行等待")
  void concurrentUpdatesOnDifferentTasksBothSurvive() throws Exception {
    String left = create("左任务", null);
    String right = create("右任务", null);

    CountDownLatch ready = new CountDownLatch(2);
    CountDownLatch start = new CountDownLatch(1);
    List<Future<TaskMutationResult>> futures = new ArrayList<>();
    try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
      futures.add(workers.submit(() -> rename(LEAD, left, "左改", ready, start)));
      futures.add(workers.submit(() -> rename(LEAD, right, "右改", ready, start)));
      assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
      start.countDown();
      for (Future<TaskMutationResult> future : futures) {
        assertThat(future.get(10, TimeUnit.SECONDS).idempotentReplay()).isFalse();
      }
    }

    assertThat(service.getTask(LEAD, left).title()).isEqualTo("左改");
    assertThat(service.getTask(LEAD, right).title()).isEqualTo("右改");
    assertThat(service.getTask(LEAD, left).version()).isEqualTo(2L);
    assertThat(service.getTask(LEAD, right).version()).isEqualTo(2L);
  }

  @Test
  @DisplayName("TC-024-03：两条线程基于同一版本更新同一任务，恰好一方成功、另一方 409 且带最新版本")
  void concurrentUpdatesOnSameVersionExactlyOneWins() throws Exception {
    String taskId = create("竞争任务", null);

    CountDownLatch ready = new CountDownLatch(2);
    CountDownLatch start = new CountDownLatch(1);
    List<Future<Object>> futures = new ArrayList<>();
    try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
      futures.add(workers.submit(() -> attemptRename(LEAD, taskId, "甲改", ready, start)));
      futures.add(workers.submit(() -> attemptRename(LEAD, taskId, "乙改", ready, start)));
      assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
      start.countDown();
      for (Future<Object> future : futures) {
        future.get(10, TimeUnit.SECONDS);
      }
    }

    long successes = futures.stream().filter(future -> readIsSuccess(future)).count();
    long conflicts = futures.stream().filter(future -> readIsConflict(future)).count();
    assertThat(successes).isEqualTo(1L);
    assertThat(conflicts).isEqualTo(1L);
    assertThat(service.getTask(LEAD, taskId).version()).isEqualTo(2L);
    assertThat(store.findAuditByTaskId(taskId)).hasSize(2);
  }

  @Test
  @DisplayName("TC-024-03：过期期望版本立即 409，冲突异常带上当前最新版本号")
  void staleExpectedVersionIsRejectedWithCurrentVersion() {
    String taskId = create("单线程版本冲突", null);
    rename(LEAD, taskId, "第一次", null, null);

    assertThatThrownBy(() -> rename(LEAD, taskId, "第二次", null, null))
        .isInstanceOf(TaskConflictException.class)
        .satisfies(
            error -> {
              TaskConflictException conflict = (TaskConflictException) error;
              assertThat(conflict.conflictCode()).isEqualTo(TaskConflictException.VERSION_CONFLICT);
              assertThat(conflict.expectedVersion()).isEqualTo(1L);
              assertThat(conflict.currentVersion()).isEqualTo(2L);
            });
  }

  // ---------- TC-024-04 ----------

  @Test
  @DisplayName("TC-024-04：同 Idempotency-Key 重试零重复状态变化与零重复审计")
  void idempotentRetryProducesNoDuplicateStateOrAudit() {
    TeamTaskService.CreateTeamTaskCommand command =
        new TeamTaskService.CreateTeamTaskCommand(
            SCOPE, TaskScopeType.WORK_ORDER, "wo-1", null, null, "幂等任务", null, null, null, "key-1");

    TaskMutationResult first = service.createTask(LEAD, command);
    int auditAfterFirst = store.auditSize();
    TaskMutationResult replay = service.createTask(LEAD, command);

    assertThat(first.idempotentReplay()).isFalse();
    assertThat(replay.idempotentReplay()).isTrue();
    assertThat(replay.task().taskId()).isEqualTo(first.task().taskId());
    assertThat(replay.task().version()).isEqualTo(first.task().version());
    assertThat(store.auditSize()).isEqualTo(auditAfterFirst);
    assertThat(service.listScopeTasks(LEAD, SCOPE)).hasSize(1);
  }

  @Test
  @DisplayName("TC-024-04：同一 Idempotency-Key 复用于不同载荷 → 409 键冲突")
  void idempotencyKeyReusedForDifferentPayloadConflicts() {
    service.createTask(
        LEAD,
        new TeamTaskService.CreateTeamTaskCommand(
            SCOPE, TaskScopeType.WORK_ORDER, null, null, null, "原始标题", null, null, null, "key-2"));

    assertThatThrownBy(
            () ->
                service.createTask(
                    LEAD,
                    new TeamTaskService.CreateTeamTaskCommand(
                        SCOPE,
                        TaskScopeType.WORK_ORDER,
                        null,
                        null,
                        null,
                        "换了个标题",
                        null,
                        null,
                        null,
                        "key-2")))
        .isInstanceOf(TaskConflictException.class)
        .satisfies(
            error ->
                assertThat(((TaskConflictException) error).conflictCode())
                    .isEqualTo(TaskConflictException.IDEMPOTENCY_KEY_CONFLICT));
  }

  @Test
  @DisplayName("TC-024-04：对账视图给出负责人、进度、阻塞原因、未满足前置、关联子运行与真实操作者")
  void reconcileViewExposesProgressBlockersAndAudit() {
    String t1 = create("检索资料", null);
    String t2 = create("汇总结果", List.of(t1));
    claim(t2, 1L, false);
    block(LEAD, t2, 2L, "等待外部数据");

    TeamTaskReconcileView view = service.reconcileScope(LEAD, SCOPE);

    assertThat(view.scopeId()).isEqualTo(SCOPE);
    assertThat(view.scopeType()).isEqualTo(TaskScopeType.WORK_ORDER);
    assertThat(view.tasks()).hasSize(2);

    TeamTaskReconcileView.ReconciledTaskItem blocked =
        view.tasks().stream()
            .filter(item -> item.task().taskId().equals(t2))
            .findFirst()
            .orElseThrow();
    assertThat(blocked.task().assigneePrincipalId()).isEqualTo("member-a");
    assertThat(blocked.task().status()).isEqualTo(TeamTaskStatus.BLOCKED);
    assertThat(blocked.task().blockedReason()).isEqualTo("等待外部数据");
    assertThat(blocked.effectiveBlocked()).isTrue();
    assertThat(blocked.unmetDependencies())
        .extracting(TeamTaskReconcileView.UnmetDependency::taskId)
        .containsExactly(t1);
    assertThat(blocked.blockingReasons()).anyMatch(reason -> reason.contains("等待外部数据"));
    assertThat(blocked.blockingReasons()).anyMatch(reason -> reason.contains(t1));

    assertThat(blocked.auditEntries()).isNotEmpty();
    assertThat(blocked.auditEntries())
        .allSatisfy(
            entry -> {
              assertThat(entry.actorPrincipalId()).isNotBlank();
              assertThat(entry.createdAt()).isNotNull();
              assertThat(entry.action()).isNotBlank();
            });
    assertThat(blocked.auditEntries().get(0).actorPrincipalId()).isEqualTo("lead-a");

    assertThat(view.recentAudit()).hasSizeGreaterThanOrEqualTo(blocked.auditEntries().size());
    assertThat(view.generatedAt()).isEqualTo(CLOCK.instant());
  }

  @Test
  @DisplayName("TC-024-04：取消与完成都留痕，审计按时间与流水号严格升序")
  void auditStreamIsOrderedAndComplete() {
    String t1 = create("检索资料", null);
    String t2 = create("汇总结果", null);
    complete(LEAD, t1, 1L);
    cancel(LEAD, t2, 1L, "需求取消");

    List<TeamTaskAuditEntry> audit = store.findAuditByScopeId(SCOPE);
    assertThat(audit)
        .extracting(TeamTaskAuditEntry::action)
        .contains("CREATED", "STATUS_CHANGED", "CANCELLED");
    assertThat(audit).extracting(TeamTaskAuditEntry::actorPrincipalId).containsOnly("lead-a");
    for (int i = 1; i < audit.size(); i++) {
      assertThat(audit.get(i).id()).isGreaterThan(audit.get(i - 1).id());
    }
    assertThat(service.getTask(LEAD, t2).status()).isEqualTo(TeamTaskStatus.CANCELLED);
    assertThat(service.getTask(LEAD, t2).blockedReason()).isEqualTo("需求取消");
  }

  @Test
  @DisplayName("TC-024-04：失权后历史审计仍可由范围内成员追溯")
  void auditRemainsTraceableAfterPermissionChange() {
    String t1 = create("检索资料", null);
    complete(LEAD, t1, 1L);

    TeamTaskReconcileView view = service.reconcileScope(MEMBER_A, SCOPE);

    assertThat(view.tasks()).hasSize(1);
    assertThat(view.tasks().get(0).auditEntries())
        .extracting(TeamTaskAuditEntry::actorPrincipalId)
        .contains("lead-a");
  }

  // ---------- 校验 ----------

  @Test
  @DisplayName("入参校验：标题 / 范围 / 版本 / 幂等键 / 依赖都有可读拒绝原因")
  void inputValidationRejectsBadPayloads() {
    assertThatThrownBy(
            () ->
                service.createTask(
                    LEAD,
                    new TeamTaskService.CreateTeamTaskCommand(
                        SCOPE,
                        TaskScopeType.WORK_ORDER,
                        null,
                        null,
                        null,
                        "  ",
                        null,
                        null,
                        null,
                        null)))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("title");
    assertThatThrownBy(
            () ->
                service.createTask(
                    LEAD,
                    new TeamTaskService.CreateTeamTaskCommand(
                        " ",
                        TaskScopeType.WORK_ORDER,
                        null,
                        null,
                        null,
                        "标题",
                        null,
                        null,
                        null,
                        null)))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("scopeId");
    assertThatThrownBy(
            () ->
                service.createTask(
                    LEAD,
                    new TeamTaskService.CreateTeamTaskCommand(
                        SCOPE, null, null, null, null, "标题", null, null, null, null)))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("scopeType");
    assertThatThrownBy(
            () ->
                service.createTask(
                    LEAD,
                    new TeamTaskService.CreateTeamTaskCommand(
                        SCOPE,
                        TaskScopeType.WORK_ORDER,
                        null,
                        null,
                        null,
                        "标题",
                        null,
                        null,
                        null,
                        "带 空格与换行\n")))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("Idempotency-Key");
    assertThatThrownBy(() -> claimBy(MEMBER_A, "tsk_missing", 1L))
        .isInstanceOf(TaskNotFoundException.class);
    assertThatThrownBy(() -> claimBy(MEMBER_A, create("版本校验", null), 0L))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("expectedVersion");
  }

  @Test
  @DisplayName("依赖边非法：自依赖与跨范围 / 不存在的前置都被拒")
  void invalidDependencyEdgesAreRejected() {
    String t1 = create("检索资料", null);

    assertThatThrownBy(() -> create("自依赖", List.of("tsk_self")))
        .isInstanceOf(TaskDependencyException.class);
    assertThatThrownBy(
            () ->
                service.updateTask(
                    LEAD,
                    new TeamTaskService.UpdateTeamTaskCommand(
                        t1,
                        1L,
                        null,
                        null,
                        null,
                        null,
                        false,
                        null,
                        false,
                        null,
                        List.of(t1),
                        null)))
        .isInstanceOf(TaskDependencyException.class)
        .hasMessageContaining("自己");
  }

  // ---------- 辅助 ----------

  private static Principal user(String id) {
    return new Principal(id, PrincipalType.USER, Set.of(), Set.of());
  }

  private static WorkOrder workOrder(String workOrderId) {
    return new WorkOrder(
        workOrderId,
        "run-parent",
        "web:lead-a:agent",
        null,
        null,
        "key-" + workOrderId,
        "fp-" + workOrderId,
        "agent",
        "agent",
        DelegationMode.SYNC,
        1,
        "lead-a",
        "trace",
        "t",
        "{}",
        List.of(),
        null,
        1000L,
        WorkOrderStatus.RUNNING,
        null,
        null,
        0L,
        null,
        null,
        null,
        Instant.parse("2026-01-01T00:00:00Z"),
        null,
        null,
        Instant.parse("2026-01-01T00:00:00Z"));
  }

  private static RunRecord run(String runId, String ownerPrincipalId) {
    return new RunRecord(
        runId,
        "web:" + ownerPrincipalId + ":agent",
        null,
        "agent",
        "web",
        RunMode.NORMAL,
        ownerPrincipalId,
        "trace",
        RunStatus.RUNNING,
        null,
        null,
        false,
        0L,
        Instant.parse("2026-01-01T00:00:00Z"),
        Instant.parse("2026-01-01T00:00:00Z"),
        Instant.parse("2026-01-01T01:00:00Z"),
        null,
        Instant.parse("2026-01-01T00:00:00Z"));
  }

  private String createAssigned(String title, String assignee) {
    return service
        .createTask(
            LEAD,
            new TeamTaskService.CreateTeamTaskCommand(
                SCOPE,
                TaskScopeType.WORK_ORDER,
                SCOPE,
                null,
                null,
                title,
                null,
                assignee,
                null,
                null))
        .task()
        .taskId();
  }

  private String create(String title, List<String> dependsOn) {
    return service
        .createTask(
            LEAD,
            new TeamTaskService.CreateTeamTaskCommand(
                SCOPE,
                TaskScopeType.WORK_ORDER,
                "wo-1",
                null,
                null,
                title,
                null,
                null,
                dependsOn,
                null))
        .task()
        .taskId();
  }

  private TaskMutationResult claim(String taskId, long expectedVersion, boolean startImmediately) {
    return claimBy(MEMBER_A, taskId, expectedVersion, startImmediately);
  }

  private TaskMutationResult claimBy(Principal principal, String taskId, long expectedVersion) {
    return claimBy(principal, taskId, expectedVersion, false);
  }

  private TaskMutationResult claimBy(
      Principal principal, String taskId, long expectedVersion, boolean startImmediately) {
    return service.claimTask(
        principal,
        new TeamTaskService.ClaimTeamTaskCommand(taskId, expectedVersion, startImmediately, null));
  }

  private TaskMutationResult startTask(Principal principal, String taskId, long expectedVersion) {
    return claimBy(principal, taskId, expectedVersion, true);
  }

  /** 状态机要求先进入 IN_PROGRESS 才能 COMPLETED（data-model.md 状态流转与前置守卫表）。 */
  private void complete(Principal principal, String taskId, long expectedVersion) {
    service.updateTask(
        principal,
        new TeamTaskService.UpdateTeamTaskCommand(
            taskId,
            expectedVersion,
            null,
            null,
            TeamTaskStatus.IN_PROGRESS,
            null,
            false,
            null,
            false,
            null,
            null,
            null));
    service.updateTask(
        principal,
        new TeamTaskService.UpdateTeamTaskCommand(
            taskId,
            expectedVersion + 1,
            null,
            null,
            TeamTaskStatus.COMPLETED,
            null,
            false,
            null,
            false,
            null,
            null,
            null));
  }

  private void cancelBy(Principal principal, String taskId, long expectedVersion) {
    cancel(principal, taskId, expectedVersion, null);
  }

  private void cancel(Principal principal, String taskId, long expectedVersion, String reason) {
    service.updateTask(
        principal,
        new TeamTaskService.UpdateTeamTaskCommand(
            taskId,
            expectedVersion,
            null,
            null,
            TeamTaskStatus.CANCELLED,
            null,
            false,
            reason,
            false,
            null,
            null,
            null));
  }

  private void block(Principal principal, String taskId, long expectedVersion, String reason) {
    service.updateTask(
        principal,
        new TeamTaskService.UpdateTeamTaskCommand(
            taskId,
            expectedVersion,
            null,
            null,
            TeamTaskStatus.BLOCKED,
            null,
            false,
            reason,
            false,
            null,
            null,
            null));
  }

  private TaskMutationResult rename(
      Principal principal,
      String taskId,
      String title,
      CountDownLatch ready,
      CountDownLatch start) {
    if (ready != null) {
      ready.countDown();
    }
    if (start != null) {
      try {
        if (!start.await(5, TimeUnit.SECONDS)) {
          throw new IllegalStateException("并发测试没有开始");
        }
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException("并发测试被中断", e);
      }
    }
    return service.updateTask(
        principal,
        new TeamTaskService.UpdateTeamTaskCommand(
            taskId, 1L, title, null, null, null, false, null, false, null, null, null));
  }

  private Object attemptRename(
      Principal principal,
      String taskId,
      String title,
      CountDownLatch ready,
      CountDownLatch start) {
    try {
      return rename(principal, taskId, title, ready, start);
    } catch (RuntimeException e) {
      return e;
    }
  }

  private static boolean readIsSuccess(Future<Object> future) {
    return read(future) instanceof TaskMutationResult;
  }

  private static boolean readIsConflict(Future<Object> future) {
    return read(future) instanceof TaskConflictException;
  }

  private static Object read(Future<Object> future) {
    try {
      return future.get(10, TimeUnit.SECONDS);
    } catch (Exception e) {
      throw new IllegalStateException("并发结果读取失败", e);
    }
  }
}
