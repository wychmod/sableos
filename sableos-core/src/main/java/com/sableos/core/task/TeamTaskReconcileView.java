package com.sableos.core.task;

import java.time.Instant;
import java.util.List;

/**
 * 范围工单对账视图（024）：单次只读聚合任务进度、负责人、未满足依赖与阻塞原因、关联 023 工单与 018 子运行，以及重要变更审计流。
 *
 * @param scopeId 范围标识
 * @param scopeType 范围类型
 * @param workOrder 关联工单摘要，可空
 * @param tasks 逐任务对账项
 * @param recentAudit 范围内的审计记录（按 {@code createdAt ASC, id ASC}，最多保留最近 {@code
 *     DefaultTeamTaskServiceImpl#MAX_RECONCILE_AUDIT_ENTRIES} 条）
 * @param generatedAt 视图生成时间
 */
public record TeamTaskReconcileView(
    String scopeId,
    TaskScopeType scopeType,
    WorkOrderSummary workOrder,
    List<ReconciledTaskItem> tasks,
    List<TeamTaskAuditEntry> recentAudit,
    Instant generatedAt) {

  public TeamTaskReconcileView {
    tasks = (tasks == null) ? List.of() : List.copyOf(tasks);
    recentAudit = (recentAudit == null) ? List.of() : List.copyOf(recentAudit);
  }

  /** 023 工单摘要。 */
  public record WorkOrderSummary(
      String workOrderId,
      String status,
      String parentRunId,
      String childSessionId,
      String childRunId) {}

  /** 018 子运行摘要。 */
  public record ChildRunSummary(
      String runId, String status, String terminalReason, String sessionId, Instant finishedAt) {}

  /** 未满足的前置依赖。 */
  public record UnmetDependency(
      String taskId, String title, TeamTaskStatus status, String blockedReason) {}

  /**
   * 单项任务的对账项。
   *
   * @param task 任务快照
   * @param effectiveBlocked 是否处于有效阻塞（手工阻塞或存在未满足前置）
   * @param unmetDependencies 未满足的前置依赖
   * @param blockingReasons 可读阻塞原因
   * @param childRun 关联子运行摘要，可空
   * @param auditEntries 该任务的审计流（最多保留最近 {@code DefaultTeamTaskServiceImpl#MAX_TASK_AUDIT_ENTRIES} 条）
   */
  public record ReconciledTaskItem(
      TeamTask task,
      boolean effectiveBlocked,
      List<UnmetDependency> unmetDependencies,
      List<String> blockingReasons,
      ChildRunSummary childRun,
      List<TeamTaskAuditEntry> auditEntries) {

    public ReconciledTaskItem {
      unmetDependencies = (unmetDependencies == null) ? List.of() : List.copyOf(unmetDependencies);
      blockingReasons = (blockingReasons == null) ? List.of() : List.copyOf(blockingReasons);
      auditEntries = (auditEntries == null) ? List.of() : List.copyOf(auditEntries);
    }
  }
}
