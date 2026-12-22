package com.sableos.core.knowledge;

/** 检索降级原因码。未降级时结果中的 reason 为 null。 */
public enum KnowledgeDegradeReason {
  EMBEDDING_NOT_CONFIGURED,
  EMBEDDING_UNAVAILABLE
}
