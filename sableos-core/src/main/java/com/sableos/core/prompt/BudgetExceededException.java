package com.sableos.core.prompt;

import java.util.List;

/**
 * 必需输入加预留输出超过模型窗口上限时抛出（FR-004，契约 §2.2）。
 *
 * <p>抛出本异常时，本轮<b>严禁</b>发起 {@code ProviderService.chat(...)} 调用（TC-019-02 断言调用数为 0）。在 018 {@code
 * RunCoordinator} 内映射为 {@code RunStatus.FAILED}（{@code errorCode = CONTEXT_BUDGET_EXCEEDED}）；在同步
 * Web 入口经 {@code GlobalExceptionHandler} 映射为 HTTP 400（5 字段 {@code ApiResponse}）。
 */
public final class BudgetExceededException extends RuntimeException {

  /** 018 运行终态的 {@code terminalReason}。 */
  public static final String ERROR_CODE = "CONTEXT_BUDGET_EXCEEDED";

  private static final long serialVersionUID = 1L;

  private final BudgetBreakdown breakdown;
  private final List<String> adjustableSources;

  /**
   * @param breakdown 本次组装的预算快照
   * @param adjustableSources 可调整来源标识，按 token 占比降序
   * @param message 人类可读说明（系统自算，不含用户可控文本）
   */
  public BudgetExceededException(
      BudgetBreakdown breakdown, List<String> adjustableSources, String message) {
    super(message);
    this.breakdown = breakdown;
    this.adjustableSources = adjustableSources == null ? List.of() : List.copyOf(adjustableSources);
  }

  public BudgetBreakdown breakdown() {
    return breakdown;
  }

  /**
   * 按 token 占比降序排列的可调整来源标识，如 {@code ["currentTask", "systemPrompt", "coreMemory", "toolSchemas",
   * "reservedOutput"]}。
   */
  public List<String> adjustableSources() {
    return adjustableSources;
  }
}
