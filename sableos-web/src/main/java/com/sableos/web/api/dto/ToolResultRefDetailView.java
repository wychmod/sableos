package com.sableos.web.api.dto;

/**
 * 工具结果引用受权回查正文 + 状态（019）。
 *
 * @param refId 引用标识
 * @param sessionId 所属会话
 * @param runId 018 运行 ID（可空）
 * @param toolName 工具名
 * @param messageIndex 历史下标
 * @param status 本次实际解析到的状态
 * @param originalChars 原文总字符数
 * @param contentSha256 原文指纹
 * @param offsetChars 本次起始偏移
 * @param returnedChars 本次返回字符数
 * @param totalChars 原文总字符数
 * @param hasMore 是否还有后续片段
 * @param content 原文片段；不可用时为 null
 * @param unavailableReason 不可用时原因
 * @param createdAt 创建时间
 * @param expiresAt 派生缓存到期时间
 */
public record ToolResultRefDetailView(
    String refId,
    String sessionId,
    String runId,
    String toolName,
    int messageIndex,
    String status,
    int originalChars,
    String contentSha256,
    int offsetChars,
    int returnedChars,
    int totalChars,
    boolean hasMore,
    String content,
    String unavailableReason,
    String createdAt,
    String expiresAt) {}
