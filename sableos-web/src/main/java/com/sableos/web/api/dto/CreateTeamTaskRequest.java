package com.sableos.web.api.dto;

import java.util.List;

/**
 * 创建共享任务请求（024）。
 *
 * @param scopeType 范围类型：{@code WORK_ORDER} / {@code TEAM}
 * @param title 标题（必填，≤256）
 * @param description 说明，可空
 * @param assigneePrincipalId 初始负责人，可空
 * @param dependsOnTaskIds 前置依赖任务 ID 列表，可空
 * @param workOrderId 关联工单，可空
 * @param childRunId 关联子运行，可空
 * @param sessionId 关联会话，可空
 * @param idempotencyKey 幂等键，可空；也可由请求头 {@code Idempotency-Key} 提供
 */
public record CreateTeamTaskRequest(
    String scopeType,
    String title,
    String description,
    String assigneePrincipalId,
    List<String> dependsOnTaskIds,
    String workOrderId,
    String childRunId,
    String sessionId,
    String idempotencyKey) {

  public CreateTeamTaskRequest {
    dependsOnTaskIds = (dependsOnTaskIds == null) ? null : List.copyOf(dependsOnTaskIds);
  }
}
