package com.sableos.storage.artifact;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/** {@code artifact_cleanup_runs} 的 JPA 映射（数据模型 §2.3）。 */
@Entity
@Table(name = "artifact_cleanup_runs")
public class ArtifactCleanupRunEntity {

  @Id
  @Column(name = "cleanup_run_id", nullable = false)
  private String cleanupRunId;

  @Column(name = "workspace_key", nullable = false)
  private String workspaceKey;

  @Column(name = "status", nullable = false)
  private String status;

  @Column(name = "executed_by", nullable = false)
  private String executedBy;

  @Column(name = "idempotency_key", nullable = false)
  private String idempotencyKey;

  @Column(name = "selection_digest", nullable = false)
  private String selectionDigest;

  @Column(name = "trace_id")
  private String traceId;

  @Column(name = "runtime_instance_id")
  private String runtimeInstanceId;

  @Column(name = "requested_at", nullable = false)
  private Instant requestedAt;

  @Column(name = "started_at")
  private Instant startedAt;

  @Column(name = "finished_at")
  private Instant finishedAt;

  /** JPA 要求的无参构造。 */
  protected ArtifactCleanupRunEntity() {}

  public String getCleanupRunId() {
    return cleanupRunId;
  }

  public void setCleanupRunId(String cleanupRunId) {
    this.cleanupRunId = cleanupRunId;
  }

  public String getWorkspaceKey() {
    return workspaceKey;
  }

  public void setWorkspaceKey(String workspaceKey) {
    this.workspaceKey = workspaceKey;
  }

  public String getStatus() {
    return status;
  }

  public void setStatus(String status) {
    this.status = status;
  }

  public String getExecutedBy() {
    return executedBy;
  }

  public void setExecutedBy(String executedBy) {
    this.executedBy = executedBy;
  }

  public String getIdempotencyKey() {
    return idempotencyKey;
  }

  public void setIdempotencyKey(String idempotencyKey) {
    this.idempotencyKey = idempotencyKey;
  }

  public String getSelectionDigest() {
    return selectionDigest;
  }

  public void setSelectionDigest(String selectionDigest) {
    this.selectionDigest = selectionDigest;
  }

  public String getTraceId() {
    return traceId;
  }

  public void setTraceId(String traceId) {
    this.traceId = traceId;
  }

  public String getRuntimeInstanceId() {
    return runtimeInstanceId;
  }

  public void setRuntimeInstanceId(String runtimeInstanceId) {
    this.runtimeInstanceId = runtimeInstanceId;
  }

  public Instant getRequestedAt() {
    return requestedAt;
  }

  public void setRequestedAt(Instant requestedAt) {
    this.requestedAt = requestedAt;
  }

  public Instant getStartedAt() {
    return startedAt;
  }

  public void setStartedAt(Instant startedAt) {
    this.startedAt = startedAt;
  }

  public Instant getFinishedAt() {
    return finishedAt;
  }

  public void setFinishedAt(Instant finishedAt) {
    this.finishedAt = finishedAt;
  }
}
