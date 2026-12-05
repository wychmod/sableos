package com.sableos.core.task;

/**
 * 共享任务状态（024）。终态不可逆：进入 {@link #COMPLETED} 或 {@link #CANCELLED} 后任何流转都必须被拒绝。
 *
 * <p>本枚举只表达「状态机形状」，不含前置依赖满足度与角色校验——那两层由 {@code TeamTaskService} 负责。
 */
public enum TeamTaskStatus {
  /** 已创建、尚未领取。 */
  PENDING,
  /** 已被认领但尚未开始执行。 */
  CLAIMED,
  /** 执行中（进入本状态要求全部前置依赖已 {@link #COMPLETED}）。 */
  IN_PROGRESS,
  /** 手工声明阻塞，必须带阻塞原因。 */
  BLOCKED,
  /** 已完成。 */
  COMPLETED,
  /** 已取消。 */
  CANCELLED;

  /** 是否已终结。 */
  public boolean isTerminal() {
    return this == COMPLETED || this == CANCELLED;
  }

  /** 是否允许从当前状态流转到 {@code target}（不含前置依赖与角色校验）。 */
  public boolean canTransitionTo(TeamTaskStatus target) {
    if (target == null || this.isTerminal()) {
      return false;
    }
    if (this == target) {
      return true;
    }
    switch (this) {
      case PENDING:
        return target == CLAIMED
            || target == IN_PROGRESS
            || target == BLOCKED
            || target == CANCELLED;
      case CLAIMED:
        return target == PENDING
            || target == IN_PROGRESS
            || target == BLOCKED
            || target == CANCELLED;
      case IN_PROGRESS:
        return target == BLOCKED || target == COMPLETED || target == CANCELLED;
      case BLOCKED:
        return target == PENDING
            || target == CLAIMED
            || target == IN_PROGRESS
            || target == CANCELLED;
      case COMPLETED:
      case CANCELLED:
        return false;
      default:
        return false;
    }
  }
}
