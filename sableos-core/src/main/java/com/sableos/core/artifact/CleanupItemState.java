package com.sableos.core.artifact;

/** 清理批次逐项状态（数据模型 §2.4）。 */
public enum CleanupItemState {

  /** 已入批次，尚未处理。 */
  PENDING,

  /** 已取得独占删除资格。 */
  CLAIMED,

  /** 已确认由本次调用删除。 */
  DELETED,

  /** 执行时已确认缺失，但无法归因于本次调用。 */
  ALREADY_ABSENT,

  /** 复核后保留（引用、延长、活跃运行或已过期）。 */
  RETAINED,

  /** 删除或身份核验失败，结果可查。 */
  FAILED
}
