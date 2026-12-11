package com.sableos.web.api.dto;

/**
 * 一条工具审计。不含入参原文。
 *
 * <p>048：{@code inputSummary} 只承载**已最小化**的入参摘要（目标路径 / 参数指纹 / 操作摘要）， {@code inputMinimized} 标明该行是否已按
 * 048 的口径收紧过。历史原始行的两个字段是 {@code false} / {@code null} ——本视图从不回显入参原文。
 */
public record ToolInvocationAuditView(
    long id,
    String runId,
    boolean runAssociationAvailable,
    String toolCallId,
    String executionMode,
    String toolName,
    boolean success,
    String errorMessage,
    long durationMs,
    String createdAt,
    boolean inputMinimized,
    String inputSummary) {

  /** 048 前的 10 参构造：视作「未最小化的历史行」，摘要恒为 null。 */
  public ToolInvocationAuditView(
      long id,
      String runId,
      boolean runAssociationAvailable,
      String toolCallId,
      String executionMode,
      String toolName,
      boolean success,
      String errorMessage,
      long durationMs,
      String createdAt) {
    this(
        id,
        runId,
        runAssociationAvailable,
        toolCallId,
        executionMode,
        toolName,
        success,
        errorMessage,
        durationMs,
        createdAt,
        false,
        null);
  }
}
