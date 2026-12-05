package com.sableos.core.filechange;

/** 单文件写前快照体积超限后的处置（025）。 */
public enum OversizedSnapshotBehavior {

  /** 跳过快照，该变更标记为不可回退（{@code NOT_APPLICABLE}），写入照常进行。 */
  SKIP_SNAPSHOT_NON_ROLLBACKABLE,

  /** 直接拒绝本次写入。 */
  REJECT_WRITE
}
