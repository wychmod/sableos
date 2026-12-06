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
    Instant finishedAt) {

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
        finishedAt);
  }
}
