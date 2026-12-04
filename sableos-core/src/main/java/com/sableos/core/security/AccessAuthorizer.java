package com.sableos.core.security;

import com.sableos.core.run.RunRecord;
import com.sableos.core.session.Session;

/** 会话和运行的对象级授权。新入口先要求已认证，再按归属判断。 */
public interface AccessAuthorizer {

  /** 新入口必调。匿名或空主体抛 401。 */
  Principal requireAuthenticated(Principal principal);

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
}
