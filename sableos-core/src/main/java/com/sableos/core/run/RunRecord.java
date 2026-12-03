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
    Instant updatedAt) {}
