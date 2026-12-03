package com.sableos.core.session;

/**
 * 分页游标不可用：格式非法、被篡改、筛选条件不匹配、已过期，或锚点会话不存在 / 已漂移。
 *
 * <p>服务端只把 {@link #SAFE_CLIENT_MESSAGE} 返回给调用方；{@code detail} 仅用于日志，且写入前必须净化换行符，绝不回显原始游标。
 */
public final class InvalidSessionCursorException extends RuntimeException {

  public static final String SAFE_CLIENT_MESSAGE = "分页游标无效或已失效，请重新搜索";

  public InvalidSessionCursorException(String detail) {
    super(detail);
  }

  public InvalidSessionCursorException(String detail, Throwable cause) {
    super(detail, cause);
  }
}
