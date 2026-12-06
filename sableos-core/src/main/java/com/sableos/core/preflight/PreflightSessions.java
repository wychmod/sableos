package com.sableos.core.preflight;

import com.sableos.core.session.SessionManager;

/**
 * 试跑临时会话的标识口径（030）。
 *
 * <p>会话由 {@link SessionManager#openOwned} 以 {@value #CHANNEL} 渠道新建，标识形如 {@code
 * preflight:<operator>:<agent>:<instance>}。普通会话列表、普通消息入口与固定会话路由应据此排除试跑会话； 授权后的试跑报告入口仍可按归属查询。
 */
public final class PreflightSessions {

  /** 试跑会话渠道名（{@code session_id} 的第一段）。 */
  public static final String CHANNEL = "preflight";

  private PreflightSessions() {}

  /** 是否试跑临时会话。 */
  public static boolean isPreflight(String sessionId) {
    return sessionId != null && sessionId.startsWith(CHANNEL + ":");
  }
}
