package com.sableos.web.api;

import com.sableos.core.security.SessionOwners;
import com.sableos.core.session.Session;
import com.sableos.core.session.SessionManager;

/**
 * 固定控制台会话 {@code admin:console:<agent>} 的唯一打开入口。
 *
 * <p>第 30 节约定同三元组恒为同一条；018 起它要带认证，但<strong>不能</strong>归属某个真实操作员——否则第二个登录用户就会被 403 挡在 Agent
 * 详情页之外。enforced 模式下属主统一写成 {@link SessionOwners#CONSOLE} 哨兵（受保护，任一已认证主体可访问）； local
 * 模式保持原状（未保护，匿名可用），避免 017/30 的本地行为漂移。
 *
 * <p>单独收口是为了让 {@code AgentApiController} 与 {@code RunApiController} 不再各写一份绑定逻辑——两份必然漂移一次。
 */
final class AdminConsoleSession {

  private AdminConsoleSession() {}

  /**
   * 打开固定控制台会话，必要时把属主归一为共享哨兵。
   *
   * @param sessions 会话管理器
   * @param profileName Agent 名
   * @param sharedOwner 是否以哨兵属主保护该会话（enforced 模式为 {@code true}）
   * @return 打开后的会话
   */
  static Session open(SessionManager sessions, String profileName, boolean sharedOwner) {
    Session session =
        sessions.getOrCreate(ApiConstraints.ADMIN_CHANNEL, ApiConstraints.ADMIN_USER, profileName);
    if (!sharedOwner) {
      return session;
    }
    return sessions.ensureSharedOwner(session.id(), SessionOwners.CONSOLE).orElse(session);
  }
}
