package com.sableos.core.delegation;

/**
 * 派工结果。
 *
 * @param workOrder 落库后的工单
 * @param deduplicated 是否命中幂等重放（true 时未新建子会话 / 子运行、未产生额外执行）
 * @param summaryForParent 回传父会话的脱敏摘要（不含子会话原始历史）
 */
public record WorkOrderOutcome(
    WorkOrder workOrder, boolean deduplicated, String summaryForParent) {}
