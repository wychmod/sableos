package com.sableos.web.api.dto;

/**
 * 可恢复运行列表项（057 FR-016）。
 *
 * @param runId 运行标识
 * @param sessionId 所属会话
 * @param profileName Agent 名
 * @param latestVersion 最新快照版本
 * @param latestKind 最新快照的写入时机
 * @param resumable 可恢复状态（{@code UNKNOWN} 表示需核对后恢复）
 * @param lastTaskSummary 原任务前缀预览（已脱敏）
 * @param pendingVerificationCount 待核对项数
 * @param createdAt 最新快照创建时刻
 * @param runStatus 运行表当前状态
 */
public record ResumableRunView(
    String runId,
    String sessionId,
    String profileName,
    long latestVersion,
    String latestKind,
    String resumable,
    String lastTaskSummary,
    int pendingVerificationCount,
    String createdAt,
    String runStatus) {}
