package com.sableos.core.prompt;

import java.time.Instant;

/**
 * 版本化会话摘要（契约 §4.1、data-model §3.2）。
 *
 * <p>摘要只服务于单会话上下文编排：绝不写入 {@code MEMORY.md}、{@code memory_entries} 或 027 的记忆候选（FR-006）。
 *
 * @param id 自增代理主键（未持久化时为 null）
 * @param sessionId 所属会话
 * @param summaryVersion 会话内单调递增版本号（从 1 开始）
 * @param historyVersion 生成时观测到的 {@code sessions.history_version}
 * @param coveredUntilIndex 覆盖半开区间 {@code [0, coveredUntilIndex)}；必须对齐完整历史单元边界
 * @param coveredDigest 对 {@code [0, coveredUntilIndex)} 原始消息序列计算的 SHA-256 指纹
 * @param summaryText 摘要正文；{@code FAILED} 时为 null
 * @param summaryTokens 摘要正文估算 token 数（{@code FAILED} 时为 0）
 * @param status 状态
 * @param runId 018 运行 ID，把摘要调用与触发它的运行绑定
 * @param llmCallId 对应 {@code llm_calls.id}（可得时填入）
 * @param errorMessage {@code FAILED} 时的可读原因（已脱敏与 CRLF 净化）
 * @param createdAt 创建时间
 * @param updatedAt 最近状态更新时间
 */
public record SessionSummary(
    Long id,
    String sessionId,
    int summaryVersion,
    long historyVersion,
    int coveredUntilIndex,
    String coveredDigest,
    String summaryText,
    int summaryTokens,
    SessionSummaryStatus status,
    String runId,
    Long llmCallId,
    String errorMessage,
    Instant createdAt,
    Instant updatedAt) {}
