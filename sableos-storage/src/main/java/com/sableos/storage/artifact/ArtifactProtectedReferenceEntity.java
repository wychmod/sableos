package com.sableos.storage.artifact;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.io.Serializable;
import java.time.Instant;
import java.util.Objects;

/**
 * {@code artifact_protected_references} 的 JPA 映射（数据模型 §2.2）。
 *
 * <p>联合主键 {@code (workspace_key, artifact_id, reference_id)}：同一申请的重复引用天然幂等。
 */
@Entity
@Table(name = "artifact_protected_references")
public class ArtifactProtectedReferenceEntity {

  @EmbeddedId private Key id;

  @Column(name = "kind", nullable = false)
  private String kind;

  @Column(name = "owner_id")
  private String ownerId;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  @Column(name = "runtime_instance_id")
  private String runtimeInstanceId;

  /** JPA 要求的无参构造。 */
  protected ArtifactProtectedReferenceEntity() {}

  public static ArtifactProtectedReferenceEntity of(
      String workspaceKey,
      String artifactId,
      String referenceId,
      String kind,
      String ownerId,
      Instant createdAt,
      String runtimeInstanceId) {
    ArtifactProtectedReferenceEntity entity = new ArtifactProtectedReferenceEntity();
    entity.id = new Key(workspaceKey, artifactId, referenceId);
    entity.kind = kind;
    entity.ownerId = ownerId;
    entity.createdAt = createdAt;
    entity.runtimeInstanceId = runtimeInstanceId;
    return entity;
  }

  public Key getId() {
    return id;
  }

  public String getArtifactId() {
    return id == null ? null : id.getArtifactId();
  }

  public String getReferenceId() {
    return id == null ? null : id.getReferenceId();
  }

  public String getKind() {
    return kind;
  }

  public String getOwnerId() {
    return ownerId;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }

  public String getRuntimeInstanceId() {
    return runtimeInstanceId;
  }

  /** 联合主键。 */
  @Embeddable
  public static class Key implements Serializable {

    private static final long serialVersionUID = 1L;

    @Column(name = "workspace_key", nullable = false)
    private String workspaceKey;

    @Column(name = "artifact_id", nullable = false)
    private String artifactId;

    @Column(name = "reference_id", nullable = false)
    private String referenceId;

    /** JPA 要求的无参构造。 */
    protected Key() {}

    public Key(String workspaceKey, String artifactId, String referenceId) {
      this.workspaceKey = workspaceKey;
      this.artifactId = artifactId;
      this.referenceId = referenceId;
    }

    public String getWorkspaceKey() {
      return workspaceKey;
    }

    public String getArtifactId() {
      return artifactId;
    }

    public String getReferenceId() {
      return referenceId;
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
          && Objects.equals(artifactId, key.artifactId)
          && Objects.equals(referenceId, key.referenceId);
    }

    @Override
    public int hashCode() {
      return Objects.hash(workspaceKey, artifactId, referenceId);
    }
  }
}
