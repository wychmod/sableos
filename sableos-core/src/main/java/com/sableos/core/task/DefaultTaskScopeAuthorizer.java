package com.sableos.core.task;

import com.sableos.core.security.AccessAuthorizer;
import com.sableos.core.security.ForbiddenException;
import com.sableos.core.security.Principal;
import java.util.Optional;

/**
 * {@link TaskScopeAuthorizer} 的默认实现（024）：018 可信身份 + 范围角色矩阵 + 任务归属边界。
 *
 * <p>动作矩阵：
 *
 * <ul>
 *   <li>{@code VIEW} / {@code RECONCILE}：{@code VIEWER} 及以上
 *   <li>{@code CLAIM}：{@code MEMBER} 及以上；任务已指定负责人时仅该负责人或 {@code LEAD} 可领
 *   <li>{@code UPDATE}：{@code MEMBER} 仅可更新自己负责的任务；{@code LEAD} 可更新范围内任意任务
 *   <li>{@code CREATE} / {@code ASSIGN} / {@code ADJUST_DEPENDENCIES} / {@code CANCEL}：{@code LEAD}
 * </ul>
 *
 * <p>系统管理员（{@code principal.isAdmin()}）视同 {@code LEAD}。非成员与越权一律抛 {@link ForbiddenException}（403），
 * 异常消息固定话术，不含任务内容。
 */
public final class DefaultTaskScopeAuthorizer implements TaskScopeAuthorizer {

  private final AccessAuthorizer accessAuthorizer;
  private final TaskScopeMembershipResolver membershipResolver;

  public DefaultTaskScopeAuthorizer(
      AccessAuthorizer accessAuthorizer, TaskScopeMembershipResolver membershipResolver) {
    this.accessAuthorizer = accessAuthorizer;
    this.membershipResolver = membershipResolver;
  }

  @Override
  public void requireScopeAccess(
      Principal principal,
      String scopeId,
      TaskScopeType scopeType,
      TaskAction action,
      TeamTask task) {
    Principal current = accessAuthorizer.requireAuthenticated(principal);
    if (current.isAdmin()) {
      return;
    }
    Optional<TaskScopeRole> role = membershipResolver.resolveRole(current, scopeId, scopeType);
    if (role.isEmpty()) {
      throw new ForbiddenException("Access denied");
    }
    TaskScopeRole actual = role.get();
    if (!actual.covers(requiredRole(action))) {
      throw new ForbiddenException("Access denied");
    }
    enforceAssigneeBoundary(current, actual, action, task);
  }

  private static void enforceAssigneeBoundary(
      Principal current, TaskScopeRole actual, TaskAction action, TeamTask task) {
    if (task == null || actual == TaskScopeRole.LEAD) {
      return;
    }
    String assignee = task.assigneePrincipalId();
    boolean mine = assignee != null && assignee.equals(current.id());
    if (action == TaskAction.CLAIM && assignee != null && !mine) {
      throw new ForbiddenException("Access denied");
    }
    if (action == TaskAction.UPDATE && !mine) {
      throw new ForbiddenException("Access denied");
    }
  }

  private static TaskScopeRole requiredRole(TaskAction action) {
    if (action == null) {
      throw new IllegalArgumentException("action 不能为空");
    }
    switch (action) {
      case VIEW:
      case RECONCILE:
        return TaskScopeRole.VIEWER;
      case CLAIM:
      case UPDATE:
        return TaskScopeRole.MEMBER;
      case CREATE:
      case ASSIGN:
      case ADJUST_DEPENDENCIES:
      case CANCEL:
        return TaskScopeRole.LEAD;
      default:
        return TaskScopeRole.LEAD;
    }
  }
}
