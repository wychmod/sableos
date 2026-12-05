package com.sableos.core.delegation;

import com.sableos.core.run.RunRecord;
import com.sableos.core.run.RunStatus;
import com.sableos.core.run.RunStore;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/** 测试用内存运行存储（含 022 等待迁移）。 */
public final class MemoryRunStore implements RunStore {

  private final ConcurrentMap<String, RunRecord> records = new ConcurrentHashMap<>();

  @Override
  public void insert(RunRecord record) {
    records.put(record.runId(), record);
  }

  @Override
  public Optional<RunRecord> findById(String runId) {
    return Optional.ofNullable(records.get(runId));
  }

  @Override
  public boolean markRunning(String runId, Instant startedAt) {
    RunRecord current = records.get(runId);
    if (current == null || current.status() != RunStatus.ACCEPTED) {
      return false;
    }
    records.put(runId, withStatus(current, RunStatus.RUNNING, startedAt, null, null));
    return true;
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
    RunRecord current = records.get(runId);
    if (current == null || current.status().isTerminal()) {
      return false;
    }
    records.put(
        runId,
        new RunRecord(
            current.runId(),
            current.sessionId(),
            current.parentRunId(),
            current.profileName(),
            current.entryPoint(),
            current.mode(),
            current.ownerPrincipalId(),
            current.traceId(),
            terminalStatus,
            terminalReason,
            errorMessage,
            partialOutputIncomplete,
            lastSeq,
            current.acceptedAt(),
            current.startedAt(),
            current.deadlineAt(),
            finishedAt,
            finishedAt,
            current.waitingRequestId(),
            current.suspendedStateJson()));
    return true;
  }

  @Override
  public void noteProgress(String runId, long lastSeq, boolean partialOutputIncomplete) {
    // 测试无需水位
  }

  @Override
  public int reconcileOrphanedRuns(Instant now, String terminalReason, String errorMessage) {
    return 0;
  }

  @Override
  public boolean markWaiting(
      String runId,
      String waitingRequestId,
      String suspendedStateJson,
      long lastSeq,
      Instant updatedAt) {
    RunRecord current = records.get(runId);
    if (current == null || current.status() != RunStatus.RUNNING) {
      return false;
    }
    records.put(
        runId,
        new RunRecord(
            current.runId(),
            current.sessionId(),
            current.parentRunId(),
            current.profileName(),
            current.entryPoint(),
            current.mode(),
            current.ownerPrincipalId(),
            current.traceId(),
            RunStatus.WAITING_INPUT,
            current.terminalReason(),
            current.errorMessage(),
            current.partialOutputIncomplete(),
            lastSeq,
            current.acceptedAt(),
            current.startedAt(),
            Instant.MAX,
            null,
            updatedAt,
            waitingRequestId,
            suspendedStateJson));
    return true;
  }

  @Override
  public boolean resumeFromWaiting(
      String runId,
      String expectedWaitingRequestId,
      Instant newSegmentDeadlineAt,
      Instant updatedAt) {
    RunRecord current = records.get(runId);
    if (current == null
        || current.status() != RunStatus.WAITING_INPUT
        || !expectedWaitingRequestId.equals(current.waitingRequestId())) {
      return false;
    }
    records.put(
        runId,
        new RunRecord(
            current.runId(),
            current.sessionId(),
            current.parentRunId(),
            current.profileName(),
            current.entryPoint(),
            current.mode(),
            current.ownerPrincipalId(),
            current.traceId(),
            RunStatus.RUNNING,
            current.terminalReason(),
            current.errorMessage(),
            current.partialOutputIncomplete(),
            current.lastSeq(),
            current.acceptedAt(),
            current.startedAt(),
            newSegmentDeadlineAt,
            null,
            updatedAt,
            null,
            null));
    return true;
  }

  @Override
  public Optional<RunRecord> findWaitingBySessionId(String sessionId) {
    return records.values().stream()
        .filter(record -> record.sessionId().equals(sessionId))
        .filter(record -> record.status() == RunStatus.WAITING_INPUT)
        .findFirst();
  }

  @Override
  public List<RunRecord> findAllWaiting() {
    return records.values().stream()
        .filter(record -> record.status() == RunStatus.WAITING_INPUT)
        .toList();
  }

  private static RunRecord withStatus(
      RunRecord current, RunStatus status, Instant startedAt, Instant finishedAt, String reason) {
    return new RunRecord(
        current.runId(),
        current.sessionId(),
        current.parentRunId(),
        current.profileName(),
        current.entryPoint(),
        current.mode(),
        current.ownerPrincipalId(),
        current.traceId(),
        status,
        reason,
        current.errorMessage(),
        current.partialOutputIncomplete(),
        current.lastSeq(),
        current.acceptedAt(),
        startedAt == null ? current.startedAt() : startedAt,
        current.deadlineAt(),
        finishedAt,
        current.updatedAt(),
        current.waitingRequestId(),
        current.suspendedStateJson());
  }
}
