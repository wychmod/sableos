package com.sableos.core.hook;

/** 单条 Hook 的执行结果摘要（供引擎聚合与测试断言）。 */
public record HookExecutionResult(
    Long executionId,
    String hookId,
    String hookName,
    HookPoint hookPoint,
    String eventId,
    int executionOrder,
    HookDecision decision,
    HookExecutionStatus status,
    HookExecutionMode executionMode,
    String reason,
    long durationMs,
    boolean deduplicated) {

  /** 是否是一次明确的「允许继续」。 */
  public boolean isAllow() {
    return status == HookExecutionStatus.SUCCEEDED && decision == HookDecision.ALLOW;
  }
}
