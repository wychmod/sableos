package com.sableos.core.filechange;

/**
 * 409 — 022 批准后的实际目标、基准版本或 diff 已发生变化，原批准失效（025 / FR-004）。
 *
 * <p>message 固定话术，不回显批准内容；须重新发起针对新实际目标版本的审批。
 */
public class ApprovalTargetMismatchException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  private final String interactionId;
  private final String reasonCode;

  public ApprovalTargetMismatchException(String interactionId, String reasonCode) {
    super("已批准的目标路径、基准版本或变更摘要已变化，原批准失效，请重新审批");
    this.interactionId = interactionId;
    this.reasonCode = reasonCode;
  }

  public String interactionId() {
    return interactionId;
  }

  /** 原因码：{@code REAL_PATH_CHANGED} / {@code PRE_VERSION_CHANGED} / {@code DIFF_CHANGED}。 */
  public String reasonCode() {
    return reasonCode;
  }
}
