package com.sableos.core.delegation;

/** 工单状态。单终态不变量：进入终态后任何迁移都必须被条件 CAS 拒绝。 */
public enum WorkOrderStatus {
  CREATED,
  RUNNING,
  WAITING_INPUT,
  COMPLETED,
  FAILED,
  TIMED_OUT,
  CANCELLED;

  /** 是否已终结。 */
  public boolean isTerminal() {
    return this == COMPLETED || this == FAILED || this == TIMED_OUT || this == CANCELLED;
  }
}
