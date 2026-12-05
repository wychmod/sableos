package com.sableos.storage.filechange;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import java.time.Instant;
import org.springframework.data.domain.Persistable;

/**
 * file_change_records 表实体（025）。
 *
 * <p>行永不物理删除：即使 034 清理了 {@code TASK_SNAPSHOT} 快照文件，历史变更与回退记录仍可追溯。
 */
@Entity
@Table(name = "file_change_records")
public class FileChangeRecordEntity implements Persistable<String> {

  @Id
  @Column(name = "change_id", length = 64, nullable = false)
  private String changeId;

  @Column(name = "run_id", length = 128, nullable = false)
  private String runId;

  @Column(name = "session_id", length = 255, nullable = false)
  private String sessionId;

  @Column(name = "workspace_id", length = 64)
  private String workspaceId;

  @Column(name = "tool_call_id", length = 128)
  private String toolCallId;

  @Column(name = "tool_name", length = 64, nullable = false)
  private String toolName;

  @Column(name = "operation_type", length = 32, nullable = false)
  private String operationType;

  @Column(name = "attribution", length = 32, nullable = false)
  private String attribution;

  @Column(name = "change_seq", nullable = false)
  private int changeSeq;

  @Column(name = "requested_path", nullable = false)
  private String requestedPath;

  @Column(name = "resolved_real_path", nullable = false)
  private String resolvedRealPath;

  @Column(name = "pre_exists", nullable = false)
  private boolean preExists;

  @Column(name = "pre_version_hash", length = 64)
  private String preVersionHash;

  @Column(name = "pre_size_bytes")
  private Long preSizeBytes;

  @Column(name = "pre_mtime_epoch_ms")
  private Long preMtimeEpochMs;

  @Column(name = "pre_file_key", length = 255)
  private String preFileKey;

  @Column(name = "post_exists", nullable = false)
  private boolean postExists;

  @Column(name = "post_version_hash", length = 64)
  private String postVersionHash;

  @Column(name = "post_size_bytes")
  private Long postSizeBytes;

  @Column(name = "post_mtime_epoch_ms")
  private Long postMtimeEpochMs;

  @Column(name = "post_file_key", length = 255)
  private String postFileKey;

  @Column(name = "diff_sha256", length = 64, nullable = false)
  private String diffSha256;

  @Column(name = "diff_preview")
  private String diffPreview;

  @Column(name = "approval_interaction_id", length = 128)
  private String approvalInteractionId;

  @Column(name = "snapshot_artifact_id", length = 128)
  private String snapshotArtifactId;

  @Column(name = "snapshot_path")
  private String snapshotPath;

  @Column(name = "protection_level", length = 32, nullable = false)
  private String protectionLevel;

  @Column(name = "rollback_status", length = 32, nullable = false)
  private String rollbackStatus;

  @Column(name = "rollback_conflict_reason")
  private String rollbackConflictReason;

  @Column(name = "rollback_actual_hash", length = 64)
  private String rollbackActualHash;

  @Column(name = "rolled_back_by", length = 128)
  private String rolledBackBy;

  @Column(name = "rolled_back_at")
  private Instant rolledBackAt;

  @Column(name = "rollback_trace_id", length = 64)
  private String rollbackTraceId;

  @Column(name = "trace_id", length = 64)
  private String traceId;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  @Column(name = "updated_at", nullable = false)
  private Instant updatedAt;

  private transient boolean insertPending = true;

  @PrePersist
  void markInsertPending() {
    this.insertPending = true;
  }

  @Override
  public String getId() {
    return changeId;
  }

  @Override
  public boolean isNew() {
    return insertPending;
  }

  @PostPersist
  @PostLoad
  void clearInsertPending() {
    this.insertPending = false;
  }

  /** 强制按 INSERT 处理。 */
  public void insertAsNew() {
    this.insertPending = true;
  }

  public String getChangeId() {
    return changeId;
  }

  public void setChangeId(String changeId) {
    this.changeId = changeId;
  }

  public String getRunId() {
    return runId;
  }

  public void setRunId(String runId) {
    this.runId = runId;
  }

  public String getSessionId() {
    return sessionId;
  }

  public void setSessionId(String sessionId) {
    this.sessionId = sessionId;
  }

  public String getWorkspaceId() {
    return workspaceId;
  }

  public void setWorkspaceId(String workspaceId) {
    this.workspaceId = workspaceId;
  }

  public String getToolCallId() {
    return toolCallId;
  }

  public void setToolCallId(String toolCallId) {
    this.toolCallId = toolCallId;
  }

  public String getToolName() {
    return toolName;
  }

  public void setToolName(String toolName) {
    this.toolName = toolName;
  }

  public String getOperationType() {
    return operationType;
  }

  public void setOperationType(String operationType) {
    this.operationType = operationType;
  }

  public String getAttribution() {
    return attribution;
  }

  public void setAttribution(String attribution) {
    this.attribution = attribution;
  }

  public int getChangeSeq() {
    return changeSeq;
  }

