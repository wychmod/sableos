package com.sableos.core.preflight;

import com.sableos.core.tool.ToolExecutionMode;

/**
 * 报告中的工具步骤（按审计事实渲染）。
 *
 * @param toolCallId 工具调用标识
 * @param toolName 工具名
 * @param executionMode 实际执行方式
 * @param success 成败
 * @param summary 安全摘要
 */
public record ToolStepView(
    String toolCallId,
    String toolName,
    ToolExecutionMode executionMode,
    boolean success,
    String summary) {

  public ToolStepView {
    executionMode = executionMode == null ? ToolExecutionMode.REAL : executionMode;
  }
}
