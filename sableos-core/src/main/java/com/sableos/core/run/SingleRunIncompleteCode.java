package com.sableos.core.run;

/**
 * 一条未完成原因的类型（056）。
 *
 * <p>取值刻意与 {@code terminalReason} 的既有字符串对齐（{@link #MAX_ITERATIONS} / {@link #REPEATED_FAILURE}），
 * 这样消费方既能按 {@code code} 精确匹配，也不会因为多一层映射而把 035 的停止原因读错。
 */
public enum SingleRunIncompleteCode {

  /** 撞满 {@code maxIterations} 被强制收尾（035 {@code RunStopReason.MAX_ITERATIONS}）。 */
  MAX_ITERATIONS,

  /** 同一只读工具、等价参数、同类失败连续出现达到阈值（035 {@code RunStopReason.REPEATED_FAILURE}）。 */
  REPEATED_FAILURE,

  /** 会话待办清单里仍有 {@code pending} / {@code in_progress} 的项（024 {@code session_todos}）。 */
  SESSION_TODO_INCOMPLETE,

  /** 未完成项超过输出上限，剩余条数未逐条列出（只作为附加提示，不单独改变 {@code completed}）。 */
  NOT_LISTED
}
