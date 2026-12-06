package com.sableos.core.hook;

/** 单条 Hook 执行的状态（data-model §3.1）。 */
public enum HookExecutionStatus {
  /** 占坑成功、动作尚未收尾的中间态。 */
  RUNNING,
  /** 正常执行完成；{@code PRE_TOOL} 下等价于显式 ALLOW。 */
  SUCCEEDED,
  /** 前置规则显式拒绝。 */
  DENIED,
  /** 处理器异常、渠道缺失或并发配额耗尽。 */
  FAILED,
  /** 超出单条规则限时被中断。 */
  TIMEOUT,
  /** 前置处理器返回 null 或无法识别的决定。 */
  INVALID_DECISION,
  /** 外发目标未通过沙箱白名单。 */
  SANDBOX_DENIED,
  /** 试跑模式下按策略模拟外发。 */
  SIMULATED,
  /** 试跑跳过或条件不触发。 */
  SKIPPED
}
