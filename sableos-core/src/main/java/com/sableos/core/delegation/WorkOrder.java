package com.sableos.core.delegation;

import java.time.Instant;
import java.util.List;

/** 工单领域聚合：一次受控委派的持久化视图，与 {@code work_orders} 表一一对应。 */
public record WorkOrder(
    String workOrderId,
    String parentRunId,
    String parentSessionId,
    String childRunId,
    String childSessionId,
    String idempotencyKey,
    String requestFingerprint,
    String parentProfileName,
    String targetProfileName,
    DelegationMode mode,
    int depth,
    String ownerPrincipalId,
    String traceId,
    String taskTitle,
    String taskInputJson,
    List<String> grantedTools,
    String workspaceId,
    Long budgetMs,
    WorkOrderStatus status,
    String resultSummary,
    String errorMessage,
    long activeDurationMs,
    Integer promptTokens,
    Integer completionTokens,
    Integer totalTokens,
    Instant createdAt,
    Instant startedAt,
    Instant finishedAt,
    Instant updatedAt,
    /** 054：续派来源工单；首次派工为 {@code null}。 */
    String sourceWorkOrderId) {

  public WorkOrder {
    grantedTools = (grantedTools == null) ? List.of() : List.copyOf(grantedTools);
  }

  /**
   * 054 之前的 29 参兼容构造器（来源工单为空）。
   *
   * <p>保留它是为了让既有调用点（历史测试夹具、外部装配）不改一行仍可编译；语义等价于「首次派工」。
   */
  public WorkOrder(
      String workOrderId,
      String parentRunId,
      String parentSessionId,
      String childRunId,
      String childSessionId,
      String idempotencyKey,
      String requestFingerprint,
      String parentProfileName,
      String targetProfileName,
      DelegationMode mode,
      int depth,
      String ownerPrincipalId,
      String traceId,
      String taskTitle,
      String taskInputJson,
      List<String> grantedTools,
      String workspaceId,
      Long budgetMs,
      WorkOrderStatus status,
      String resultSummary,
      String errorMessage,
      long activeDurationMs,
      Integer promptTokens,
      Integer completionTokens,
      Integer totalTokens,
      Instant createdAt,
      Instant startedAt,
      Instant finishedAt,
      Instant updatedAt) {
    this(
        workOrderId,
        parentRunId,
        parentSessionId,
        childRunId,
        childSessionId,
        idempotencyKey,
        requestFingerprint,
        parentProfileName,
        targetProfileName,
        mode,
        depth,
        ownerPrincipalId,
        traceId,
        taskTitle,
        taskInputJson,
        grantedTools,
        workspaceId,
        budgetMs,
        status,
        resultSummary,
        errorMessage,
        activeDurationMs,
        promptTokens,
        completionTokens,
        totalTokens,
        createdAt,
        startedAt,
        finishedAt,
        updatedAt,
        null);
  }

  /** 以新状态与更新时间派生副本（不可变聚合）。 */
  public WorkOrder withStatus(WorkOrderStatus next, Instant updatedAt) {
    return new WorkOrder(
        workOrderId,
        parentRunId,
        parentSessionId,
        childRunId,
        childSessionId,
        idempotencyKey,
        requestFingerprint,
        parentProfileName,
        targetProfileName,
        mode,
        depth,
        ownerPrincipalId,
        traceId,
        taskTitle,
        taskInputJson,
        grantedTools,
        workspaceId,
        budgetMs,
        next,
        resultSummary,
        errorMessage,
        activeDurationMs,
        promptTokens,
        completionTokens,
        totalTokens,
        createdAt,
        startedAt,
        finishedAt,
        updatedAt,
        sourceWorkOrderId);
  }
}
