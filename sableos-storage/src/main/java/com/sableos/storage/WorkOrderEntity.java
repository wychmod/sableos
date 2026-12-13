package com.sableos.storage;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import java.time.Instant;
import org.springframework.data.domain.Persistable;

/** work_orders 表实体（023）。状态迁移全部走仓储的条件 CAS UPDATE，不交给 JPA 乐观锁。 */
@Entity
@Table(name = "work_orders")
public class WorkOrderEntity implements Persistable<String> {

  @Id
  @Column(name = "work_order_id", length = 64, nullable = false)
  private String workOrderId;

  @Column(name = "parent_run_id", length = 64, nullable = false)
  private String parentRunId;

  @Column(name = "parent_session_id", length = 255, nullable = false)
  private String parentSessionId;

  @Column(name = "child_run_id", length = 64, nullable = false)
  private String childRunId;

  @Column(name = "child_session_id", length = 255, nullable = false)
  private String childSessionId;

  /** 054：续派来源工单；首次派工为 NULL（V21 起同一子会话可对应多张工单）。 */
  @Column(name = "source_work_order_id", length = 64)
  private String sourceWorkOrderId;

  @Column(name = "idempotency_key", length = 128, nullable = false)
  private String idempotencyKey;

  @Column(name = "request_fingerprint", length = 64, nullable = false)
  private String requestFingerprint;

  @Column(name = "parent_profile_name", length = 255, nullable = false)
  private String parentProfileName;

  @Column(name = "target_profile_name", length = 255, nullable = false)
  private String targetProfileName;

  @Column(name = "mode", length = 16, nullable = false)
  private String mode;

  @Column(name = "depth", nullable = false)
  private int depth;

  @Column(name = "owner_principal_id", length = 128)
  private String ownerPrincipalId;

  @Column(name = "trace_id", length = 64)
  private String traceId;

  @Column(name = "task_title", length = 255, nullable = false)
  private String taskTitle;

  @Column(name = "task_input_json", nullable = false)
  private String taskInputJson;

  @Column(name = "granted_tools_json", nullable = false)
  private String grantedToolsJson;

  @Column(name = "workspace_id", length = 64)
  private String workspaceId;

  @Column(name = "budget_ms")
  private Long budgetMs;

  @Column(name = "status", length = 24, nullable = false)
  private String status;

  @Column(name = "result_summary")
  private String resultSummary;

  @Column(name = "error_message")
  private String errorMessage;

  @Column(name = "active_duration_ms", nullable = false)
  private long activeDurationMs;

  @Column(name = "prompt_tokens")
  private Integer promptTokens;

  @Column(name = "completion_tokens")
  private Integer completionTokens;

  @Column(name = "total_tokens")
  private Integer totalTokens;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  @Column(name = "started_at")
  private Instant startedAt;

  @Column(name = "finished_at")
  private Instant finishedAt;

  @Column(name = "updated_at", nullable = false)
  private Instant updatedAt;

  private transient boolean insertPending = true;

  @PrePersist
  void markInsertPending() {
    this.insertPending = true;
  }

  @Override
  public String getId() {
    return workOrderId;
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

  public void insertAsNew() {
    this.insertPending = true;
  }

  public String getWorkOrderId() {
    return workOrderId;
  }

  public void setWorkOrderId(String workOrderId) {
    this.workOrderId = workOrderId;
  }

  public String getParentRunId() {
    return parentRunId;
  }

  public void setParentRunId(String parentRunId) {
    this.parentRunId = parentRunId;
  }

  public String getParentSessionId() {
    return parentSessionId;
  }

  public void setParentSessionId(String parentSessionId) {
    this.parentSessionId = parentSessionId;
  }

  public String getChildRunId() {
    return childRunId;
  }

  public void setChildRunId(String childRunId) {
    this.childRunId = childRunId;
  }

  public String getChildSessionId() {
    return childSessionId;
  }

  public void setChildSessionId(String childSessionId) {
    this.childSessionId = childSessionId;
  }

  public String getSourceWorkOrderId() {
    return sourceWorkOrderId;
  }

  public void setSourceWorkOrderId(String sourceWorkOrderId) {
    this.sourceWorkOrderId = sourceWorkOrderId;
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

  public String getParentProfileName() {
    return parentProfileName;
  }

  public void setParentProfileName(String parentProfileName) {
    this.parentProfileName = parentProfileName;
  }

  public String getTargetProfileName() {
    return targetProfileName;
  }

  public void setTargetProfileName(String targetProfileName) {
    this.targetProfileName = targetProfileName;
  }

  public String getMode() {
    return mode;
  }

  public void setMode(String mode) {
    this.mode = mode;
  }

  public int getDepth() {
    return depth;
  }

  public void setDepth(int depth) {
    this.depth = depth;
  }

  public String getOwnerPrincipalId() {
    return ownerPrincipalId;
  }

  public void setOwnerPrincipalId(String ownerPrincipalId) {
    this.ownerPrincipalId = ownerPrincipalId;
  }

  public String getTraceId() {
    return traceId;
  }

  public void setTraceId(String traceId) {
    this.traceId = traceId;
  }

  public String getTaskTitle() {
    return taskTitle;
  }

  public void setTaskTitle(String taskTitle) {
    this.taskTitle = taskTitle;
  }

  public String getTaskInputJson() {
    return taskInputJson;
  }

  public void setTaskInputJson(String taskInputJson) {
    this.taskInputJson = taskInputJson;
  }

  public String getGrantedToolsJson() {
    return grantedToolsJson;
  }

  public void setGrantedToolsJson(String grantedToolsJson) {
    this.grantedToolsJson = grantedToolsJson;
  }

  public String getWorkspaceId() {
    return workspaceId;
  }

  public void setWorkspaceId(String workspaceId) {
    this.workspaceId = workspaceId;
  }

  public Long getBudgetMs() {
    return budgetMs;
  }

  public void setBudgetMs(Long budgetMs) {
    this.budgetMs = budgetMs;
  }

  public String getStatus() {
    return status;
  }

  public void setStatus(String status) {
    this.status = status;
  }

  public String getResultSummary() {
    return resultSummary;
  }

  public void setResultSummary(String resultSummary) {
    this.resultSummary = resultSummary;
  }

  public String getErrorMessage() {
    return errorMessage;
  }

  public void setErrorMessage(String errorMessage) {
    this.errorMessage = errorMessage;
  }

  public long getActiveDurationMs() {
    return activeDurationMs;
  }

  public void setActiveDurationMs(long activeDurationMs) {
    this.activeDurationMs = activeDurationMs;
  }

  public Integer getPromptTokens() {
    return promptTokens;
  }

  public void setPromptTokens(Integer promptTokens) {
    this.promptTokens = promptTokens;
  }

  public Integer getCompletionTokens() {
    return completionTokens;
  }

  public void setCompletionTokens(Integer completionTokens) {
    this.completionTokens = completionTokens;
  }

  public Integer getTotalTokens() {
    return totalTokens;
  }

  public void setTotalTokens(Integer totalTokens) {
    this.totalTokens = totalTokens;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }

  public void setCreatedAt(Instant createdAt) {
    this.createdAt = createdAt;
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

  public Instant getUpdatedAt() {
    return updatedAt;
  }

  public void setUpdatedAt(Instant updatedAt) {
    this.updatedAt = updatedAt;
  }
}
