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

/** task_workspaces 表实体（025）。 */
@Entity
@Table(name = "task_workspaces")
public class TaskWorkspaceEntity implements Persistable<String> {

  @Id
  @Column(name = "workspace_id", length = 64, nullable = false)
  private String workspaceId;

  @Column(name = "work_order_id", length = 128)
  private String workOrderId;

  @Column(name = "run_id", length = 128)
  private String runId;

  @Column(name = "session_id", length = 255)
  private String sessionId;

  @Column(name = "owner_principal_id", length = 128)
  private String ownerPrincipalId;

  @Column(name = "workspace_type", length = 32, nullable = false)
  private String workspaceType;

  @Column(name = "root_path", nullable = false)
  private String rootPath;

  @Column(name = "source_repo_path")
  private String sourceRepoPath;

  @Column(name = "base_ref", length = 255)
  private String baseRef;

  @Column(name = "branch_name", length = 255)
  private String branchName;

  @Column(name = "status", length = 32, nullable = false)
  private String status;

  @Column(name = "cleanup_reason")
  private String cleanupReason;

  @Column(name = "cleaned_by", length = 128)
  private String cleanedBy;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  @Column(name = "updated_at", nullable = false)
  private Instant updatedAt;

  @Column(name = "cleaned_at")
  private Instant cleanedAt;

  private transient boolean insertPending = true;

  @PrePersist
  void markInsertPending() {
    this.insertPending = true;
  }

  @Override
  public String getId() {
    return workspaceId;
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

  public String getWorkspaceId() {
    return workspaceId;
  }

  public void setWorkspaceId(String workspaceId) {
    this.workspaceId = workspaceId;
  }

  public String getWorkOrderId() {
    return workOrderId;
  }

  public void setWorkOrderId(String workOrderId) {
    this.workOrderId = workOrderId;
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

  public String getOwnerPrincipalId() {
    return ownerPrincipalId;
  }

  public void setOwnerPrincipalId(String ownerPrincipalId) {
    this.ownerPrincipalId = ownerPrincipalId;
  }

  public String getWorkspaceType() {
    return workspaceType;
  }

  public void setWorkspaceType(String workspaceType) {
    this.workspaceType = workspaceType;
  }

  public String getRootPath() {
    return rootPath;
  }

  public void setRootPath(String rootPath) {
    this.rootPath = rootPath;
  }

  public String getSourceRepoPath() {
    return sourceRepoPath;
  }

  public void setSourceRepoPath(String sourceRepoPath) {
    this.sourceRepoPath = sourceRepoPath;
  }

  public String getBaseRef() {
    return baseRef;
  }

  public void setBaseRef(String baseRef) {
    this.baseRef = baseRef;
  }

  public String getBranchName() {
    return branchName;
  }

  public void setBranchName(String branchName) {
    this.branchName = branchName;
  }

  public String getStatus() {
    return status;
  }

  public void setStatus(String status) {
    this.status = status;
  }

  public String getCleanupReason() {
    return cleanupReason;
  }

  public void setCleanupReason(String cleanupReason) {
    this.cleanupReason = cleanupReason;
  }

  public String getCleanedBy() {
    return cleanedBy;
  }

  public void setCleanedBy(String cleanedBy) {
    this.cleanedBy = cleanedBy;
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

  public Instant getCleanedAt() {
    return cleanedAt;
  }

  public void setCleanedAt(Instant cleanedAt) {
    this.cleanedAt = cleanedAt;
  }
}
