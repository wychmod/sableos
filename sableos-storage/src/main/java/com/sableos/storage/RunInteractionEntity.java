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

/** run_interactions 表实体。version 由 CAS 语句手动维护，不交给 JPA 乐观锁。 */
@Entity
@Table(name = "run_interactions")
public class RunInteractionEntity implements Persistable<String> {

  @Id
  @Column(name = "request_id", length = 128, nullable = false)
  private String requestId;

  @Column(name = "run_id", length = 64, nullable = false)
  private String runId;

  @Column(name = "session_id", length = 255, nullable = false)
  private String sessionId;

  @Column(name = "trace_id", length = 64)
  private String traceId;

  @Column(name = "interaction_type", length = 16, nullable = false)
  private String interactionType;

  @Column(name = "status", length = 16, nullable = false)
  private String status;

  @Column(name = "initiator_principal_id", length = 128)
  private String initiatorPrincipalId;

  @Column(name = "eligible_principals_json")
  private String eligiblePrincipalsJson;

  @Column(name = "eligible_roles_json")
  private String eligibleRolesJson;

  @Column(name = "tool_call_id", length = 128)
  private String toolCallId;

  @Column(name = "tool_name", length = 128)
  private String toolName;

  @Column(name = "logical_target", length = 512)
  private String logicalTarget;

  @Column(name = "resolved_target")
  private String resolvedTarget;

  @Column(name = "target_version", length = 128)
  private String targetVersion;

  @Column(name = "params_hash", length = 128)
  private String paramsHash;

  @Column(name = "params_summary")
  private String paramsSummary;

  @Column(name = "prompt_payload_json")
  private String promptPayloadJson;

  @Column(name = "decided_by_principal_id", length = 128)
  private String decidedByPrincipalId;

  @Column(name = "decision_payload_json")
  private String decisionPayloadJson;

  @Column(name = "decision_note")
  private String decisionNote;

  @Column(name = "decided_at")
  private Instant decidedAt;

  @Column(name = "execution_phase", length = 24, nullable = false)
  private String executionPhase;

  @Column(name = "execution_outcome", length = 16, nullable = false)
  private String executionOutcome;

  @Column(name = "execution_tool_invocation_id")
  private Long executionToolInvocationId;

  @Column(name = "invalidation_reason", length = 512)
  private String invalidationReason;

  @Column(name = "version", nullable = false)
  private long version;

  @Column(name = "expires_at", nullable = false)
  private Instant expiresAt;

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
    return requestId;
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

  public String getRequestId() {
    return requestId;
  }

  public void setRequestId(String requestId) {
    this.requestId = requestId;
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

  public String getTraceId() {
    return traceId;
  }

  public void setTraceId(String traceId) {
    this.traceId = traceId;
  }

  public String getInteractionType() {
    return interactionType;
  }

  public void setInteractionType(String interactionType) {
    this.interactionType = interactionType;
  }

  public String getStatus() {
    return status;
  }

  public void setStatus(String status) {
    this.status = status;
  }

  public String getInitiatorPrincipalId() {
    return initiatorPrincipalId;
  }

  public void setInitiatorPrincipalId(String initiatorPrincipalId) {
    this.initiatorPrincipalId = initiatorPrincipalId;
  }

  public String getEligiblePrincipalsJson() {
    return eligiblePrincipalsJson;
  }

  public void setEligiblePrincipalsJson(String eligiblePrincipalsJson) {
    this.eligiblePrincipalsJson = eligiblePrincipalsJson;
  }

  public String getEligibleRolesJson() {
    return eligibleRolesJson;
  }

  public void setEligibleRolesJson(String eligibleRolesJson) {
    this.eligibleRolesJson = eligibleRolesJson;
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

  public String getLogicalTarget() {
    return logicalTarget;
  }

  public void setLogicalTarget(String logicalTarget) {
    this.logicalTarget = logicalTarget;
  }

  public String getResolvedTarget() {
    return resolvedTarget;
  }

  public void setResolvedTarget(String resolvedTarget) {
    this.resolvedTarget = resolvedTarget;
  }

  public String getTargetVersion() {
    return targetVersion;
  }

  public void setTargetVersion(String targetVersion) {
    this.targetVersion = targetVersion;
  }

  public String getParamsHash() {
    return paramsHash;
  }

  public void setParamsHash(String paramsHash) {
    this.paramsHash = paramsHash;
  }

  public String getParamsSummary() {
    return paramsSummary;
  }

  public void setParamsSummary(String paramsSummary) {
    this.paramsSummary = paramsSummary;
  }

  public String getPromptPayloadJson() {
    return promptPayloadJson;
  }

  public void setPromptPayloadJson(String promptPayloadJson) {
    this.promptPayloadJson = promptPayloadJson;
  }

  public String getDecidedByPrincipalId() {
    return decidedByPrincipalId;
  }

  public void setDecidedByPrincipalId(String decidedByPrincipalId) {
    this.decidedByPrincipalId = decidedByPrincipalId;
  }

  public String getDecisionPayloadJson() {
    return decisionPayloadJson;
  }

  public void setDecisionPayloadJson(String decisionPayloadJson) {
    this.decisionPayloadJson = decisionPayloadJson;
  }

  public String getDecisionNote() {
    return decisionNote;
  }

  public void setDecisionNote(String decisionNote) {
    this.decisionNote = decisionNote;
  }

  public Instant getDecidedAt() {
    return decidedAt;
  }

  public void setDecidedAt(Instant decidedAt) {
    this.decidedAt = decidedAt;
  }

  public String getExecutionPhase() {
    return executionPhase;
  }

  public void setExecutionPhase(String executionPhase) {
    this.executionPhase = executionPhase;
  }

  public String getExecutionOutcome() {
    return executionOutcome;
  }

  public void setExecutionOutcome(String executionOutcome) {
    this.executionOutcome = executionOutcome;
  }

  public Long getExecutionToolInvocationId() {
    return executionToolInvocationId;
  }

  public void setExecutionToolInvocationId(Long executionToolInvocationId) {
    this.executionToolInvocationId = executionToolInvocationId;
  }

  public String getInvalidationReason() {
    return invalidationReason;
  }

  public void setInvalidationReason(String invalidationReason) {
    this.invalidationReason = invalidationReason;
  }

  public long getVersion() {
    return version;
  }

  public void setVersion(long version) {
    this.version = version;
  }

  public Instant getExpiresAt() {
    return expiresAt;
  }

  public void setExpiresAt(Instant expiresAt) {
    this.expiresAt = expiresAt;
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
