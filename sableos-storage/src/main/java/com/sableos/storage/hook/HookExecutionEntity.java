package com.sableos.storage.hook;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/**
 * {@code hook_executions} 表的 JPA 映射（029，Flyway V17）。
 *
 * <p>表结构的唯一权威是 Flyway 双轨迁移脚本，本类只做映射，禁用 ddl-auto 改结构。 去重键 {@code UNIQUE (hook_id, event_id)}
 * 由库级唯一约束兜底；{@code hook_id} / {@code hook_name} 是快照，规则删除后历史审计仍然可查。
 */
@Entity
@Table(name = "hook_executions")
public class HookExecutionEntity {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "hook_id", nullable = false, length = 64)
  private String hookId;

  @Column(name = "hook_name", nullable = false, length = 128)
  private String hookName;

  @Column(name = "hook_point", nullable = false, length = 32)
  private String hookPoint;

  @Column(name = "action_type", nullable = false, length = 32)
  private String actionType;

  @Column(name = "event_id", nullable = false, length = 128)
  private String eventId;

  @Column(name = "run_id", length = 64)
  private String runId;

  @Column(name = "session_id", nullable = false, length = 255)
  private String sessionId;

  @Column(name = "tool_call_id", length = 128)
  private String toolCallId;

  @Column(name = "tool_name", length = 128)
  private String toolName;

  @Column(name = "profile_name", nullable = false, length = 128)
  private String profileName;

  @Column(name = "run_mode", nullable = false, length = 32)
  private String runMode;

  @Column(name = "execution_order", nullable = false)
  private int executionOrder;

  @Column(name = "decision", length = 32)
  private String decision;

  @Column(name = "status", nullable = false, length = 32)
  private String status;

  @Column(name = "execution_mode", nullable = false, length = 32)
  private String executionMode;

  @Column(name = "reason")
  private String reason;

  @Column(name = "input_summary_json")
  private String inputSummaryJson;

  @Column(name = "duration_ms", nullable = false)
  private long durationMs;

  @Column(name = "trace_id", length = 64)
  private String traceId;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  @Column(name = "finished_at")
  private Instant finishedAt;

  /** JPA 要求的无参构造。 */
  protected HookExecutionEntity() {}

  public Long getId() {
    return id;
  }

  public void setId(Long id) {
    this.id = id;
  }

  public String getHookId() {
    return hookId;
  }

  public void setHookId(String hookId) {
    this.hookId = hookId;
  }

  public String getHookName() {
    return hookName;
  }

  public void setHookName(String hookName) {
    this.hookName = hookName;
  }

  public String getHookPoint() {
    return hookPoint;
  }

  public void setHookPoint(String hookPoint) {
    this.hookPoint = hookPoint;
  }

  public String getActionType() {
    return actionType;
  }

  public void setActionType(String actionType) {
    this.actionType = actionType;
  }

  public String getEventId() {
    return eventId;
  }

  public void setEventId(String eventId) {
    this.eventId = eventId;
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

  public String getProfileName() {
    return profileName;
  }

  public void setProfileName(String profileName) {
    this.profileName = profileName;
  }

  public String getRunMode() {
    return runMode;
  }

  public void setRunMode(String runMode) {
    this.runMode = runMode;
  }

  public int getExecutionOrder() {
    return executionOrder;
  }

  public void setExecutionOrder(int executionOrder) {
    this.executionOrder = executionOrder;
  }

  public String getDecision() {
    return decision;
  }

  public void setDecision(String decision) {
    this.decision = decision;
  }

  public String getStatus() {
    return status;
  }

  public void setStatus(String status) {
    this.status = status;
  }

  public String getExecutionMode() {
    return executionMode;
  }

  public void setExecutionMode(String executionMode) {
    this.executionMode = executionMode;
  }

  public String getReason() {
    return reason;
  }

  public void setReason(String reason) {
    this.reason = reason;
  }

  public String getInputSummaryJson() {
    return inputSummaryJson;
  }

  public void setInputSummaryJson(String inputSummaryJson) {
    this.inputSummaryJson = inputSummaryJson;
  }

  public long getDurationMs() {
    return durationMs;
  }

  public void setDurationMs(long durationMs) {
    this.durationMs = durationMs;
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

  public Instant getFinishedAt() {
    return finishedAt;
  }

  public void setFinishedAt(Instant finishedAt) {
    this.finishedAt = finishedAt;
  }
}
