package com.sableos.web.api.dto;

import java.util.List;

/**
 * 单项更新共享任务请求（024）。字段为 null 表示不改。
 *
 * @param expectedVersion 期望版本号（响应 ETag 的数值）；与 {@code If-Match} 头二选一，两者同时出现必须一致
 * @param title 新标题
 * @param description 新说明
 * @param status 新状态
 * @param assigneePrincipalId 新负责人（需负责人权限）
 * @param clearAssignee 是否清空负责人
 * @param blockedReason 新阻塞原因
 * @param clearBlockedReason 是否清空阻塞原因
 * @param childRunId 新关联子运行
 * @param dependsOnTaskIds 新前置依赖集合（非 null 表示全量替换，需负责人权限）
 * @param idempotencyKey 幂等键，可空；也可由请求头 {@code Idempotency-Key} 提供
 */
public record UpdateTeamTaskRequest(
    Long expectedVersion,
    String title,
    String description,
    String status,
    String assigneePrincipalId,
    Boolean clearAssignee,
    String blockedReason,
    Boolean clearBlockedReason,
    String childRunId,
    List<String> dependsOnTaskIds,
    String idempotencyKey) {

  public UpdateTeamTaskRequest {
    dependsOnTaskIds = (dependsOnTaskIds == null) ? null : List.copyOf(dependsOnTaskIds);
  }
}
