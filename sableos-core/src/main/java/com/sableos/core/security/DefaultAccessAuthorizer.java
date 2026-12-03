package com.sableos.core.security;

import com.sableos.core.run.RunRecord;
import com.sableos.core.session.Session;

/**
 * 单实例对象授权。
 *
 * <p>{@code unauthenticatedLocal=true} 时，未受保护会话沿用无认证本地工作区。受保护会话在任何模式下都要核验。新运行入口仍应先调用 {@link
 * #requireAuthenticated}，本地模式也不放行匿名调用新端点。
 */
public final class DefaultAccessAuthorizer implements AccessAuthorizer {

  private final boolean unauthenticatedLocal;

  public DefaultAccessAuthorizer(boolean unauthenticatedLocal) {
    this.unauthenticatedLocal = unauthenticatedLocal;
  }

  /** 未受保护会话对所有人可见；受保护会话只给属主、管理员或被点名授权的 Agent。 */
  public static boolean visible(Principal principal, Session session) {
    if (session == null) {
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

  private static boolean allowed(Principal principal, String ownerId, String profileName) {
    if (principal == null || !principal.isAuthenticated()) {
      return false;
    }
    if (principal.isAdmin()) {
      return true;
    }
    if (ownerId != null && ownerId.equals(principal.id())) {
      return true;
    }
    return profileName != null && principal.allowedAgents().contains(profileName);
  }
}
