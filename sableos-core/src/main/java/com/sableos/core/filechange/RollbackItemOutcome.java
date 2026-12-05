package com.sableos.core.filechange;

/** 单条变更的回退结果（025）。 */
public enum RollbackItemOutcome {
  ROLLED_BACK,
  ALREADY_ROLLED_BACK,
  CONFLICT_PRESERVED,
  BLOCKED_BY_SANDBOX_OR_FS,
  SNAPSHOT_EXPIRED,
  /** 快照内容与写前版本哈希不一致（外部进程在版本读取与快照落盘之间改过文件）。 */
  SNAPSHOT_MISMATCH,
  SKIPPED_UNCONFIRMED,
  NOT_APPLICABLE,
  /** 目标记录本身是回退产生的（回退回退会撤销上一次恢复），与预览判定一致地拒绝。 */
  INELIGIBLE_ROLLBACK_ORIGINATED
}
