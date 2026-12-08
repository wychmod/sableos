package com.sableos.core.run;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * 035 测试用运行存储：只实现协调器真正用到的那几条，保持「整行覆盖」语义与真实 JPA 适配器一致。
 *
 * <p>{@link #transitionToTerminal} 与真实实现同样以「当前行已是终态则拒绝」作为条件更新的语义， 这样 035 的「终态只写一次」断言才不是靠桩的行为放水。
 */
final class RunStoreStub implements RunStore {

  private final Map<String, RunRecord> rows = new LinkedHashMap<>();

  @Override
  public void insert(RunRecord record) {
    rows.put(record.runId(), record);
  }

  @Override
  public Optional<RunRecord> findById(String runId) {
    return Optional.ofNullable(rows.get(runId));
  }

  @Override
  public boolean markRunning(String runId, Instant startedAt) {
    RunRecord current = rows.get(runId);
    if (current == null || current.status() != RunStatus.ACCEPTED) {
      return false;
    }
    rows.put(
        runId,
        copy(
            current,
            RunStatus.RUNNING,
            current.terminalReason(),
            current.errorMessage(),
            current.partialOutputIncomplete(),
            startedAt,
            current.finishedAt()));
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
    RunRecord current = rows.get(runId);
    if (current == null || current.status().isTerminal()) {
      return false;
    }
    rows.put(
        runId,
        copy(
            current,
            terminalStatus,
            terminalReason,
            errorMessage,
            partialOutputIncomplete,
            current.startedAt(),
            finishedAt));
    return true;
  }

  @Override
  public void noteProgress(String runId, long lastSeq, boolean partialOutputIncomplete) {
    RunRecord current = rows.get(runId);
    if (current == null || current.status().isTerminal()) {
      return;
    }
    rows.put(
        runId,
        copy(
            current,
            current.status(),
            current.terminalReason(),
            current.errorMessage(),
            partialOutputIncomplete,
            current.startedAt(),
            current.finishedAt()));
  }

  @Override
  public int reconcileOrphanedRuns(Instant now, String terminalReason, String errorMessage) {
    return 0;
  }

  private static RunRecord copy(
      RunRecord source,
      RunStatus status,
      String terminalReason,
      String errorMessage,
      boolean partial,
      Instant startedAt,
      Instant finishedAt) {
    return new RunRecord(
        source.runId(),
        source.sessionId(),
        source.parentRunId(),
        source.profileName(),
        source.entryPoint(),
        source.mode(),
        source.ownerPrincipalId(),
        source.traceId(),
        status,
        terminalReason,
        errorMessage,
        partial,
        source.lastSeq(),
        source.acceptedAt(),
        startedAt,
        source.deadlineAt(),
        finishedAt,
        source.updatedAt());
  }
}
