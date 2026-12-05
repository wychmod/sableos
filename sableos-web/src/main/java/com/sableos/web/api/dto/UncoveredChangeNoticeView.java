package com.sableos.web.api.dto;

/**
 * 预览与回退报告中的覆盖范围提示（025）。
 *
 * @param source {@code SHELL_TOOL} / {@code EXTERNAL_PROCESS}
 * @param toolCallId 关联工具调用
 * @param summary 脱敏摘要（不含调用入参与文件内容）
 * @param attribution 固定 {@code UNCONFIRMED}
 */
public record UncoveredChangeNoticeView(
    String source, String toolCallId, String summary, String attribution) {}
