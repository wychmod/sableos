package com.sableos.core.knowledge;

import java.time.Instant;
import java.util.Objects;

/** 双缓冲索引代记录。 */
public record KnowledgeGeneration(
    String id,
    String kbId,
    long generationNo,
    KnowledgeGenerationStatus status,
    Integer embeddingDim,
    int docCount,
    int chunkCount,
    String errorSummary,
    Instant createdAt,
    Instant activatedAt) {

  public KnowledgeGeneration {
    id = Objects.requireNonNull(id, "id");
    kbId = Objects.requireNonNull(kbId, "kbId");
    if (generationNo < 1) {
      throw new IllegalArgumentException("generationNo 必须 ≥ 1");
    }
    status = status == null ? KnowledgeGenerationStatus.BUILDING : status;
    docCount = Math.max(0, docCount);
    chunkCount = Math.max(0, chunkCount);
    createdAt = createdAt == null ? Instant.now() : createdAt;
  }

  public KnowledgeGeneration withStatus(
      KnowledgeGenerationStatus nextStatus,
      Integer nextEmbeddingDim,
      int nextDocCount,
      int nextChunkCount,
      String nextErrorSummary,
      Instant activated) {
    return new KnowledgeGeneration(
        id,
        kbId,
        generationNo,
        nextStatus,
        nextEmbeddingDim,
        nextDocCount,
        nextChunkCount,
        nextErrorSummary,
        createdAt,
        activated);
  }
}
