package com.sableos.core.security;

import com.sableos.core.preflight.PreflightSessions;
import com.sableos.core.run.RunMode;
import com.sableos.core.run.RunRecord;
import com.sableos.core.session.Session;
import com.sableos.core.session.SessionNotFoundException;

/**
 * 单实例对象授权。
 *
 * <p>{@code unauthenticatedLocal=true} 时，未受保护会话沿用无认证本地工作区。受保护会话在任何模式下都要核验。新运行入口仍应先调用 {@link
 * #requireAuthenticated}，本地模式也不放行匿名调用新端点。
 *
 * <p><b>固定控制台会话是共享资源</b>：{@code admin:console:<agent>}（第 30 节「同三元组恒为同一条」）由 {@link
 * SessionOwners#CONSOLE} 作为哨兵属主，任一已认证主体都可读、可发起运行；它不归属某个真实操作员，否则第二个登录用户就会被 403 挡在 Agent
 * 详情页之外。运行级隔离不因此放宽：{@code runs.owner_principal_id} 仍是真实发起人，B 不能查询或取消 A 发起的运行。
 */
public final class DefaultAccessAuthorizer implements AccessAuthorizer {

  private final boolean unauthenticatedLocal;

  public DefaultAccessAuthorizer(boolean unauthenticatedLocal) {
    this.unauthenticatedLocal = unauthenticatedLocal;
  }

  /** 未受保护会话对所有人可见；受保护会话只给属主、管理员或被点名授权的 Agent。 */
  public static boolean visible(Principal principal, Session session) {
    if (session == null || isPreflight(session)) {
      return false;
    }
    if (session.visibility() != SessionVisibility.PROTECTED) {
      return true;
    }
    return allowed(principal, session.ownerPrincipalId(), session.profileName());
  }

  @Override
  public Principal requireAuthenticated(Principal principal) {
    Principal current = principal == null ? Principal.ANONYMOUS : principal;
    if (!current.isAuthenticated()) {
      throw new UnauthenticatedException("Authentication required");
    }
    return current;
  }

  @Override
  public void requireSessionAccess(Principal principal, Session session, SessionAction action) {
    if (session == null) {
      throw new IllegalArgumentException("session 不能为空");
    }
    // 030：试跑会话是报告入口的内部载体，不暴露给普通会话路由；统一按不存在处理。
    if (isPreflight(session)) {
      throw new SessionNotFoundException();
    }
    if (session.visibility() != SessionVisibility.PROTECTED) {
      return;
    }
    Principal current = principal == null ? Principal.ANONYMOUS : principal;
    if (!current.isAuthenticated()) {
      throw new UnauthenticatedException("Authentication required");
    }
    if (!allowed(current, session.ownerPrincipalId(), session.profileName())) {
      throw new ForbiddenException("Access denied");
    }
  }

  @Override
  public boolean canViewSession(Principal principal, Session session) {
    return visible(principal, session);
  }

  @Override
  public void requireRunAccess(Principal principal, RunRecord run, RunAction action) {
    if (run == null) {
      throw new IllegalArgumentException("run 不能为空");
    }
    Principal current = requireAuthenticated(principal);
    if (run.mode() == RunMode.PREFLIGHT) {
      // 030：试跑运行只对全局管理员和发起人本人开放；范围管理员（allowedAgents）不是属主时同样拒绝。
      boolean globalAdmin = current.isAdmin() && current.allowedAgents().isEmpty();
      boolean owner = run.ownerPrincipalId() != null && run.ownerPrincipalId().equals(current.id());
      boolean localOwnerless = run.ownerPrincipalId() == null && unauthenticatedLocal;
      if (!globalAdmin && !owner && !localOwnerless) {
        throw new ForbiddenException("Access denied");
      }
      return;
    }
    if (current.isAdmin()) {
      return;
    }
    if (run.ownerPrincipalId() != null && run.ownerPrincipalId().equals(current.id())) {
      return;
    }
    if (run.ownerPrincipalId() == null && unauthenticatedLocal) {
      return;
    }
    if (current.allowedAgents().contains(run.profileName())) {
      return;
    }
    throw new ForbiddenException("Access denied");
  }

  @Override
  public void requireInteractionRespondAccess(
      Principal principal, RunRecord run, com.sableos.core.interaction.RunInteraction interaction) {
    Principal current = requireAuthenticated(principal);
    requireRunAccess(current, run, RunAction.READ);
    if (current.isAdmin()) {
      return;
    }
    if (interaction == null) {
      throw new ForbiddenException("Access denied");
    }
    if (interaction.eligiblePrincipals().contains(current.id())) {
      return;
    }
    for (String role : interaction.eligibleRoles()) {
      if (current.roles().contains(role)) {
        return;
      }
    }
    if (interaction.type() == com.sableos.core.interaction.InteractionType.QUESTION
        && interaction.initiatorPrincipalId() != null
        && interaction.initiatorPrincipalId().equals(current.id())) {
      return;
    }
    throw new ForbiddenException("Access denied");
  }

  private static boolean isPreflight(Session session) {
    return PreflightSessions.isPreflight(session.id())
        || PreflightSessions.CHANNEL.equals(session.channel());
  }

  private static boolean allowed(Principal principal, String ownerId, String profileName) {
    if (principal == null || !principal.isAuthenticated()) {
      return false;
    }
    if (principal.isAdmin()) {
      return true;
    }
    // 固定控制台会话是认证共享资源：所有已认证主体都可访问，不按发起人私有化。
    if (SessionOwners.isConsole(ownerId)) {
      return true;
    }
    if (ownerId != null && ownerId.equals(principal.id())) {
      return true;
    }
    return profileName != null && principal.allowedAgents().contains(profileName);
  }
}
