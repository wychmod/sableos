package com.sableos.core.filechange;

import java.time.Instant;

/**
 * 一次受保护文件变更的审计记录（025）。
 *
 * <p>行<b>永不物理删除</b>：即使 034 清理了 {@code TASK_SNAPSHOT} 快照文件，历史变更与回退记录仍可追溯。
 */
public record FileChangeRecord(
    String changeId,
    String runId,
    String sessionId,
    String workspaceId,
    String toolCallId,
    String toolName,
    FileOperationType operationType,
    FileChangeAttribution attribution,
    int changeSeq,
    String requestedPath,
    String resolvedRealPath,
    FileVersion preVersion,
    FileVersion postVersion,
    String diffSha256,
    String diffPreview,
    String approvalInteractionId,
    String snapshotArtifactId,
    String snapshotPath,
    CommitProtectionLevel protectionLevel,
    RollbackStatus rollbackStatus,
    String rollbackConflictReason,
    String rollbackActualHash,
    String rolledBackBy,
    Instant rolledBackAt,
    String rollbackTraceId,
    String traceId,
    Instant createdAt,
    Instant updatedAt) {

  /** 是否可作为自动回退候选（归属已确认且仍有快照可用）。 */
  public boolean isRollbackCandidate() {
    return attribution == FileChangeAttribution.CONFIRMED && rollbackStatus.isRetryable();
  }
}
