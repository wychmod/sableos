package com.sableos.core.delegation;

/** 委派被拒：幂等键参数冲突、配额 / 并发超限、深度超限、越权目标等。 */
public final class DelegationConflictException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  private final DelegationRejectionReason reason;

  /** 054：续派专用原因（仅续派拒绝时非空，便于审计按码检索）。 */
  private final ContinuationRejectionReason detail;

  public DelegationConflictException(DelegationRejectionReason reason, String message) {
    this(reason, null, message);
  }

  /**
   * 054：带续派原因的拒绝。
   *
   * @param reason 023 的粗粒度原因码（保持既有 409 / 429 映射与检索口径不变）
   * @param detail 续派专用原因；为空表示这不是续派拒绝
   * @param message 可读原因
   */
  public DelegationConflictException(
      DelegationRejectionReason reason, ContinuationRejectionReason detail, String message) {
    super(message);
    this.reason = reason;
    this.detail = detail;
  }

  public DelegationRejectionReason reason() {
    return reason;
  }

  /** 054：续派专用原因；非续派拒绝时为 {@code null}。 */
  public ContinuationRejectionReason detail() {
    return detail;
  }
}
