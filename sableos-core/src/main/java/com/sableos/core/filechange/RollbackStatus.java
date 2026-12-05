package com.sableos.core.filechange;

/** 变更记录的回退状态（025）。 */
public enum RollbackStatus {
  ACTIVE,
  ROLLED_BACK,
  ROLLBACK_CONFLICT,
  ROLLBACK_BLOCKED,
  SNAPSHOT_EXPIRED,
  NOT_APPLICABLE;

  /** 是否仍可尝试回退（冲突与阻断在条件恢复后可重试）。 */
  public boolean isRetryable() {
    return this == ACTIVE || this == ROLLBACK_CONFLICT || this == ROLLBACK_BLOCKED;
  }
}
