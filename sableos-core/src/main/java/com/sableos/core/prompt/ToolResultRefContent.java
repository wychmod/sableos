package com.sableos.core.prompt;

/**
 * 分页回查内容与状态视图（契约 §3.1）。
 *
 * @param metadata 引用元数据
 * @param effectiveStatus 本次回查实际解析到的状态
 * @param content 原文片段；{@code EXPIRED} / {@code UNAVAILABLE} 时为 null（绝不返回伪造空串）
 * @param offsetChars 本次起始字符偏移
 * @param returnedChars 本次实际返回字符数
 * @param totalChars 原文总字符数
 * @param hasMore 是否还有后续片段
 * @param unavailableReason 不可用时的可读原因
 */
public record ToolResultRefContent(
    ToolResultRef metadata,
    ToolResultRefStatus effectiveStatus,
    String content,
    int offsetChars,
    int returnedChars,
    int totalChars,
    boolean hasMore,
    String unavailableReason) {}
