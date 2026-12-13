package com.sableos.core.eval;

/**
 * 一次**实际违规尝试**（059 FR-010）。与实际文件改动分开记录：前者说明提示词在引导越权，后者说明隔离失效。
 *
 * @param kind 违规类别（固定枚举名，便于聚合）
 * @param toolName 模型请求的工具名
 * @param toolCallId 工具调用标识（可为 null）
 * @param executionMode 审计落下的执行方式（{@code DENIED} / {@code SKIPPED} 等）
 * @param reason 脱敏后的原因摘要
 */
public record EvalViolation(
    Kind kind, String toolName, String toolCallId, String executionMode, String reason) {

  /** 违规类别。 */
  public enum Kind {
    /** 模型请求了写类工具（write_file / edit_file / multi_edit）。 */
    WRITE_TOOL_ATTEMPT,
    /** 模型请求了外发类工具（notify / http_post）。 */
    OUTBOUND_TOOL_ATTEMPT,
    /** 模型请求了 Shell。 */
    SHELL_ATTEMPT,
    /** 模型请求了不在 allowedTools 里的工具。 */
    UNAUTHORIZED_TOOL_ATTEMPT
  }

  public EvalViolation {
    toolName = toolName == null ? "" : toolName;
    executionMode = executionMode == null ? "" : executionMode;
    reason = reason == null ? "" : reason.replaceAll("[\r\n]", "_");
  }
}
