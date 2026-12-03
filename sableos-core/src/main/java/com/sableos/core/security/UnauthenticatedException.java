package com.sableos.core.security;

/** 未认证或凭证无效。Web 层映射为 401。 */
public final class UnauthenticatedException extends RuntimeException {

  public UnauthenticatedException(String message) {
    super(message);
  }
}
