package com.sableos.core.artifact;

/** 清理批次状态（契约 §3）。 */
public enum CleanupRunStatus {

  /** 已受理，等待执行。 */
  QUEUED,

  /** 执行中。 */
  RUNNING,

  /** 全部合格项正常结算，无失败。 */
  COMPLETED,

  /** 有失败或中断，同时存在其他正常结算项。 */
  PARTIAL_FAILED,

  /** 全部项失败或批次被中断结算。 */
  FAILED;

  /** 是否已收敛。内部异步任务与 GET 查询都以此判断是否还要等待。 */
  public boolean isTerminal() {
    return this == COMPLETED || this == PARTIAL_FAILED || this == FAILED;
  }
}
