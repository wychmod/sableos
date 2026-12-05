package com.sableos.core.delegation;

/** 委派被拒：幂等键参数冲突、配额 / 并发超限、深度超限、越权目标等。 */
public final class DelegationConflictException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  private final DelegationRejectionReason reason;

  public DelegationConflictException(DelegationRejectionReason reason, String message) {
    super(message);
    this.reason = reason;
  }

  public DelegationRejectionReason reason() {
    return reason;
  }
}
