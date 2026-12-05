package com.sableos.core.memory;

/**
 * 候选审核与提交状态机（027）。
 *
 * <p>{@code PENDING} / {@code REJECTED} / {@code EXPIRED} 三态对长期记忆后端的写入次数恒为 0；{@code WRITING} 与
 * {@code PENDING_RECONCILIATION} 是两阶段提交与对账的中间态。
 */
public enum CandidateStatus {
  /** 待审核（初始态，零后端写入）。 */
  PENDING,
  /** 已占锁、正在写后端。 */
  WRITING,
  /** 已确认写入（或去重复用 / 对账命中），终态。 */
  APPROVED,
  /** 管理员拒绝，终态，零后端写入。 */
  REJECTED,
  /** 已过期，终态，零后端写入。 */
  EXPIRED,
  /** 提交后回执丢失或重启后无法确认是否已落盘：严禁盲目追加。 */
  PENDING_RECONCILIATION;

  /** 是否为不再接受状态迁移的终态。 */
  public boolean isTerminal() {
    return this == APPROVED || this == REJECTED || this == EXPIRED;
  }
}
