package com.sableos.web.api.dto;

import com.sableos.core.delegation.WorkOrder;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.List;

/** 023：受控子工单视图。只含引用、状态与摘要，不含子会话原始历史。 */
@SuppressFBWarnings(value = "EI_EXPOSE_REP", justification = "grantedTools 为不可变列表，记录只读展示。")
public record WorkOrderView(
    String workOrderId,
    String parentRunId,
    String parentSessionId,
    String childRunId,
    String childSessionId,
    String idempotencyKey,
    String parentProfileName,
    String targetProfileName,
    String mode,
    int depth,
    String taskTitle,
    String taskInput,
    List<String> grantedTools,
    Long budgetMs,
    String status,
    String resultSummary,
    String errorMessage,
    long activeDurationMs,
    Integer promptTokens,
    Integer completionTokens,
    Integer totalTokens,
    String createdAt,
    String startedAt,
    String finishedAt,
    String updatedAt) {

  /** 由领域对象映射（时间统一 ISO-8601 字符串）。 */
  public static WorkOrderView from(WorkOrder order) {
    return new WorkOrderView(
        order.workOrderId(),
        order.parentRunId(),
        order.parentSessionId(),
        order.childRunId(),
        order.childSessionId(),
        order.idempotencyKey(),
        order.parentProfileName(),
        order.targetProfileName(),
        order.mode().name(),
        order.depth(),
        order.taskTitle(),
        order.taskInputJson(),
        order.grantedTools(),
        order.budgetMs(),
        order.status().name(),
        order.resultSummary(),
        order.errorMessage(),
        order.activeDurationMs(),
        order.promptTokens(),
        order.completionTokens(),
        order.totalTokens(),
        text(order.createdAt()),
        text(order.startedAt()),
        text(order.finishedAt()),
        text(order.updatedAt()));
  }

  private static String text(java.time.Instant instant) {
    return instant == null ? null : instant.toString();
  }
}
