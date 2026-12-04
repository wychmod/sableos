package com.sableos.core.interaction;

/** 已批准动作的执行阶段，用于崩溃重启后的对账。 */
public enum ExecutionPhase {
  NONE,
  PRE_EXEC,
  DISPATCHING,
  COMPLETED,
  RECONCILED,
  RECONCILED_UNKNOWN
}
