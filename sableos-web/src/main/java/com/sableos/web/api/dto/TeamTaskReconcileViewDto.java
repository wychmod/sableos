package com.sableos.web.api.dto;

import java.util.List;

/**
 * 范围工单对账视图（024）。
 *
 * @param scopeId 范围标识
 * @param scopeType 范围类型
 * @param workOrder 关联工单摘要，可空
 * @param tasks 逐任务对账项
 * @param recentAudit 范围内的审计记录（按时间与流水号升序，最多保留最近 500 条）
 * @param generatedAt 视图生成时间（ISO-8601）
 */
public record TeamTaskReconcileViewDto(
    String scopeId,
    String scopeType,
    WorkOrderSummaryView workOrder,
    List<ReconciledTaskView> tasks,
    List<TeamTaskAuditView> recentAudit,
    String generatedAt) {

  public TeamTaskReconcileViewDto {
    tasks = (tasks == null) ? List.of() : List.copyOf(tasks);
    recentAudit = (recentAudit == null) ? List.of() : List.copyOf(recentAudit);
  }

  /** 023 工单摘要。 */
  public record WorkOrderSummaryView(
      String workOrderId,
      String status,
      String parentRunId,
      String childSessionId,
      String childRunId) {}

  /** 018 子运行摘要。 */
  public record ChildRunSummaryView(
      String runId, String status, String terminalReason, String sessionId, String finishedAt) {}

  /** 未满足的前置依赖。 */
  public record UnmetDependencyView(
      String taskId, String title, String status, String blockedReason) {}

  /**
   * 单项任务的对账项。
   *
   * @param task 任务快照
   * @param effectiveBlocked 是否处于有效阻塞
   * @param unmetDependencies 未满足前置
   * @param blockingReasons 可读阻塞原因
   * @param childRun 关联子运行摘要，可空
   * @param auditEntries 该任务的审计流
   */
  public record ReconciledTaskView(
      TeamTaskView task,
      boolean effectiveBlocked,
      List<UnmetDependencyView> unmetDependencies,
      List<String> blockingReasons,
      ChildRunSummaryView childRun,
      List<TeamTaskAuditView> auditEntries) {

    public ReconciledTaskView {
      unmetDependencies = (unmetDependencies == null) ? List.of() : List.copyOf(unmetDependencies);
      blockingReasons = (blockingReasons == null) ? List.of() : List.copyOf(blockingReasons);
      auditEntries = (auditEntries == null) ? List.of() : List.copyOf(auditEntries);
    }
  }

  /**
   * 审计记录视图。
   *
   * @param id 流水号
   * @param taskId 目标任务
   * @param scopeId 范围
   * @param action 动作
   * @param actorPrincipalId 实际操作者
   * @param fromStatus 变更前状态，可空
   * @param toStatus 变更后状态
   * @param fromVersion 变更前版本，可空
   * @param toVersion 变更后版本
   * @param traceId 链路标识，可空
   * @param createdAt 落库时间（ISO-8601）
   */
  public record TeamTaskAuditView(
      long id,
      String taskId,
      String scopeId,
      String action,
      String actorPrincipalId,
      String fromStatus,
      String toStatus,
      Long fromVersion,
      long toVersion,
      String traceId,
      String createdAt) {}
}
