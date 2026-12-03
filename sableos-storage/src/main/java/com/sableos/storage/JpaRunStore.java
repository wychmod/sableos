package com.sableos.storage;

import com.sableos.core.run.RunMode;
import com.sableos.core.run.RunRecord;
import com.sableos.core.run.RunStatus;
import com.sableos.core.run.RunStore;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** {@link RunStore} 的 JPA 实现。 */
public class JpaRunStore implements RunStore {

  private static final String RESTART_REASON = "RESTART_INTERRUPTED";

  private final RunRepository repository;

  public JpaRunStore(RunRepository repository) {
    this.repository = repository;
  }

  @Override
  public void insert(RunRecord record) {
    RunEntity entity = new RunEntity();
    entity.setRunId(record.runId());
    entity.setSessionId(record.sessionId());
    entity.setParentRunId(record.parentRunId());
    entity.setProfileName(record.profileName());
    entity.setEntryPoint(record.entryPoint());
    entity.setMode(record.mode() == null ? RunMode.NORMAL.name() : record.mode().name());
    entity.setOwnerPrincipalId(record.ownerPrincipalId());
    entity.setTraceId(record.traceId());
    entity.setStatus(record.status().name());
    entity.setTerminalReason(record.terminalReason());
    entity.setErrorMessage(record.errorMessage());
    entity.setPartialOutputIncomplete(record.partialOutputIncomplete());
    entity.setLastSeq(record.lastSeq());
    entity.setAcceptedAt(record.acceptedAt());
    entity.setStartedAt(record.startedAt());
    entity.setDeadlineAt(record.deadlineAt());
    entity.setFinishedAt(record.finishedAt());
    entity.setUpdatedAt(record.updatedAt());
    entity.setWaitingRequestId(record.waitingRequestId());
    entity.setSuspendedStateJson(record.suspendedStateJson());
    entity.insertAsNew();
    repository.save(entity);
  }

  @Override
  public Optional<RunRecord> findById(String runId) {
    return repository.findById(runId).map(JpaRunStore::toRecord);
  }

  @Override
  public boolean markRunning(String runId, Instant startedAt) {
    return repository.markRunning(runId, startedAt) == 1;
  }

  @Override
  public boolean transitionToTerminal(
      String runId,
      RunStatus terminalStatus,
      String terminalReason,
      String errorMessage,
      boolean partialOutputIncomplete,
      long lastSeq,
      Instant finishedAt) {
    return repository.transitionToTerminal(
            runId,
            terminalStatus.name(),
            terminalReason,
            errorMessage,
            partialOutputIncomplete,
            lastSeq,
            finishedAt)
        == 1;
  }

  @Override
  public void noteProgress(String runId, long lastSeq, boolean partialOutputIncomplete) {
    repository.noteProgress(runId, lastSeq, Instant.now(), partialOutputIncomplete);
  }

  @Override
  public int reconcileOrphanedRuns(Instant now, String terminalReason, String errorMessage) {
    String reason = terminalReason == null ? RESTART_REASON : terminalReason;
    List<RunEntity> rows = repository.findByStatusIn(List.of("ACCEPTED", "RUNNING"));
    for (RunEntity row : rows) {
      row.setPartialOutputIncomplete(row.getLastSeq() > 1);
      row.setStatus(RunStatus.FAILED.name());
      row.setTerminalReason(reason);
      row.setErrorMessage(errorMessage);
      row.setFinishedAt(now);
      row.setUpdatedAt(now);
    }
    if (!rows.isEmpty()) {
      repository.saveAll(rows);
    }
    return rows.size();
  }

  @Override
  public boolean markWaiting(
      String runId,
      String waitingRequestId,
      String suspendedStateJson,
      long lastSeq,
      Instant updatedAt) {
    return repository.markWaiting(runId, waitingRequestId, suspendedStateJson, lastSeq, updatedAt)
        == 1;
  }

  @Override
  public boolean resumeFromWaiting(
      String runId,
      String expectedWaitingRequestId,
      Instant newSegmentDeadlineAt,
      Instant updatedAt) {
    return repository.resumeFromWaiting(
            runId, expectedWaitingRequestId, newSegmentDeadlineAt, updatedAt)
        == 1;
  }

  @Override
  public Optional<RunRecord> findWaitingBySessionId(String sessionId) {
    return repository.findBySessionIdAndStatus(sessionId, RunStatus.WAITING_INPUT.name()).stream()
        .findFirst()
        .map(JpaRunStore::toRecord);
  }

  @Override
  public List<RunRecord> findAllWaiting() {
    return repository.findByStatus(RunStatus.WAITING_INPUT.name()).stream()
        .map(JpaRunStore::toRecord)
        .toList();
  }

  static RunRecord toRecord(RunEntity entity) {
    return new RunRecord(
        entity.getRunId(),
        entity.getSessionId(),
        entity.getParentRunId(),
        entity.getProfileName(),
        entity.getEntryPoint(),
        mode(entity.getMode()),
        entity.getOwnerPrincipalId(),
        entity.getTraceId(),
        status(entity.getStatus()),
        entity.getTerminalReason(),
        entity.getErrorMessage(),
        entity.isPartialOutputIncomplete(),
        entity.getLastSeq(),
        entity.getAcceptedAt(),
        entity.getStartedAt(),
        entity.getDeadlineAt(),
        entity.getFinishedAt(),
        entity.getUpdatedAt(),
        entity.getWaitingRequestId(),
        entity.getSuspendedStateJson());
  }

  private static RunMode mode(String value) {
    if (value == null || value.isBlank()) {
      return RunMode.NORMAL;
    }
    return RunMode.valueOf(value);
  }

  private static RunStatus status(String value) {
    return RunStatus.valueOf(value);
  }
}
