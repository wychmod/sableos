package com.sableos.core.memory;

/** 两阶段写入细分阶段（027）：精确区分「提交前失败（可安全重试）」与「提交后失联（必进对账）」。 */
public enum CandidateWriteStage {
  /** 尚未发起任何写入意图。 */
  NONE,
  /** 已占锁但尚未向后端发出请求。 */
  PRE_SUBMIT,
  /** 请求已发出（或即将发出），结果未知。 */
  SUBMITTING,
  /** 收到后端回执，写入确认。 */
  CONFIRMED,
  /** 命中同指纹有效事实，跳过追加直接复用既有条目。 */
  DEDUPLICATED,
  /** 提交前确证未写入，回退待重试。 */
  FAILED_RETRYABLE,
  /** 提交后失联或回执丢失，结果未知。 */
  AMBIGUOUS,
  /** 经探针核验后端证据后收敛。 */
  RECONCILED
}
