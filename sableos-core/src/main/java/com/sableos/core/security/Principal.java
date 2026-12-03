package com.sableos.core.security;

import java.util.Set;

/**
 * 服务端确认过的调用者。请求体里的 {@code userId} 和未签名请求头不能构造出已认证主体。
 *
 * @param id 主体标识
 * @param type 主体种类
 * @param roles 角色集合
 * @param allowedAgents 被显式授权的 Agent 名
 */
public record Principal(
    String id, PrincipalType type, Set<String> roles, Set<String> allowedAgents) {

  public static final Principal ANONYMOUS =
      new Principal("anonymous", PrincipalType.ANONYMOUS, Set.of(), Set.of());

  public Principal {
    roles = (roles == null) ? Set.of() : Set.copyOf(roles);
    allowedAgents = (allowedAgents == null) ? Set.of() : Set.copyOf(allowedAgents);
  }

  /** 已验证且不是匿名。 */
  public boolean isAuthenticated() {
    return type != null && type != PrincipalType.ANONYMOUS && id != null && !id.isBlank();
  }

  /** 管理员，或带 ADMIN 角色。 */
  public boolean isAdmin() {
    return type == PrincipalType.ADMIN || roles.contains("ADMIN");
  }
}
