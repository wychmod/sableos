package com.sableos.core.artifact;

import java.time.Instant;

/**
 * 清理批次中的一项（契约 §3）。
 *
 * @param artifactId 产物 ID
 * @param category 类别
 * @param state 逐项状态
 * @param reasonCode 决策 / 失败原因码（可为 null）
 * @param releasedBytes 经确认的逻辑释放字节
 * @param finalizedAt 结算时刻（未完成为 null）
 */
public record CleanupItem(
    String artifactId,
    ArtifactCategory category,
    CleanupItemState state,
    String reasonCode,
    long releasedBytes,
    Instant finalizedAt) {}
