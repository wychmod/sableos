package com.sableos.core.run;

/**
 * 无人值守运行命中 ask_user 或人工审批门禁时的快速失败异常。
 *
 * <p>它是终态信号而非普通工具失败：{@code RunCoordinator} 将其映射为 {@code FAILED} / {@value #REASON_CODE}，绝不进入 {@code
 * WAITING_INPUT}。
 */
public final class UnattendedInteractionException extends RuntimeException {

  /** 稳定终态原因码。 */
  public static final String REASON_CODE = SingleRunError.UNATTENDED_INTERACTION_UNSUPPORTED;

  private static final long serialVersionUID = 1L;

  private final String interactionKind;
  private final String toolName;

  /**
   * @param interactionKind QUESTION 或 APPROVAL
   * @param toolName 触发拦截的工具名
   * @param message 可读、脱敏后的公开摘要
   */
  public UnattendedInteractionException(String interactionKind, String toolName, String message) {
    super(message);
    this.interactionKind = interactionKind;
    this.toolName = toolName;
  }

  public String interactionKind() {
    return interactionKind;
  }

  public String toolName() {
    return toolName;
  }
}
