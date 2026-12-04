package com.sableos.core.run;

import java.time.Instant;

/** 运行的持久化视图。 */
public record RunRecord(
    String runId,
    String sessionId,
    String parentRunId,
    String profileName,
    String entryPoint,
    RunMode mode,
    String ownerPrincipalId,
    String traceId,
    RunStatus status,
    String terminalReason,
    String errorMessage,
    boolean partialOutputIncomplete,
    long lastSeq,
    Instant acceptedAt,
    Instant startedAt,
    Instant deadlineAt,
    Instant finishedAt,
    Instant updatedAt,
    String waitingRequestId,
    String suspendedStateJson) {

  /** 018 既有构造兼容：未进入交互等待时两个新列为 null。 */
  public RunRecord(
      String runId,
      String sessionId,
      String parentRunId,
      String profileName,
      String entryPoint,
      RunMode mode,
      String ownerPrincipalId,
      String traceId,
      RunStatus status,
      String terminalReason,
      String errorMessage,
      boolean partialOutputIncomplete,
      long lastSeq,
      Instant acceptedAt,
      Instant startedAt,
      Instant deadlineAt,
      Instant finishedAt,
      Instant updatedAt) {
    this(
        runId,
        sessionId,
        parentRunId,
        profileName,
        entryPoint,
        mode,
        ownerPrincipalId,
        traceId,
        status,
        terminalReason,
        errorMessage,
        partialOutputIncomplete,
        lastSeq,
        acceptedAt,
        startedAt,
        deadlineAt,
        finishedAt,
        updatedAt,
        null,
        null);
  }
}
