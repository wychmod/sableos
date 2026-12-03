package com.sableos.core.security;

/** 已认证但无权访问目标会话或运行。Web 层映射为 403。 */
public final class ForbiddenException extends RuntimeException {

  public ForbiddenException(String message) {
    super(message);
  }
}
