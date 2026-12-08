package com.sableos.web.api.dto;

/**
 * 运行摘要（035 FR-005）的对外视图。口径见 {@code com.sableos.core.run.RunSummary} 的 Javadoc。
 *
 * @param llmCallCount 本运行的模型请求审计行数（含失败尝试）
 * @param attemptCount 实际模型尝试次数
 * @param retryCount 模型步骤内的重试次数合计
 * @param toolExecutedCount 真正进入工具 {@code execute()} 的次数
 * @param toolDeniedCount 执行前被拒绝的次数
 */
public record RunSummaryView(
    int llmCallCount,
    int attemptCount,
    int retryCount,
    int toolExecutedCount,
    int toolDeniedCount) {

  /** 从核心值对象投影（core 不依赖 web，故转换留在 web 侧）。 */
  public static RunSummaryView from(com.sableos.core.run.RunSummary summary) {
    if (summary == null) {
      return null;
    }
    return new RunSummaryView(
        summary.llmCallCount(),
        summary.attemptCount(),
        summary.retryCount(),
        summary.toolExecutedCount(),
        summary.toolDeniedCount());
  }
}
