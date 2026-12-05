package com.sableos.storage.task;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/** team_task_audit 表实体（024）：重要变更审计流，只增不改。 */
@Entity
@Table(name = "team_task_audit")
public class TeamTaskAuditEntity {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  @Column(name = "id", nullable = false)
  private Long id;

  @Column(name = "task_id", length = 64, nullable = false)
  private String taskId;

  @Column(name = "scope_id", length = 128, nullable = false)
  private String scopeId;

  @Column(name = "action", length = 32, nullable = false)
  private String action;

  @Column(name = "actor_principal_id", length = 128, nullable = false)
  private String actorPrincipalId;

  @Column(name = "from_status", length = 24)
  private String fromStatus;

  @Column(name = "to_status", length = 24, nullable = false)
  private String toStatus;

  @Column(name = "from_version")
  private Long fromVersion;

  @Column(name = "to_version", nullable = false)
  private long toVersion;

  @Column(name = "detail_json", nullable = false)
  private String detailJson;

  @Column(name = "idempotency_key", length = 128)
  private String idempotencyKey;

  @Column(name = "request_fingerprint", length = 64)
  private String requestFingerprint;

  @Column(name = "trace_id", length = 64)
  private String traceId;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  public Long getId() {
    return id;
  }

  public void setId(Long id) {
    this.id = id;
  }

  public String getTaskId() {
    return taskId;
  }

  public void setTaskId(String taskId) {
    this.taskId = taskId;
  }

  public String getScopeId() {
    return scopeId;
  }

  public void setScopeId(String scopeId) {
    this.scopeId = scopeId;
  }

  public String getAction() {
    return action;
  }

  public void setAction(String action) {
    this.action = action;
  }

  public String getActorPrincipalId() {
    return actorPrincipalId;
  }

  public void setActorPrincipalId(String actorPrincipalId) {
    this.actorPrincipalId = actorPrincipalId;
  }

  public String getFromStatus() {
    return fromStatus;
  }

  public void setFromStatus(String fromStatus) {
    this.fromStatus = fromStatus;
  }

  public String getToStatus() {
    return toStatus;
  }

  public void setToStatus(String toStatus) {
    this.toStatus = toStatus;
  }

  public Long getFromVersion() {
    return fromVersion;
  }

  public void setFromVersion(Long fromVersion) {
    this.fromVersion = fromVersion;
  }

  public long getToVersion() {
    return toVersion;
  }

  public void setToVersion(long toVersion) {
    this.toVersion = toVersion;
  }

  public String getDetailJson() {
    return detailJson;
  }

  public void setDetailJson(String detailJson) {
    this.detailJson = detailJson;
  }

  public String getIdempotencyKey() {
    return idempotencyKey;
  }

  public void setIdempotencyKey(String idempotencyKey) {
    this.idempotencyKey = idempotencyKey;
  }

  public String getRequestFingerprint() {
    return requestFingerprint;
  }

  public void setRequestFingerprint(String requestFingerprint) {
    this.requestFingerprint = requestFingerprint;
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
}
