package com.sableos.core.knowledge;

import java.util.Objects;

/** 分块向量记录；维度显式保存，便于 fail-fast 与重建判定。 */
public record KnowledgeEmbedding(
    String chunkId, String kbId, String generationId, int embeddingDim, EmbeddingVector vector) {

  public KnowledgeEmbedding {
    chunkId = Objects.requireNonNull(chunkId, "chunkId");
    kbId = Objects.requireNonNull(kbId, "kbId");
    generationId = Objects.requireNonNull(generationId, "generationId");
    vector = Objects.requireNonNull(vector, "vector");
    if (embeddingDim != vector.dimension()) {
      throw new IllegalArgumentException(
          "embeddingDim(" + embeddingDim + ") 与向量维度(" + vector.dimension() + ") 不一致");
    }
  }
}
