package com.sableos.core.task;

import com.sableos.core.security.Principal;

/**
 * 共享任务范围级对象授权（024）。强制先过 018 可信身份（401），再按范围角色与任务归属判定（403）。
 *
 * <p>非成员一律 403，响应体绝不回显任务标题、描述、依赖或审计内容（零信息泄露）。
 */
public interface TaskScopeAuthorizer {

  /**
   * @param principal 服务端已验证主体（匿名会先被 018 {@code requireAuthenticated} 拦成 401）
   * @param scopeId 范围标识
   * @param scopeType 范围类型
   * @param action 本次动作
   * @param task 动作为 {@code CLAIM} / {@code UPDATE} / 单任务 {@code VIEW} 时传入目标任务，用于核验归属人边界；范围级动作传 null
   */
  void requireScopeAccess(
      Principal principal,
      String scopeId,
      TaskScopeType scopeType,
      TaskAction action,
      TeamTask task);
}
