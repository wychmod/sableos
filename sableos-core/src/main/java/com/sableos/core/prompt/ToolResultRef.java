package com.sableos.core.prompt;

import java.time.Instant;

/**
 * 超预算工具结果的受控引用与片段元数据（契约 §3.1）。
 *
 * <p>只在模型可见的上下文中替换原始工具结果；{@code sessions.messages_json} 与 {@code tool_invocations.result_json}
 * 永远保存原文（FR-003 不变量）。
 *
 * @param refId 引用标识（{@code tref_} + 16 位 hex）
 * @param sessionId 所属会话（权限隔离硬边界）
 * @param runId 018 运行 ID；同步无运行路径为 null
 * @param toolInvocationId 关联 {@code tool_invocations.id}（可得时填入）
 * @param toolCallId 关联模型给出的工具调用 ID（可得时填入）
 * @param messageIndex 该条工具结果在会话历史中的 0-based 下标
 * @param toolName 工具名
 * @param originalChars 裁剪前工具实际返回字符串的字符数
 * @param originalTokensEst 裁剪前的估算 token 数
 * @param snippetText 注入模型上下文的受控摘要片段
 * @param contentSha256 裁剪前原文的 SHA-256 十六进制指纹
 * @param storageKind {@code INLINE_CACHE} / {@code ARTIFACT_CACHE} / {@code RAW_RECORD_ONLY}
 * @param artifactId 034 临时产物标识（外置派生缓存时非空）
 * @param status 持久化状态
 * @param createdAt 引用创建时间
 * @param expiresAt 派生缓存到期时间（null 表示未设缓存过期）
 */
public record ToolResultRef(
    String refId,
    String sessionId,
    String runId,
    Long toolInvocationId,
    String toolCallId,
    int messageIndex,
    String toolName,
    int originalChars,
    int originalTokensEst,
    String snippetText,
    String contentSha256,
    String storageKind,
    String artifactId,
    ToolResultRefStatus status,
    Instant createdAt,
    Instant expiresAt) {}
