package com.sableos.core.knowledge;

/** 文档摄取状态。失败只影响该文档的索引，不删除已解析文本与历史代。 */
public enum KnowledgeDocumentStatus {
  PENDING,
  INDEXING,
  INDEXED,
  FAILED
}
