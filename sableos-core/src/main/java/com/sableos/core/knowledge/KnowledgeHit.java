package com.sableos.core.knowledge;

import java.util.Objects;

/** 融合后的单条命中；rank 字段保留双路可解释性。 */
public record KnowledgeHit(
    KnowledgeChunk chunk,
    double score,
    Integer keywordRank,
    Integer vectorRank,
    String explanation) {

  public KnowledgeHit {
    chunk = Objects.requireNonNull(chunk, "chunk");
    explanation = explanation == null ? "" : explanation;
  }

  public String citation() {
    return chunk.citation();
  }
}