  public void setChangeSeq(int changeSeq) {
    this.changeSeq = changeSeq;
  }

  public String getRequestedPath() {
    return requestedPath;
  }

  public void setRequestedPath(String requestedPath) {
    this.requestedPath = requestedPath;
  }

  public String getResolvedRealPath() {
    return resolvedRealPath;
  }

  public void setResolvedRealPath(String resolvedRealPath) {
    this.resolvedRealPath = resolvedRealPath;
  }

  public boolean isPreExists() {
    return preExists;
  }

  public void setPreExists(boolean preExists) {
    this.preExists = preExists;
  }

  public String getPreVersionHash() {
    return preVersionHash;
  }

  public void setPreVersionHash(String preVersionHash) {
    this.preVersionHash = preVersionHash;
  }

  public Long getPreSizeBytes() {
    return preSizeBytes;
  }

  public void setPreSizeBytes(Long preSizeBytes) {
    this.preSizeBytes = preSizeBytes;
  }

  public Long getPreMtimeEpochMs() {
    return preMtimeEpochMs;
  }

  public void setPreMtimeEpochMs(Long preMtimeEpochMs) {
    this.preMtimeEpochMs = preMtimeEpochMs;
  }

  public String getPreFileKey() {
    return preFileKey;
  }

  public void setPreFileKey(String preFileKey) {
    this.preFileKey = preFileKey;
  }

  public boolean isPostExists() {
    return postExists;
  }

  public void setPostExists(boolean postExists) {
    this.postExists = postExists;
  }

  public String getPostVersionHash() {
    return postVersionHash;
  }

  public void setPostVersionHash(String postVersionHash) {
    this.postVersionHash = postVersionHash;
  }

  public Long getPostSizeBytes() {
    return postSizeBytes;
  }

  public void setPostSizeBytes(Long postSizeBytes) {
    this.postSizeBytes = postSizeBytes;
  }

  public Long getPostMtimeEpochMs() {
    return postMtimeEpochMs;
  }

  public void setPostMtimeEpochMs(Long postMtimeEpochMs) {
    this.postMtimeEpochMs = postMtimeEpochMs;
  }

  public String getPostFileKey() {
    return postFileKey;
  }

  public void setPostFileKey(String postFileKey) {
    this.postFileKey = postFileKey;
  }

  public String getDiffSha256() {
    return diffSha256;
  }

  public void setDiffSha256(String diffSha256) {
    this.diffSha256 = diffSha256;
  }

  public String getDiffPreview() {
    return diffPreview;
  }

  public void setDiffPreview(String diffPreview) {
    this.diffPreview = diffPreview;
  }

  public String getApprovalInteractionId() {
    return approvalInteractionId;
  }

  public void setApprovalInteractionId(String approvalInteractionId) {
    this.approvalInteractionId = approvalInteractionId;
  }

  public String getSnapshotArtifactId() {
    return snapshotArtifactId;
  }

  public void setSnapshotArtifactId(String snapshotArtifactId) {
    this.snapshotArtifactId = snapshotArtifactId;
  }

  public String getSnapshotPath() {
    return snapshotPath;
  }

  public void setSnapshotPath(String snapshotPath) {
    this.snapshotPath = snapshotPath;
  }

  public String getProtectionLevel() {
    return protectionLevel;
  }

  public void setProtectionLevel(String protectionLevel) {
    this.protectionLevel = protectionLevel;
  }

  public String getRollbackStatus() {
    return rollbackStatus;
  }

  public void setRollbackStatus(String rollbackStatus) {
    this.rollbackStatus = rollbackStatus;
  }

  public String getRollbackConflictReason() {
    return rollbackConflictReason;
  }

  public void setRollbackConflictReason(String rollbackConflictReason) {
    this.rollbackConflictReason = rollbackConflictReason;
  }

  public String getRollbackActualHash() {
    return rollbackActualHash;
  }

  public void setRollbackActualHash(String rollbackActualHash) {
    this.rollbackActualHash = rollbackActualHash;
  }

  public String getRolledBackBy() {
    return rolledBackBy;
  }

  public void setRolledBackBy(String rolledBackBy) {
    this.rolledBackBy = rolledBackBy;
  }

  public Instant getRolledBackAt() {
    return rolledBackAt;
  }

  public void setRolledBackAt(Instant rolledBackAt) {
    this.rolledBackAt = rolledBackAt;
  }

  public String getRollbackTraceId() {
    return rollbackTraceId;
  }

  public void setRollbackTraceId(String rollbackTraceId) {
    this.rollbackTraceId = rollbackTraceId;
  }

  public String getTraceId() {
    return traceId;
  }

  public void setTraceId(String traceId) {
    this.traceId = traceId;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }

  public void setCreatedAt(Instant createdAt) {
    this.createdAt = createdAt;
  }

  public Instant getUpdatedAt() {
    return updatedAt;
  }

  public void setUpdatedAt(Instant updatedAt) {
    this.updatedAt = updatedAt;
  }
}
