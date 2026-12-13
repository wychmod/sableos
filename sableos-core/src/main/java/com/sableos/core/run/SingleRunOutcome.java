package com.sableos.core.run;

/**
 * 一次单次运行的「结果分类」（056）。
 *
 * <p>这是一个<b>派生态</b>，不是持久化的运行状态：由既有 {@link RunStatus} 与 {@code runs.terminal_reason} 推导， 不新增状态机分支、不改
 * {@code RunCoordinator}。同一份事实只在这里解释一次，避免 cli / web / 脚本各写一套 if-else。
 *
 * <p>推导口径（{@link #from(RunStatus, String)}）：
 *
 * <pre>
 *   COMPLETED + COMPLETED        -> COMPLETED
 *   COMPLETED + MAX_ITERATIONS   -> PARTIAL
 *   COMPLETED + REPEATED_FAILURE -> PARTIAL
 *   CANCELLED / TIMED_OUT / FAILED -> 同名
 * </pre>
 *
 * <p><b>不引入 {@code STOPPED}</b>：当前没有「用户显式停止但运行继续」的状态机支撑，造一个只能与 {@link RunStatus} 对不上。 取消走 {@link
 * #CANCELLED}（{@code USER_CANCELLED}），超时走 {@link #TIMED_OUT}（{@code DEADLINE_EXCEEDED}）。
 *
 * <p>{@link #REJECTED} 不是 {@link RunStatus} 的取值，只由 {@link SingleRunOutput#status()} 等于 {@code
 * REJECTED} 的前置拒绝视图派生（033 既有语义、退出码 2）；放进本枚举是为了让 v2 的 {@code outcome} 对象对任何终态视图都恰好存在一份。
 */
public enum SingleRunOutcome {

  /** 模型自然答完，终态原因 {@code COMPLETED}。 */
  COMPLETED("COMPLETED"),

  /** 运行正常收尾但任务可能没做完：撞满轮数或连续重复失败被提前停止。 */
  PARTIAL("COMPLETED"),

  /** 用户取消。 */
  CANCELLED("USER_CANCELLED"),

  /** 超过受理时限。 */
  TIMED_OUT("DEADLINE_EXCEEDED"),

  /** 执行失败。 */
  FAILED("FAILED"),

  /** 受理前的前置拒绝（退出码 2）；不是运行状态。 */
  REJECTED("REJECTED");

  private final String defaultStopReason;

  SingleRunOutcome(String defaultStopReason) {
    this.defaultStopReason = defaultStopReason;
  }

  /**
   * 该结果在 {@code terminalReason} 缺失时使用的停止原因。
   *
   * <p>{@link #COMPLETED} 与 {@link #PARTIAL} 的默认值只用于「老运行行没有 terminalReason」的降级；有值时永远以原始值为准。
   */
  public String defaultStopReason() {
    return defaultStopReason;
  }

  /**
   * 由运行状态与终态原因推导结果分类。
   *
   * @param status 运行终态；null 或非终态（ACCEPTED / RUNNING / WAITING_INPUT）按 {@link #FAILED}
   * @param terminalReason {@code runs.terminal_reason}；{@code COMPLETED} 状态下为 null 时按自然收尾处理
   * @return 派生的结果分类
   */
  public static SingleRunOutcome from(RunStatus status, String terminalReason) {
    if (status == null) {
      return FAILED;
    }
    return switch (status) {
      case COMPLETED -> isPartialReason(terminalReason) ? PARTIAL : COMPLETED;
      case CANCELLED -> CANCELLED;
      case TIMED_OUT -> TIMED_OUT;
      case FAILED -> FAILED;
        // 非终态不该出现在已收敛的视图里；按失败处理，不伪造「进行中」。
      default -> FAILED;
    };
  }

  /** 是否属于「运行收尾了但任务可能没做完」。 */
  private static boolean isPartialReason(String terminalReason) {
    return RunStopReason.MAX_ITERATIONS.terminalReason().equals(terminalReason)
        || RunStopReason.REPEATED_FAILURE.terminalReason().equals(terminalReason);
  }
}
