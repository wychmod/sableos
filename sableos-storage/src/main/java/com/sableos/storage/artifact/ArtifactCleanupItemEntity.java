package com.sableos.storage.artifact;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.io.Serializable;
import java.time.Instant;
import java.util.Objects;

/** {@code artifact_cleanup_items} 的 JPA 映射（数据模型 §2.4）。 */
@Entity
@Table(name = "artifact_cleanup_items")
public class ArtifactCleanupItemEntity {

  @EmbeddedId private Key id;

  @Column(name = "category", nullable = false)
  private String category;

  @Column(name = "requested_size_bytes", nullable = false)
  private long requestedSizeBytes;

  @Column(name = "state", nullable = false)
  private String state;

  @Column(name = "claim_token")
  private String claimToken;

  @Column(name = "reason_code")
  private String reasonCode;

  @Column(name = "released_bytes", nullable = false)
  private long releasedBytes;

  @Column(name = "finalized_at")
  private Instant finalizedAt;

  /** JPA 要求的无参构造。 */
  protected ArtifactCleanupItemEntity() {}

  public static ArtifactCleanupItemEntity of(
      String workspaceKey,
      String cleanupRunId,
      String artifactId,
      String category,
      long requestedSize) {
    ArtifactCleanupItemEntity entity = new ArtifactCleanupItemEntity();
    entity.id = new Key(workspaceKey, cleanupRunId, artifactId);
    entity.category = category;
    entity.requestedSizeBytes = requestedSize;
    entity.state = "PENDING";
    entity.releasedBytes = 0L;
    return entity;
  }

  public Key getId() {
    return id;
  }

  public String getArtifactId() {
    return id == null ? null : id.getArtifactId();
  }

  public String getCleanupRunId() {
    return id == null ? null : id.getCleanupRunId();
  }

  public String getCategory() {
    return category;
  }

  public long getRequestedSizeBytes() {
    return requestedSizeBytes;
  }

  public String getState() {
    return state;
  }

  public void setState(String state) {
    this.state = state;
  }

  public String getClaimToken() {
    return claimToken;
  }

  public void setClaimToken(String claimToken) {
    this.claimToken = claimToken;
  }

  public String getReasonCode() {
    return reasonCode;
  }

  public void setReasonCode(String reasonCode) {
    this.reasonCode = reasonCode;
  }

  public long getReleasedBytes() {
    return releasedBytes;
  }

  public void setReleasedBytes(long releasedBytes) {
    this.releasedBytes = releasedBytes;
  }

  public Instant getFinalizedAt() {
    return finalizedAt;
  }

  public void setFinalizedAt(Instant finalizedAt) {
    this.finalizedAt = finalizedAt;
  }

  /** 联合主键。 */
  @Embeddable
  public static class Key implements Serializable {

    private static final long serialVersionUID = 1L;

    @Column(name = "workspace_key", nullable = false)
    private String workspaceKey;

    @Column(name = "cleanup_run_id", nullable = false)
    private String cleanupRunId;

    @Column(name = "artifact_id", nullable = false)
    private String artifactId;

    /** JPA 要求的无参构造。 */
    protected Key() {}

    public Key(String workspaceKey, String cleanupRunId, String artifactId) {
      this.workspaceKey = workspaceKey;
      this.cleanupRunId = cleanupRunId;
      this.artifactId = artifactId;
    }

    public String getWorkspaceKey() {
      return workspaceKey;
    }

    public String getCleanupRunId() {
      return cleanupRunId;
    }

    public String getArtifactId() {
      return artifactId;
    }

    @Override
    public boolean equals(Object other) {
      if (this == other) {
        return true;
      }
      if (!(other instanceof Key key)) {
        return false;
      }
      return Objects.equals(workspaceKey, key.workspaceKey)
          && Objects.equals(cleanupRunId, key.cleanupRunId)
          && Objects.equals(artifactId, key.artifactId);
    }

    @Override
    public int hashCode() {
      return Objects.hash(workspaceKey, cleanupRunId, artifactId);
    }
  }
}
