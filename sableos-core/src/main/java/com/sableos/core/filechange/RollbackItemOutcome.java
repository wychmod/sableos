package com.sableos.core.filechange;

/** 单条变更的回退结果（025）。 */
public enum RollbackItemOutcome {
  ROLLED_BACK,
  ALREADY_ROLLED_BACK,
  CONFLICT_PRESERVED,
  BLOCKED_BY_SANDBOX_OR_FS,
  SNAPSHOT_EXPIRED,
  SKIPPED_UNCONFIRMED,
  NOT_APPLICABLE
}
