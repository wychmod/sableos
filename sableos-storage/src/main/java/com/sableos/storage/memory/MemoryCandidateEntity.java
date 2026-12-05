package com.sableos.storage.memory;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/**
 * {@code memory_candidates} 表的 JPA 映射（027，Flyway V15）。
 *
 * <p>表结构的唯一权威是 Flyway 双轨迁移脚本，本类只做映射，禁用 ddl-auto 改结构。状态迁移一律由 {@code JpaMemoryCandidateStore} 以条件
 * {@code UPDATE} 完成，本类不提供业务 setter 以外的迁移方法。
 */
@Entity
@Table(name = "memory_candidates")
public class MemoryCandidateEntity {

  @Id
  @Column(name = "id", length = 64, nullable = false)
  private String id;

  @Column(name = "profile_name", nullable = false)
  private String profileName;

  @Column(name = "source_run_id", length = 64)
  private String sourceRunId;

  @Column(name = "source_session_id", nullable = false)
  private String sourceSessionId;

  @Column(name = "source_owner_principal_id")
  private String sourceOwnerPrincipalId;

  @Column(name = "source_visibility", nullable = false, length = 16)
  private String sourceVisibility;

  @Column(name = "extraction_llm_call_id")
  private Long extractionLlmCallId;

  @Column(name = "extraction_trace_id", length = 64)
  private String extractionTraceId;

  @Column(name = "fact_summary", nullable = false)
  private String factSummary;

  @Column(name = "approved_content")
  private String approvedContent;

  @Column(name = "category", nullable = false, length = 32)
  private String category;

  @Column(name = "suggested_scope", nullable = false, length = 16)
  private String suggestedScope;

  @Column(name = "target_scope", length = 16)
  private String targetScope;

  @Column(name = "fact_fingerprint", nullable = false, length = 64)
  private String factFingerprint;

  @Column(name = "correlation_id", length = 64)
  private String correlationId;

  @Column(name = "status", nullable = false, length = 32)
  private String status;

  @Column(name = "write_stage", nullable = false, length = 32)
  private String writeStage;

  @Column(name = "written_entry_id", length = 128)
  private String writtenEntryId;

  @Column(name = "sensitive_flagged", nullable = false)
  private boolean sensitiveFlagged;

  @Column(name = "status_reason")
  private String statusReason;

  @Column(name = "attempt_count", nullable = false)
  private int attemptCount;

  @Column(name = "suggested_expires_at")
  private Instant suggestedExpiresAt;

  @Column(name = "expires_at")
  private Instant expiresAt;

  @Column(name = "reviewed_by")
  private String reviewedBy;

  @Column(name = "reviewed_at")
  private Instant reviewedAt;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  @Column(name = "updated_at", nullable = false)
  private Instant updatedAt;

  /** JPA 要求的无参构造。 */
  protected MemoryCandidateEntity() {}

  public String getId() {
    return id;
  }

  public void setId(String id) {
    this.id = id;
  }

  public String getProfileName() {
    return profileName;
  }

  public void setProfileName(String profileName) {
    this.profileName = profileName;
  }

  public String getSourceRunId() {
    return sourceRunId;
  }

  public void setSourceRunId(String sourceRunId) {
    this.sourceRunId = sourceRunId;
  }

  public String getSourceSessionId() {
    return sourceSessionId;
  }

  public void setSourceSessionId(String sourceSessionId) {
    this.sourceSessionId = sourceSessionId;
  }

  public String getSourceOwnerPrincipalId() {
    return sourceOwnerPrincipalId;
  }

  public void setSourceOwnerPrincipalId(String sourceOwnerPrincipalId) {
    this.sourceOwnerPrincipalId = sourceOwnerPrincipalId;
  }

  public String getSourceVisibility() {
    return sourceVisibility;
  }

  public void setSourceVisibility(String sourceVisibility) {
    this.sourceVisibility = sourceVisibility;
  }

  public Long getExtractionLlmCallId() {
    return extractionLlmCallId;
  }

  public void setExtractionLlmCallId(Long extractionLlmCallId) {
    this.extractionLlmCallId = extractionLlmCallId;
  }

  public String getExtractionTraceId() {
    return extractionTraceId;
  }

  public void setExtractionTraceId(String extractionTraceId) {
    this.extractionTraceId = extractionTraceId;
  }

  public String getFactSummary() {
    return factSummary;
  }

  public void setFactSummary(String factSummary) {
    this.factSummary = factSummary;
  }

  public String getApprovedContent() {
    return approvedContent;
  }

  public void setApprovedContent(String approvedContent) {
    this.approvedContent = approvedContent;
  }

  public String getCategory() {
    return category;
  }

  public void setCategory(String category) {
    this.category = category;
  }

  public String getSuggestedScope() {
    return suggestedScope;
  }

  public void setSuggestedScope(String suggestedScope) {
    this.suggestedScope = suggestedScope;
  }

  public String getTargetScope() {
    return targetScope;
  }

  public void setTargetScope(String targetScope) {
    this.targetScope = targetScope;
  }

  public String getFactFingerprint() {
    return factFingerprint;
  }

  public void setFactFingerprint(String factFingerprint) {
    this.factFingerprint = factFingerprint;
  }

  public String getCorrelationId() {
    return correlationId;
  }

  public void setCorrelationId(String correlationId) {
    this.correlationId = correlationId;
  }

  public String getStatus() {
    return status;
  }

  public void setStatus(String status) {
    this.status = status;
  }

  public String getWriteStage() {
    return writeStage;
  }

  public void setWriteStage(String writeStage) {
    this.writeStage = writeStage;
  }

  public String getWrittenEntryId() {
    return writtenEntryId;
  }

  public void setWrittenEntryId(String writtenEntryId) {
    this.writtenEntryId = writtenEntryId;
  }

  public boolean isSensitiveFlagged() {
    return sensitiveFlagged;
  }

  public void setSensitiveFlagged(boolean sensitiveFlagged) {
    this.sensitiveFlagged = sensitiveFlagged;
  }

  public String getStatusReason() {
    return statusReason;
  }

  public void setStatusReason(String statusReason) {
    this.statusReason = statusReason;
  }

  public int getAttemptCount() {
    return attemptCount;
  }

  public void setAttemptCount(int attemptCount) {
    this.attemptCount = attemptCount;
  }

  public Instant getSuggestedExpiresAt() {
    return suggestedExpiresAt;
  }

  public void setSuggestedExpiresAt(Instant suggestedExpiresAt) {
    this.suggestedExpiresAt = suggestedExpiresAt;
  }

  public Instant getExpiresAt() {
    return expiresAt;
  }

  public void setExpiresAt(Instant expiresAt) {
    this.expiresAt = expiresAt;
  }

  public String getReviewedBy() {
    return reviewedBy;
  }

  public void setReviewedBy(String reviewedBy) {
    this.reviewedBy = reviewedBy;
  }

  public Instant getReviewedAt() {
    return reviewedAt;
  }

  public void setReviewedAt(Instant reviewedAt) {
    this.reviewedAt = reviewedAt;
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
