package com.sableos.storage;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import java.time.Instant;
import org.springframework.data.domain.Persistable;

/** runs 表映射。主键由运行时生成，不是自增。 */
@Entity
@Table(name = "runs")
public class RunEntity implements Persistable<String> {

  @Transient private boolean insertPending;

  @Id
  @Column(name = "run_id", nullable = false, length = 64)
  private String runId;

  @Column(name = "session_id", nullable = false)
  private String sessionId;

  @Column(name = "parent_run_id")
  private String parentRunId;

  @Column(name = "profile_name", nullable = false)
  private String profileName;

  @Column(name = "entry_point", nullable = false, length = 32)
  private String entryPoint;

  @Column(name = "mode", nullable = false, length = 16)
  private String mode;

  @Column(name = "owner_principal_id")
  private String ownerPrincipalId;

  @Column(name = "trace_id")
  private String traceId;

  @Column(name = "status", nullable = false, length = 24)
  private String status;

  @Column(name = "terminal_reason")
  private String terminalReason;

  @Column(name = "error_message")
  private String errorMessage;

  @Column(name = "partial_output_incomplete", nullable = false)
  private boolean partialOutputIncomplete;

  @Column(name = "last_seq", nullable = false)
  private long lastSeq;

  @Column(name = "accepted_at", nullable = false)
  private Instant acceptedAt;

  @Column(name = "started_at")
  private Instant startedAt;

  @Column(name = "deadline_at", nullable = false)
  private Instant deadlineAt;

  @Column(name = "finished_at")
  private Instant finishedAt;

  @Column(name = "updated_at", nullable = false)
  private Instant updatedAt;

  @Column(name = "waiting_request_id", length = 128)
  private String waitingRequestId;

  @Column(name = "suspended_state_json")
  private String suspendedStateJson;

  protected RunEntity() {}

  public void insertAsNew() {
    this.insertPending = true;
  }

  @Override
  public String getId() {
    return runId;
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

  public String getParentRunId() {
    return parentRunId;
  }

  public void setParentRunId(String parentRunId) {
    this.parentRunId = parentRunId;
  }

  public String getProfileName() {
    return profileName;
  }

  public void setProfileName(String profileName) {
    this.profileName = profileName;
  }

  public String getEntryPoint() {
    return entryPoint;
  }

  public void setEntryPoint(String entryPoint) {
    this.entryPoint = entryPoint;
  }

  public String getMode() {
    return mode;
  }

  public void setMode(String mode) {
    this.mode = mode;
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

  public String getStatus() {
    return status;
  }

  public void setStatus(String status) {
    this.status = status;
  }

  public String getTerminalReason() {
    return terminalReason;
  }

  public void setTerminalReason(String terminalReason) {
    this.terminalReason = terminalReason;
  }

  public String getErrorMessage() {
    return errorMessage;
  }

  public void setErrorMessage(String errorMessage) {
    this.errorMessage = errorMessage;
  }

  public boolean isPartialOutputIncomplete() {
    return partialOutputIncomplete;
  }

  public void setPartialOutputIncomplete(boolean partialOutputIncomplete) {
    this.partialOutputIncomplete = partialOutputIncomplete;
  }

  public long getLastSeq() {
    return lastSeq;
  }

  public void setLastSeq(long lastSeq) {
    this.lastSeq = lastSeq;
  }

  public Instant getAcceptedAt() {
    return acceptedAt;
  }

  public void setAcceptedAt(Instant acceptedAt) {
    this.acceptedAt = acceptedAt;
  }

  public Instant getStartedAt() {
    return startedAt;
  }

  public void setStartedAt(Instant startedAt) {
    this.startedAt = startedAt;
  }

  public Instant getDeadlineAt() {
    return deadlineAt;
  }

  public void setDeadlineAt(Instant deadlineAt) {
    this.deadlineAt = deadlineAt;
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

  public String getWaitingRequestId() {
    return waitingRequestId;
  }

  public void setWaitingRequestId(String waitingRequestId) {
    this.waitingRequestId = waitingRequestId;
  }

  public String getSuspendedStateJson() {
    return suspendedStateJson;
  }

  public void setSuspendedStateJson(String suspendedStateJson) {
    this.suspendedStateJson = suspendedStateJson;
  }
}
