package com.sableos.core.run;

import com.sableos.core.cost.RunCostReport;
import java.time.Instant;

/**
 * {@code --output json} 的终态视图。
 *
 * <p>035 起在既有 12 字段之外追加第 13 个字段 {@code summary}（{@link RunSummary}）：已受理运行的五项计数，拒绝类结果为 {@code
 * null}。字段总数固定，缺失值显式输出 {@code null}。
 *
 * <p>055：追加 {@link RunCostReport cost} 组件，但**不进 {@code --output json} 的字段集合**——费用只由 CLI 在 {@code
 * --cost} 时写到 stderr，stdout 的 13 字段契约保持不变（{@code SingleRunOutputWriter} 不读该分量）。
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
 * @param terminalReason 035：运行终态原因。只用于 CLI 诊断与展示
 * @param summary 035：已受理运行的五项计数；前置拒绝或审计不可用时为 null
 * @param cost 055：费用估算报告；未开启开关、前置拒绝或审计不可用时为 null
 * @param outcome 056：v2 结果的停止原因与任务完成情况；旧格式由 writer 忽略，缺省构造为 null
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
    String terminalReason,
    RunSummary summary,
    RunCostReport cost,
    SingleRunOutcomeDetail outcome) {

  /** 033 既有构造兼容（无终态原因、无运行摘要）。 */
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
        status,
        null,
        null,
        SingleRunOutcomeResolver.fromStatusName(status, status, partialOutputIncomplete));
  }

  /**
   * 035 US1 阶段的 13 参兼容构造：只有终态原因、没有运行摘要。
   *
   * <p>US1 与 US2 各自扩展了这一个 record，合并时保留两条兼容路径，避免任何一侧的调用方被迫改动。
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
      Instant finishedAt,
      String terminalReason) {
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
        terminalReason,
        null,
        null,
        SingleRunOutcomeResolver.fromStatusName(status, terminalReason, partialOutputIncomplete));
  }

  /** 035 完整 14 参兼容构造：有终态原因与运行摘要、无费用报告。 */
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
      Instant finishedAt,
      String terminalReason,
      RunSummary summary) {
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
        terminalReason,
        summary,
        null,
        SingleRunOutcomeResolver.fromStatusName(status, terminalReason, partialOutputIncomplete));
  }

  /** 055 的完整 15 参兼容构造：有终态原因、运行摘要与费用报告，无 056 结果详情。 */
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
      Instant finishedAt,
      String terminalReason,
      RunSummary summary,
      RunCostReport cost) {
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
        terminalReason,
        summary,
        cost,
        SingleRunOutcomeResolver.fromStatusName(status, terminalReason, partialOutputIncomplete));
  }

  /** 前置校验拒绝视图（含 056 的 v2 结果详情：{@code REJECTED}、任务未检查）。 */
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
        "REJECTED",
        null,
        null,
        SingleRunOutcomeResolver.rejected());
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
        "FAILED",
        null,
        null,
        SingleRunOutcomeResolver.failed("FAILED", partialOutputIncomplete));
  }
}
