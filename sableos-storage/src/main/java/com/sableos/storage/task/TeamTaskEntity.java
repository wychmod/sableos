package com.sableos.storage.task;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import java.time.Instant;
import org.springframework.data.domain.Persistable;

/** team_tasks 表实体（024）。版本并发由仓储的条件 CAS UPDATE 裁决，不交给 JPA 乐观锁。 */
@Entity
@Table(name = "team_tasks")
public class TeamTaskEntity implements Persistable<String> {

  @Id
  @Column(name = "task_id", length = 64, nullable = false)
  private String taskId;

  @Column(name = "scope_id", length = 128, nullable = false)
  private String scopeId;

  @Column(name = "scope_type", length = 16, nullable = false)
  private String scopeType;

  @Column(name = "work_order_id", length = 64)
  private String workOrderId;

  @Column(name = "child_run_id", length = 64)
  private String childRunId;

  @Column(name = "session_id", length = 255)
  private String sessionId;

  @Column(name = "title", length = 256, nullable = false)
  private String title;

  @Column(name = "description")
  private String description;

  @Column(name = "status", length = 24, nullable = false)
  private String status;

  @Column(name = "assignee_principal_id", length = 128)
  private String assigneePrincipalId;

  @Column(name = "created_by_principal_id", length = 128, nullable = false)
  private String createdByPrincipalId;

  @Column(name = "blocked_reason")
  private String blockedReason;

  @Column(name = "version", nullable = false)
  private long version;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  @Column(name = "updated_at", nullable = false)
  private Instant updatedAt;

  @Column(name = "completed_at")
  private Instant completedAt;

  private transient boolean insertPending = true;

  @PrePersist
  void markInsertPending() {
    this.insertPending = true;
  }

  @Override
  public String getId() {
    return taskId;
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

  public String getScopeType() {
    return scopeType;
  }

  public void setScopeType(String scopeType) {
    this.scopeType = scopeType;
  }

  public String getWorkOrderId() {
    return workOrderId;
  }

  public void setWorkOrderId(String workOrderId) {
    this.workOrderId = workOrderId;
  }

  public String getChildRunId() {
    return childRunId;
  }

  public void setChildRunId(String childRunId) {
    this.childRunId = childRunId;
  }

  public String getSessionId() {
    return sessionId;
  }

  public void setSessionId(String sessionId) {
    this.sessionId = sessionId;
  }

  public String getTitle() {
    return title;
  }

  public void setTitle(String title) {
    this.title = title;
  }

  public String getDescription() {
    return description;
  }

  public void setDescription(String description) {
    this.description = description;
  }

  public String getStatus() {
    return status;
  }

  public void setStatus(String status) {
    this.status = status;
  }

  public String getAssigneePrincipalId() {
    return assigneePrincipalId;
  }

  public void setAssigneePrincipalId(String assigneePrincipalId) {
    this.assigneePrincipalId = assigneePrincipalId;
  }

  public String getCreatedByPrincipalId() {
    return createdByPrincipalId;
  }

  public void setCreatedByPrincipalId(String createdByPrincipalId) {
    this.createdByPrincipalId = createdByPrincipalId;
  }

  public String getBlockedReason() {
    return blockedReason;
  }

  public void setBlockedReason(String blockedReason) {
    this.blockedReason = blockedReason;
  }

  public long getVersion() {
    return version;
  }

  public void setVersion(long version) {
    this.version = version;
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

  public Instant getCompletedAt() {
    return completedAt;
  }

  public void setCompletedAt(Instant completedAt) {
    this.completedAt = completedAt;
  }
}
