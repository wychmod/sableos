package com.sableos.core.checkpoint;

import java.time.Instant;

/**
 * 「可恢复运行」的只读视图（057 FR-016、FR-017）。
 *
 * <p>{@code resumable} 是本 feature 的判定：只有「最新快照仍是 {@link CheckpointStatus#RUNNING}」的运行才是 {@link
 * ResumeState#UNKNOWN}（可尝试恢复，但恢复前必须走现场核对）；已经有 {@code COMPLETE} 终态快照的运行一律 {@link
 * ResumeState#NOT_RESUMABLE}——它已经有确定结论，重跑就是重复副作用。
 *
 * @param runId 运行标识
 * @param sessionId 所属会话
 * @param profileName Agent 名
 * @param latestVersion 最新快照版本
 * @param latestKind 最新快照的写入时机
 * @param state 可恢复状态
 * @param lastTaskSummary 原任务摘要（长度 + SHA-256 + 预览），供列表展示「这是哪一次任务」
 * @param pendingVerificationCount 需要现场核对的调用数
 * @param createdAt 最新快照的创建时刻（列表按它倒序）
 * @param runStatus 运行表当前状态（对账后通常是 {@code FAILED}）
 */
public record ResumableRun(
    String runId,
    String sessionId,
    String profileName,
    long latestVersion,
    CheckpointKind latestKind,
    ResumeState state,
    String lastTaskSummary,
    int pendingVerificationCount,
    Instant createdAt,
    String runStatus) {

  /** 是否允许尝试恢复：{@link ResumeState#UNKNOWN} 才需要走核对。 */
  public boolean resumable() {
    return state == ResumeState.UNKNOWN;
  }
}
