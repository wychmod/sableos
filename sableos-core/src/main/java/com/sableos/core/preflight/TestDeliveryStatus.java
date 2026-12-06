package com.sableos.core.preflight;

/**
 * 试跑测试接收器的投递状态（data-model 状态机）。
 *
 * <p>{@code NOT_REQUESTED → SIMULATED / FAILED} 为未发送的终态；{@code NOT_REQUESTED → IN_PROGRESS →
 * DELIVERED / FAILED / UNKNOWN} 为实际发送路径。只有 {@link #IN_PROGRESS} 可以补写最终结果；同一个 runId 不重发。
 */
public enum TestDeliveryStatus {
  /** 尚未出现测试投递意图。 */
  NOT_REQUESTED,
  /** 没有发生发送，按模拟结果收敛。 */
  SIMULATED,
  /** 已取得唯一发送槽位、正在执行。 */
  IN_PROGRESS,
  /** 测试接收器明确确认收到。 */
  DELIVERED,
  /** 明确失败，未送达。 */
  FAILED,
  /** 请求可能已发出但无法确认远端是否接收。 */
  UNKNOWN;

  /** 是否已收敛，不再迁移。 */
  public boolean isTerminal() {
    return this == SIMULATED || this == DELIVERED || this == FAILED || this == UNKNOWN;
  }

  /** 是否已取得发送槽位（含在途与已收敛）。 */
  public boolean isRequested() {
    return this != NOT_REQUESTED;
  }
}
