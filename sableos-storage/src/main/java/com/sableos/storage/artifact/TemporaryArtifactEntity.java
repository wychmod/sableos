package com.sableos.storage.artifact;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/**
 * {@code temporary_artifacts} 的 JPA 映射（列语义见 specs/034-temporary-artifact-retention/data-model.md
 * §2.1）。
 *
 * <p>表结构唯一权威是 Flyway 双轨 V20；本类只做映射，禁用 {@code ddl-auto} 改结构。{@code version} 是应用层 CAS 字段， 不使用
 * {@code @Version}（版本推进由显式条件更新完成，便于两类数据库上给出同样的行为）。
 */
@Entity
@Table(name = "temporary_artifacts")
public class TemporaryArtifactEntity {

  private static final long serialVersionUID = 1L;

  @Id
  @Column(name = "artifact_id", nullable = false)
  private String artifactId;

  @Column(name = "workspace_key", nullable = false)
  private String workspaceKey;

  @Column(name = "category", nullable = false)
  private String category;

  @Column(name = "storage_key", nullable = false)
  private String storageKey;

  @Column(name = "source_run_id", nullable = false)
  private String sourceRunId;

  @Column(name = "source_object_id", nullable = false)
  private String sourceObjectId;

  @Column(name = "source_session_id")
  private String sourceSessionId;

  @Column(name = "size_bytes", nullable = false)
  private long sizeBytes;

  @Column(name = "content_sha256", nullable = false)
  private String contentSha256;

  @Column(name = "storage_fingerprint", nullable = false)
  private String storageFingerprint;

  @Column(name = "published_at", nullable = false)
  private Instant publishedAt;

  @Column(name = "retain_until")
  private Instant retainUntil;

  @Column(name = "retention_reason")
  private String retentionReason;

  @Column(name = "status", nullable = false)
  private String status;

  @Column(name = "object_state", nullable = false)
  private String objectState;

  @Column(name = "version", nullable = false)
  private long version;

  @Column(name = "claim_token")
  private String claimToken;

  @Column(name = "cleanup_run_id")
  private String cleanupRunId;

  @Column(name = "claimed_at")
  private Instant claimedAt;

  @Column(name = "updated_at", nullable = false)
  private Instant updatedAt;

  @Column(name = "deleted_at")
  private Instant deletedAt;

  @Column(name = "last_failure_code")
  private String lastFailureCode;

  /** JPA 要求的无参构造。 */
  protected TemporaryArtifactEntity() {}

  public String getArtifactId() {
    return artifactId;
  }

  public void setArtifactId(String artifactId) {
    this.artifactId = artifactId;
  }

  public String getWorkspaceKey() {
    return workspaceKey;
  }

  public void setWorkspaceKey(String workspaceKey) {
    this.workspaceKey = workspaceKey;
  }

  public String getCategory() {
    return category;
  }

  public void setCategory(String category) {
    this.category = category;
  }

  public String getStorageKey() {
    return storageKey;
  }

  public void setStorageKey(String storageKey) {
    this.storageKey = storageKey;
  }

  public String getSourceRunId() {
    return sourceRunId;
  }

  public void setSourceRunId(String sourceRunId) {
    this.sourceRunId = sourceRunId;
  }

  public String getSourceObjectId() {
    return sourceObjectId;
  }

  public void setSourceObjectId(String sourceObjectId) {
    this.sourceObjectId = sourceObjectId;
  }

  public String getSourceSessionId() {
    return sourceSessionId;
  }

  public void setSourceSessionId(String sourceSessionId) {
    this.sourceSessionId = sourceSessionId;
  }

  public long getSizeBytes() {
    return sizeBytes;
  }

  public void setSizeBytes(long sizeBytes) {
    this.sizeBytes = sizeBytes;
  }

  public String getContentSha256() {
    return contentSha256;
  }

  public void setContentSha256(String contentSha256) {
    this.contentSha256 = contentSha256;
  }

  public String getStorageFingerprint() {
    return storageFingerprint;
  }

  public void setStorageFingerprint(String storageFingerprint) {
    this.storageFingerprint = storageFingerprint;
  }

  public Instant getPublishedAt() {
    return publishedAt;
  }

  public void setPublishedAt(Instant publishedAt) {
    this.publishedAt = publishedAt;
  }

  public Instant getRetainUntil() {
    return retainUntil;
  }

  public void setRetainUntil(Instant retainUntil) {
    this.retainUntil = retainUntil;
  }

  public String getRetentionReason() {
    return retentionReason;
  }

  public void setRetentionReason(String retentionReason) {
    this.retentionReason = retentionReason;
  }

  public String getStatus() {
    return status;
  }

  public void setStatus(String status) {
    this.status = status;
  }

  public String getObjectState() {
    return objectState;
  }

  public void setObjectState(String objectState) {
    this.objectState = objectState;
  }

  public long getVersion() {
    return version;
  }

  public void setVersion(long version) {
    this.version = version;
  }

  public String getClaimToken() {
    return claimToken;
  }

  public void setClaimToken(String claimToken) {
    this.claimToken = claimToken;
  }

  public String getCleanupRunId() {
    return cleanupRunId;
  }

  public void setCleanupRunId(String cleanupRunId) {
    this.cleanupRunId = cleanupRunId;
  }

  public Instant getClaimedAt() {
    return claimedAt;
  }

  public void setClaimedAt(Instant claimedAt) {
    this.claimedAt = claimedAt;
  }

  public Instant getUpdatedAt() {
    return updatedAt;
  }

  public void setUpdatedAt(Instant updatedAt) {
    this.updatedAt = updatedAt;
  }

  public Instant getDeletedAt() {
    return deletedAt;
  }

  public void setDeletedAt(Instant deletedAt) {
    this.deletedAt = deletedAt;
  }

  public String getLastFailureCode() {
    return lastFailureCode;
  }

  public void setLastFailureCode(String lastFailureCode) {
    this.lastFailureCode = lastFailureCode;
  }
}
