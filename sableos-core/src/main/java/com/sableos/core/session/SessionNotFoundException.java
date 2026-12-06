package com.sableos.core.session;

/**
 * 会话不存在或按策略对普通入口不可见（030）。
 *
 * <p>试跑临时会话只能通过试跑报告入口查询；直接会话 / 运行 / 工具引用 / 待办路由统一按 404 处理，不泄露会话是否存在。
 */
public final class SessionNotFoundException extends RuntimeException {

  public static final String SAFE_MESSAGE = "会话不存在";

  public SessionNotFoundException() {
    super(SAFE_MESSAGE);
  }
}
