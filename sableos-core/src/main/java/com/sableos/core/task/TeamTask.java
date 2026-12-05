package com.sableos.core.task;

import java.time.Instant;
import java.util.List;

/**
 * 共享任务领域视图（024），与 {@code team_tasks} 表一一对应。
 *
 * @param taskId 稳定唯一任务标识（{@code tsk_} + 24 位小写 hex）
 * @param scopeId 所属协作范围标识
 * @param scopeType 范围类型
 * @param workOrderId 关联 023 工单，可空
 * @param childRunId 关联 018 / 023 子运行，可空
 * @param sessionId 关联会话，可空
 * @param title 标题
 * @param description 说明，可空
 * @param status 当前状态
 * @param assigneePrincipalId 当前负责人，可空
 * @param createdByPrincipalId 创建人
 * @param blockedReason 手工声明的阻塞原因，可空
 * @param version 乐观并发版本号，初始 1
 * @param dependsOnTaskIds 前置依赖任务 ID 列表
 * @param createdAt 创建时间
 * @param updatedAt 最近变更时间
 * @param completedAt 进入 {@code COMPLETED} 的时刻，可空
 */
public record TeamTask(
    String taskId,
    String scopeId,
    TaskScopeType scopeType,
    String workOrderId,
    String childRunId,
    String sessionId,
    String title,
    String description,
    TeamTaskStatus status,
    String assigneePrincipalId,
    String createdByPrincipalId,
    String blockedReason,
    long version,
    List<String> dependsOnTaskIds,
    Instant createdAt,
    Instant updatedAt,
    Instant completedAt) {

  public TeamTask {
    dependsOnTaskIds = (dependsOnTaskIds == null) ? List.of() : List.copyOf(dependsOnTaskIds);
  }

  /** 以新的可变字段派生副本（不可变聚合），版本号由存储层条件 CAS 递增。 */
  public TeamTask withMutation(
      String nextTitle,
      String nextDescription,
      TeamTaskStatus nextStatus,
      String nextAssignee,
      String nextBlockedReason,
      String nextChildRunId,
      List<String> nextDependsOnTaskIds,
      Instant nextUpdatedAt,
      Instant nextCompletedAt) {
    return new TeamTask(
        taskId,
        scopeId,
        scopeType,
        workOrderId,
        nextChildRunId,
        sessionId,
        nextTitle,
        nextDescription,
        nextStatus,
        nextAssignee,
        createdByPrincipalId,
        nextBlockedReason,
        version,
        nextDependsOnTaskIds,
        createdAt,
        nextUpdatedAt,
        nextCompletedAt);
  }
}
