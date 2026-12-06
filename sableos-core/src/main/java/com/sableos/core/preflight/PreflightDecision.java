package com.sableos.core.preflight;

/**
 * 一次试跑裁决。
 *
 * @param execution 裁决结果
 * @param reason 固定原因码或安全摘要；{@code REAL} 时可为 null
 */
public record PreflightDecision(PreflightExecution execution, String reason) {

  public PreflightDecision {
    execution = (execution == null) ? PreflightExecution.SKIPPED : execution;
  }

  /** 真实执行。 */
  public static PreflightDecision real() {
    return new PreflightDecision(PreflightExecution.REAL, null);
  }

  /** 模拟。 */
  public static PreflightDecision simulated(String reason) {
    return new PreflightDecision(PreflightExecution.SIMULATED, reason);
  }

  /** 跳过。 */
  public static PreflightDecision skipped(String reason) {
    return new PreflightDecision(PreflightExecution.SKIPPED, reason);
  }

  /** 拒绝。 */
  public static PreflightDecision denied(String reason) {
    return new PreflightDecision(PreflightExecution.DENIED, reason);
  }
}
