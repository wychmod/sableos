package com.sableos.core.task;

import com.sableos.core.security.Principal;
import java.util.ArrayList;
import java.util.List;

/** 共享任务编排契约（024）。全部方法先过 {@link TaskScopeAuthorizer}（401 / 403），再做幂等查重、状态机与 DAG 校验、 版本 CAS 与审计落库。 */
public interface TeamTaskService {

  /**
   * 校验前置依赖 ID 列表：{@code null} 保持 {@code null}（语义是「未提供」），空值元素直接拒绝。
   *
   * <p>返回的是可变的防御性副本；命令 record 在紧凑构造器里再套一层 {@code List.copyOf} 保证不可变。
   */
  static List<String> requireDependencyIds(List<String> ids) {
    if (ids == null) {
      return null;
    }
    List<String> copy = new ArrayList<>(ids.size());
    for (String id : ids) {
      if (id == null || id.isBlank()) {
        throw new IllegalArgumentException("dependsOnTaskIds 不能包含空值");
      }
      copy.add(id);
    }
    return copy;
  }

  /**
   * 创建共享任务。
   *
   * @param principal 服务端已验证主体
   * @param command 创建命令
   * @return 变更结果（幂等重放时 {@code idempotentReplay = true}）
   */
  TaskMutationResult createTask(Principal principal, CreateTeamTaskCommand command);

  /**
   * 查询单个共享任务（非范围成员 403，不存在 404）。
   *
   * @param principal 服务端已验证主体
   * @param taskId 任务标识
   * @return 任务快照
   */
  TeamTask getTask(Principal principal, String taskId);

  /**
   * 列出范围内的全部共享任务。
   *
   * @param principal 服务端已验证主体
   * @param scopeId 范围标识
   * @return 按 {@code createdAt ASC, taskId ASC} 排序的任务列表
   */
  List<TeamTask> listScopeTasks(Principal principal, String scopeId);

  /**
   * 领取共享任务。
   *
   * @param principal 服务端已验证主体
   * @param command 领取命令
   * @return 变更结果
   */
  TaskMutationResult claimTask(Principal principal, ClaimTeamTaskCommand command);

  /**
   * 单项更新共享任务（状态、标题、说明、负责人、阻塞原因、子运行关联、依赖集合）。
   *
   * @param principal 服务端已验证主体
   * @param command 更新命令
   * @return 变更结果
   */
  TaskMutationResult updateTask(Principal principal, UpdateTeamTaskCommand command);

  /**
   * 读取范围对账视图。
   *
   * @param principal 服务端已验证主体
   * @param scopeId 范围标识
   * @return 对账聚合视图
   */
  TeamTaskReconcileView reconcileScope(Principal principal, String scopeId);

  /**
   * 创建命令。
   *
   * @param scopeId 范围标识
   * @param scopeType 范围类型
   * @param workOrderId 关联工单，可空
   * @param childRunId 关联子运行，可空
   * @param sessionId 关联会话，可空
   * @param title 标题
   * @param description 说明，可空
   * @param assigneePrincipalId 初始负责人，可空
   * @param dependsOnTaskIds 前置依赖任务 ID 列表，可空
   * @param idempotencyKey 幂等键，可空
   */
  record CreateTeamTaskCommand(
      String scopeId,
      TaskScopeType scopeType,
      String workOrderId,
      String childRunId,
      String sessionId,
      String title,
      String description,
      String assigneePrincipalId,
      List<String> dependsOnTaskIds,
      String idempotencyKey) {

    public CreateTeamTaskCommand {
      dependsOnTaskIds =
          (dependsOnTaskIds == null) ? null : List.copyOf(requireDependencyIds(dependsOnTaskIds));
    }
  }

  /**
   * 领取命令。
   *
   * @param taskId 任务标识
   * @param expectedVersion 期望版本号
   * @param startImmediately 是否立即进入执行（要求全部前置已完成）
   * @param idempotencyKey 幂等键，可空
   */
  record ClaimTeamTaskCommand(
      String taskId, long expectedVersion, boolean startImmediately, String idempotencyKey) {}

  /**
   * 更新命令。{@code null} 表示不修改该字段。
   *
   * @param taskId 任务标识
   * @param expectedVersion 期望版本号
   * @param title 新标题
   * @param description 新说明
   * @param status 新状态
   * @param assigneePrincipalId 新负责人
   * @param clearAssignee 是否清空负责人
   * @param blockedReason 新阻塞原因
   * @param clearBlockedReason 是否清空阻塞原因
   * @param childRunId 新关联子运行
   * @param dependsOnTaskIds 新前置依赖集合（非 null 表示全量替换）
   * @param idempotencyKey 幂等键，可空
   */
  record UpdateTeamTaskCommand(
      String taskId,
      long expectedVersion,
      String title,
      String description,
      TeamTaskStatus status,
      String assigneePrincipalId,
      boolean clearAssignee,
      String blockedReason,
      boolean clearBlockedReason,
      String childRunId,
      List<String> dependsOnTaskIds,
      String idempotencyKey) {

    public UpdateTeamTaskCommand {
      dependsOnTaskIds =
          (dependsOnTaskIds == null) ? null : List.copyOf(requireDependencyIds(dependsOnTaskIds));
    }
  }
}
