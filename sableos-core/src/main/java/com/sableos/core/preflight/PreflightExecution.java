package com.sableos.core.preflight;

/** 试跑对一次工具调用的裁决结果。 */
public enum PreflightExecution {
  /** 真实执行（只读动作或确实开始的隔离测试投递）。 */
  REAL,
  /** 按策略模拟，零真实副作用。 */
  SIMULATED,
  /** 按策略跳过，零真实副作用。 */
  SKIPPED,
  /** 未获试跑准入，走既有拒绝路径。 */
  DENIED
}
