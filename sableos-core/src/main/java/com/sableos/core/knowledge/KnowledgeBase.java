package com.sableos.core.knowledge;

import java.time.Instant;
import java.util.Objects;

/** 知识库元数据与当前生效代指针。 */
public record KnowledgeBase(
    String id,
    String name,
    String description,
    String embeddingProvider,
    String embeddingModel,
    Integer embeddingDim,
    int chunkSize,
    int chunkOverlap,
    String activeGenerationId,
    KnowledgeBaseStatus status,
    Instant createdAt,
    Instant updatedAt) {

  public KnowledgeBase {
    id = requireText(id, "id");
    name = requireText(name, "name");
    chunkSize = chunkSize <= 0 ? 800 : chunkSize;
    chunkOverlap = Math.max(0, Math.min(chunkOverlap, chunkSize - 1));
    status = status == null ? KnowledgeBaseStatus.READY : status;
    createdAt = createdAt == null ? Instant.now() : createdAt;
    updatedAt = updatedAt == null ? createdAt : updatedAt;
  }

  public KnowledgeBase withActiveGeneration(String generationId, Instant now) {
    return new KnowledgeBase(
        id,
        name,
        description,
        embeddingProvider,
        embeddingModel,
        embeddingDim,
        chunkSize,
        chunkOverlap,
        generationId,
        status,
        createdAt,
        now);
  }

  private static String requireText(String value, String field) {
    String normalized = Objects.requireNonNull(value, field + " 不能为空").trim();
    if (normalized.isEmpty()) {
      throw new IllegalArgumentException(field + " 不能为空");
    }
    return normalized;
  }
}
