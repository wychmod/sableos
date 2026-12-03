package com.sableos.core.security;

/**
 * 会话归属的哨兵常量与判定。
 *
 * <p>固定控制台会话（{@code admin:console:<agent>}）写这个哨兵属主，授权侧据此识别「共享控制台」而不是某个真实操作员的个人会话。 只放常量、不依赖 {@code
 * core.session}，避免授权底座反向依赖会话聚合。
 */
public final class SessionOwners {

  /** 固定控制台会话的哨兵属主。 */
  public static final String CONSOLE = "console";

  private SessionOwners() {}

  /** 是否固定控制台共享会话的属主。 */
  public static boolean isConsole(String ownerPrincipalId) {
    return CONSOLE.equals(ownerPrincipalId);
  }
}
