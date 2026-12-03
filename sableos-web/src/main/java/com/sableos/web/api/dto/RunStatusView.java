package com.sableos.web.api.dto;

/** 运行状态。terminal 为真表示已经收敛。 */
public record RunStatusView(
    String runId,
    String sessionId,
    String parentRunId,
    String profileName,
    String entryPoint,
    String traceId,
    String status,
    boolean terminal,
    String terminalReason,
    String errorMessage,
    boolean partialOutputIncomplete,
    long lastSeq,
    String acceptedAt,
    String startedAt,
    String deadlineAt,
    String finishedAt,
    String waitingRequestId,
    long activeElapsedMs) {

  /** 018 既有构造兼容。 */
  public RunStatusView(
      String runId,
      String sessionId,
      String parentRunId,
      String profileName,
      String entryPoint,
      String traceId,
      String status,
      boolean terminal,
      String terminalReason,
      String errorMessage,
      boolean partialOutputIncomplete,
      long lastSeq,
      String acceptedAt,
      String startedAt,
      String deadlineAt,
      String finishedAt) {
    this(
        runId,
        sessionId,
        parentRunId,
        profileName,
        entryPoint,
        traceId,
        status,
        terminal,
        terminalReason,
        errorMessage,
        partialOutputIncomplete,
        lastSeq,
        acceptedAt,
        startedAt,
        deadlineAt,
        finishedAt,
        null,
        0L);
  }
}
