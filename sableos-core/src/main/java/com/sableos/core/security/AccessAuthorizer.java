package com.sableos.core.security;

import com.sableos.core.run.RunRecord;
import com.sableos.core.session.Session;

/** 会话和运行的对象级授权。新入口先要求已认证，再按归属判断。 */
public interface AccessAuthorizer {

  /** 新入口必调。匿名或空主体抛 401。 */
  Principal requireAuthenticated(Principal principal);

  /**
   * 028：管理端点必调 —— 未认证 401，已认证但非管理员 403。
   *
   * <p>默认实现复用 {@link #requireAuthenticated} 并补管理员判定；Skill 导入 / 删除与 MCP 配置变更 即使配置了 {@code
   * unauthenticated-local} 也必须经过已验证管理员身份。
   */
  default Principal requireAdmin(Principal principal) {
    Principal current = requireAuthenticated(principal);
    if (!current.isAdmin()) {
      throw new ForbiddenException("Access denied");
    }
    return current;
  }

  /** 校验主体能否对会话执行该动作。受保护会话未认证抛 401，已认证但非属主且无显式授权抛 403。 */
  void requireSessionAccess(Principal principal, Session session, SessionAction action);

  /** 列表过滤。未认证或非属主看不到别人的受保护会话。 */
  boolean canViewSession(Principal principal, Session session);

  /** 校验主体能否订阅、查询或取消运行。 */
  void requireRunAccess(Principal principal, RunRecord run, RunAction action);

  /**
   * 022：校验主体能否答复/审批该交互请求。
   *
   * <p>未认证抛 401；无对象访问权或不在可答复/审批集合抛 403。
   */
  default void requireInteractionRespondAccess(
      Principal principal, RunRecord run, com.sableos.core.interaction.RunInteraction interaction) {
    requireRunAccess(principal, run, RunAction.READ);
  }

  /**
   * 031：诊断入口的对象级管理权。
   *
   * <p>全局管理员（无 {@code allowedAgents} 限制）可诊断任意 Agent；带非空 {@code allowedAgents} 的管理员与 {@code
   * AGENT_ADMIN} 只能诊断显式列出的 Agent，{@code AGENT_ADMIN} 的空集合不授予权限。判定先于目标查找， 因此 403 与目标是否存在无关。
   *
   * <p>Agent 名按既有授权实现精确比较（大小写敏感），不做归一。
   */
  default Principal requireAgentAdmin(Principal principal, String agentName) {
    Principal current = requireAuthenticated(principal);
    boolean admin = current.isAdmin();
    if (admin && current.allowedAgents().isEmpty()) {
      return current;
    }
    boolean listed = agentName != null && current.allowedAgents().contains(agentName);
    boolean scopedAdmin = admin && listed;
    boolean scopedAgentAdmin = current.roles().contains("AGENT_ADMIN") && listed;
    if (scopedAdmin || scopedAgentAdmin) {
      return current;
    }
    throw new ForbiddenException("Access denied");
  }
}
