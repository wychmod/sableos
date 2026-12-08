package com.sableos.core.run;

import java.time.Instant;

/**
 * {@code --output json} 的固定 12 字段终态视图。
 *
 * @param status COMPLETED / FAILED / TIMED_OUT / CANCELLED / REJECTED
 * @param exitCode 进程退出码
 * @param agent 目标 Agent 名
 * @param runId 运行标识；REJECTED 为 null
 * @param sessionId 会话标识；REJECTED 为 null
 * @param traceId 链路标识；REJECTED 为 null
 * @param reply 完成态最终答复；其他状态为 null
 * @param error 非完成态公开错误；完成为 null
 * @param usage 已受理运行的三态用量；REJECTED 为 null
 * @param durationMs 端到端耗时（毫秒）
 * @param partialOutputIncomplete 非完成态且曾产生 TEXT_DELTA 时为 true
 * @param finishedAt 终态时间
 * @param terminalReason 035：运行终态原因。只用于 CLI 诊断与展示，<b>不进 {@code --output json} 的 12 字段契约</b>
 */
public record SingleRunOutput(
    String status,
    int exitCode,
    String agent,
    String runId,
    String sessionId,
    String traceId,
    String reply,
    SingleRunError error,
    SingleRunUsage usage,
    long durationMs,
    boolean partialOutputIncomplete,
    Instant finishedAt,
    String terminalReason) {

  /**
   * 035 之前的 12 参兼容构造：终态原因按 {@code status} 推导，保证既有调用方与测试无需改动。
   *
   * @param status 运行终态名
   * @param exitCode 进程退出码
   * @param agent 目标 Agent 名
   * @param runId 运行标识
   * @param sessionId 会话标识
   * @param traceId 链路标识
   * @param reply 完成态答复
   * @param error 非完成态公开错误
   * @param usage 三态用量
   * @param durationMs 端到端耗时
   * @param partialOutputIncomplete 输出是否不完整
   * @param finishedAt 终态时间
   */
  public SingleRunOutput(
      String status,
      int exitCode,
      String agent,
      String runId,
      String sessionId,
      String traceId,
      String reply,
      SingleRunError error,
      SingleRunUsage usage,
      long durationMs,
      boolean partialOutputIncomplete,
      Instant finishedAt) {
    this(
        status,
        exitCode,
        agent,
        runId,
        sessionId,
        traceId,
        reply,
        error,
        usage,
        durationMs,
        partialOutputIncomplete,
        finishedAt,
        status);
  }

  /** 前置校验拒绝视图。 */
  public static SingleRunOutput rejected(String agent, SingleRunError error, Instant finishedAt) {
    return new SingleRunOutput(
        "REJECTED",
        SingleRunExitCode.INPUT_ERROR.code(),
        agent,
        null,
        null,
        null,
        null,
        error,
        null,
        0L,
        false,
        finishedAt,
        "REJECTED");
  }

  /**
   * 受理后执行失败视图：与 {@link SingleRunExitCode#FAILED} 对齐，尽量保留已获知的运行标识。
   *
   * <p>与 {@link #rejected} 的区别是退出码恒为 {@code 1} 且允许非空 {@code runId} / {@code sessionId} / {@code
   * traceId}；仅用于已越过前置校验的运行期失败。
   */
  public static SingleRunOutput failed(
      String agent,
      String runId,
      String sessionId,
      String traceId,
      SingleRunError error,
      long durationMs,
      boolean partialOutputIncomplete,
      Instant finishedAt) {
    return new SingleRunOutput(
        "FAILED",
        SingleRunExitCode.FAILED.code(),
        agent,
        runId,
        sessionId,
        traceId,
        null,
        error,
        null,
        Math.max(0L, durationMs),
        partialOutputIncomplete,
        finishedAt,
        "FAILED");
  }
}
