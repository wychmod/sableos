package com.sableos.web.api.dto;

import java.util.List;

/**
 * 共享任务视图（024）。
 *
 * @param taskId 稳定任务标识
 * @param scopeId 协作范围标识
 * @param scopeType 范围类型（{@code WORK_ORDER} / {@code TEAM}）
 * @param workOrderId 关联工单，可空
 * @param childRunId 关联子运行，可空
 * @param sessionId 关联会话，可空
 * @param title 标题
 * @param description 说明，可空
 * @param status 状态
 * @param assigneePrincipalId 当前负责人，可空
 * @param createdByPrincipalId 创建人
 * @param blockedReason 阻塞原因，可空
 * @param version 乐观并发版本号
 * @param dependsOnTaskIds 前置依赖任务 ID
 * @param createdAt 创建时间（ISO-8601）
 * @param updatedAt 最近变更时间（ISO-8601）
 * @param completedAt 完成时间（ISO-8601），可空
 */
public record TeamTaskView(
    String taskId,
    String scopeId,
    String scopeType,
    String workOrderId,
    String childRunId,
    String sessionId,
    String title,
    String description,
    String status,
    String assigneePrincipalId,
    String createdByPrincipalId,
    String blockedReason,
    long version,
    List<String> dependsOnTaskIds,
    String createdAt,
    String updatedAt,
    String completedAt) {

  public TeamTaskView {
    dependsOnTaskIds = (dependsOnTaskIds == null) ? List.of() : List.copyOf(dependsOnTaskIds);
  }
}
