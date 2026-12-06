package com.sableos.core.hook;

/** Hook 的执行方式（对齐 030 试跑报告统计）。 */
public enum HookExecutionMode {
  /** 真实执行。 */
  REAL,
  /** 试跑模式下模拟，未产生真实外部副作用。 */
  SIMULATED,
  /** 被策略或条件跳过。 */
  SKIPPED
}
