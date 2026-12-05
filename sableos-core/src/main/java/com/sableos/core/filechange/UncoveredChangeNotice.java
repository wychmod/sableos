package com.sableos.core.filechange;

/**
 * 预览与回退报告中关于非文件工具（如 Shell）或外部进程的覆盖范围提示（025）。
 *
 * @param source 例如 {@code SHELL_TOOL} / {@code EXTERNAL_PROCESS}
 * @param toolCallId 若来自 Shell 工具调用则关联 {@code tool_invocations.tool_call_id}
 * @param summary 脱敏摘要
 * @param attribution 固定为 {@link FileChangeAttribution#UNCONFIRMED}
 */
public record UncoveredChangeNotice(
    String source, String toolCallId, String summary, FileChangeAttribution attribution) {}
