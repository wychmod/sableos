package com.sableos.core.run;

/** 一次运行的状态。终态只有完成、失败、超时和取消。 */
public enum RunStatus {
  ACCEPTED,
  RUNNING,
  WAITING_INPUT,
  COMPLETED,
  FAILED,
  TIMED_OUT,
  CANCELLED;

  /** 是否已经收敛，不能再迁移。 */
  public boolean isTerminal() {
    return this == COMPLETED || this == FAILED || this == TIMED_OUT || this == CANCELLED;
  }
}
