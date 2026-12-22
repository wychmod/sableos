package com.sableos.core.knowledge;

/** 检索请求；topK 留空时由实现按默认值归一，绝不把 null 传进存储层。 */
public record KnowledgeSearchRequest(String kbId, String query, Integer topK) {

  public KnowledgeSearchRequest {
    if (kbId == null || kbId.isBlank()) {
      throw new KnowledgeException(KnowledgeErrorCode.INVALID_KNOWLEDGE_BASE_ID, "知识库 ID 不能为空");
    }
    if (query == null || query.isBlank()) {
      throw new KnowledgeException(KnowledgeErrorCode.INVALID_REQUEST, "检索问题不能为空");
    }
    kbId = kbId.trim();
    query = query.trim();
  }

  /** 按默认值与硬上限归一 topK。 */
  public int effectiveTopK(int defaultTopK, int maxTopK) {
    if (topK == null || topK <= 0) {
      return Math.max(1, Math.min(defaultTopK, maxTopK));
    }
    return Math.max(1, Math.min(topK, maxTopK));
  }
}
