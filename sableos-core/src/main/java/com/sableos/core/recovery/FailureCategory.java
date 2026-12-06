package com.sableos.core.recovery;

/** 确定性模型故障分类（对应 llm_calls.failure_category）。 */
public enum FailureCategory {
  /** 上游临时限流（HTTP 429 非欠费配额耗尽、DashScope Throttling 等）。 */
  RATE_LIMIT,
  /** 上游拒绝输入过长（context_length_exceeded、413、DashScope 超长参数等）。 */
  CONTEXT_TOO_LONG,
  /** 上游输出因最大长度被截断（FinishReason.LENGTH 或流式工具参数截断）。 */
  OUTPUT_TRUNCATED,
  /** 不可恢复故障（401/403 鉴权权限、400 Schema 错误、404、欠费、5xx、网络断连、未知/含糊错误）。 */
  UNRECOVERABLE
}
