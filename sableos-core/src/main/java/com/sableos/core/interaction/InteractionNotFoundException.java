package com.sableos.core.interaction;

/** 交互请求不存在。 */
public final class InteractionNotFoundException extends RuntimeException {

  private final String requestId;

  public InteractionNotFoundException(String requestId) {
    super("交互请求不存在");
    this.requestId = requestId;
  }

  public String requestId() {
    return requestId;
  }
}
