package com.sableos.core.provider;

/** 跨协议归一化的模型终止原因（020 审计落库；032 故障恢复复用）。 */
public enum FinishReason {
  STOP,
  TOOL_CALLS,
  LENGTH,
  CONTENT_FILTER,
  ERROR,
  UNKNOWN
}
