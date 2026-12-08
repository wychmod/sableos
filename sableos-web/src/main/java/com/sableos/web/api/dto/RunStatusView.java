package com.sableos.web.api.dto;

/**
 * 运行状态。terminal 为真表示已经收敛。
 *
 * <p>035 起附带 {@link RunSummaryView 运行摘要}（{@code summary}），与原有的审计明细接口 {@code GET
 * /api/v1/runs/{runId}/audit} 同属一个查询入口组，不新增第二个查询端点。
 */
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
    long activeElapsedMs,
    RunSummaryView summary) {

  /** 018 既有构造兼容（无摘要），保留给未接摘要的调用方与测试。 */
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
        0L,
        null);
  }

  /** 022 既有构造兼容（有等待请求与活跃时长、无摘要）。 */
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
      String finishedAt,
      String waitingRequestId,
      long activeElapsedMs) {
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
        waitingRequestId,
        activeElapsedMs,
        null);
  }
}
