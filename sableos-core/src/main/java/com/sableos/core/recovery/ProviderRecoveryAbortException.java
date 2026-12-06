package com.sableos.core.recovery;

import java.io.Serial;

/** 恢复明确中止时抛出的类型化异常（由 018 RunCoordinator 映射至唯一终态与可读 terminalReason）。 */
public final class ProviderRecoveryAbortException extends RuntimeException {

  @Serial private static final long serialVersionUID = 1L;

  private final FailureCategory failureCategory;
  private final RecoveryReasonCode reasonCode;
  private final ClassifiedProviderFailure classifiedFailure;

  public ProviderRecoveryAbortException(
      String message,
      FailureCategory failureCategory,
      RecoveryReasonCode reasonCode,
      ClassifiedProviderFailure classifiedFailure) {
    super(message);
    this.failureCategory = failureCategory;
    this.reasonCode = reasonCode;
    this.classifiedFailure = classifiedFailure;
  }

  public FailureCategory failureCategory() {
    return failureCategory;
  }

  public RecoveryReasonCode reasonCode() {
    return reasonCode;
  }

  public ClassifiedProviderFailure classifiedFailure() {
    return classifiedFailure;
  }
}
