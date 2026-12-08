package com.sableos.core.run;

/**
 * 一次运行「正常收尾」时的结构化停止原因（035 FR-001）。
 *
 * <p>018 起运行的终态原因写在 {@code runs.terminal_reason}，并随唯一 {@code RUN_TERMINAL} 事件下发。此前 {@code
 * RunCoordinator.complete()} 把它固定写成 {@code COMPLETED}，于是「模型自然答完」与「撞满 {@code
 * profile.settings().maxIterations()} 被强制收尾」在终态与事件里完全无法区分。
 *
 * <p><b>只覆盖正常收尾</b>：取消、超时、失败三条路径各自沿用既有取值（{@code USER_CANCELLED} / {@code DEADLINE_EXCEEDED} /
 * 失败原因码），本枚举不参与，也不得被它们复用（FR-003）。
 */
public enum RunStopReason {

  /** 模型不再请求工具调用，按该轮输出自然收尾；写入的终态原因保持既有字符串 {@code COMPLETED}。 */
  NATURAL("COMPLETED"),

  /** 转满 {@code maxIterations} 仍未收尾，被强制停止；写入独立的终态原因 {@code MAX_ITERATIONS}。 */
  MAX_ITERATIONS("MAX_ITERATIONS"),

  /**
   * 同一个只读工具、等价参数、同一种失败连续出现并达到阈值，被提前停止（035 FR-009 ~ FR-012）。
   *
   * <p>仍是 {@code COMPLETED} 终态（模型路径正常收敛，没有异常），但原因必须可辨识；触发停止的工具调用 ID 与脱敏后的失败摘要随终态记录的 {@code
   * errorMessage} 一起回查（FR-010），不塞进 {@code terminal_reason} —— 该列是 {@code VARCHAR(64)}，放不下调用 ID 与摘要。
   */
  REPEATED_FAILURE("REPEATED_FAILURE");

  private final String terminalReason;

  RunStopReason(String terminalReason) {
    this.terminalReason = terminalReason;
  }

  /**
   * 写入 {@code runs.terminal_reason} 的稳定字符串。
   *
   * @return {@code COMPLETED}（自然收尾，与 018 既有取值一致）、{@code MAX_ITERATIONS} 或 {@code REPEATED_FAILURE}
   */
  public String terminalReason() {
    return terminalReason;
  }

  /** 该原因下终态记录的 {@code errorMessage} 是否携带诊断明细（目前只有 {@link #REPEATED_FAILURE}）。 */
  public boolean carriesDetail() {
    return this == REPEATED_FAILURE;
  }
}
