package com.sableos.storage.prompt;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import java.time.Instant;

/**
 * session_summaries 表的 JPA 映射（列语义见 specs/019-context-budget/data-model.md §3.2）。
 *
 * <p>表结构唯一权威是 Flyway 双轨 V9。{@code (session_id, summary_version)} 联合唯一；同一会话任意时刻至多一条 {@code ACTIVE}（由
 * {@code JpaSessionSummaryStore.saveActive} 在同一事务内维护）。
 */
@Entity
@Table(name = "session_summaries")
public class SessionSummaryEntity {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "session_id", nullable = false)
  private String sessionId;

  @Column(name = "summary_version", nullable = false)
  private int summaryVersion;

  @Column(name = "history_version", nullable = false)
  private long historyVersion;

  @Column(name = "covered_until_index", nullable = false)
  private int coveredUntilIndex;

  @Column(name = "covered_digest", nullable = false)
  private String coveredDigest;

  @Column(name = "summary_text")
  private String summaryText;

  @Column(name = "summary_tokens", nullable = false)
  private int summaryTokens;

  @Column(name = "status", nullable = false)
  private String status;

  @Column(name = "run_id")
  private String runId;

  @Column(name = "llm_call_id")
  private Long llmCallId;

  @Column(name = "error_message")
  private String errorMessage;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  @Column(name = "updated_at", nullable = false)
  private Instant updatedAt;

  /** JPA 要求的无参构造。 */
  protected SessionSummaryEntity() {}

  @PrePersist
  void fillTimestamps() {
    Instant now = Instant.now();
    if (createdAt == null) {
      createdAt = now;
    }
    updatedAt = now;
  }

  @PreUpdate
  void touch() {
    updatedAt = Instant.now();
  }

  public Long getId() {
    return id;
  }

  public String getSessionId() {
    return sessionId;
  }

  public void setSessionId(String sessionId) {
    this.sessionId = sessionId;
  }

  public int getSummaryVersion() {
    return summaryVersion;
  }

  public void setSummaryVersion(int summaryVersion) {
    this.summaryVersion = summaryVersion;
  }

  public long getHistoryVersion() {
    return historyVersion;
  }

  public void setHistoryVersion(long historyVersion) {
    this.historyVersion = historyVersion;
  }

  public int getCoveredUntilIndex() {
    return coveredUntilIndex;
  }

  public void setCoveredUntilIndex(int coveredUntilIndex) {
    this.coveredUntilIndex = coveredUntilIndex;
  }

  public String getCoveredDigest() {
    return coveredDigest;
  }

  public void setCoveredDigest(String coveredDigest) {
    this.coveredDigest = coveredDigest;
  }

  public String getSummaryText() {
    return summaryText;
  }

  public void setSummaryText(String summaryText) {
    this.summaryText = summaryText;
  }

  public int getSummaryTokens() {
    return summaryTokens;
  }

  public void setSummaryTokens(int summaryTokens) {
    this.summaryTokens = summaryTokens;
  }

  public String getStatus() {
    return status;
  }

  public void setStatus(String status) {
    this.status = status;
  }

  public String getRunId() {
    return runId;
  }

  public void setRunId(String runId) {
    this.runId = runId;
  }

  public Long getLlmCallId() {
    return llmCallId;
  }

  public void setLlmCallId(Long llmCallId) {
    this.llmCallId = llmCallId;
  }

  public String getErrorMessage() {
    return errorMessage;
  }

  public void setErrorMessage(String errorMessage) {
    this.errorMessage = errorMessage;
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
