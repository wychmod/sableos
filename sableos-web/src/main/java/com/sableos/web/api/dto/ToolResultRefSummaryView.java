package com.sableos.web.api.dto;

/**
 * 工具结果引用列表项（019）。
 *
 * @param refId 引用标识
 * @param toolName 工具名
 * @param messageIndex 历史下标
 * @param originalChars 原文总字符数
 * @param status 当前状态
 * @param snippetText 注入模型的受控片段
 * @param createdAt 创建时间
 * @param expiresAt 派生缓存到期时间
 */
public record ToolResultRefSummaryView(
    String refId,
    String toolName,
    int messageIndex,
    int originalChars,
    String status,
    String snippetText,
    String createdAt,
    String expiresAt) {}
