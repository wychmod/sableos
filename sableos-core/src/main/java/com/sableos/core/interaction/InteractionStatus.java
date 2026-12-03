package com.sableos.core.interaction;

/** 等待请求状态。只有 {@link #PENDING} 可以离开。 */
public enum InteractionStatus {
  PENDING,
  ANSWERED,
  APPROVED,
  DENIED,
  EXPIRED,
  CANCELLED;

  public boolean isTerminal() {
    return this != PENDING;
  }
}
