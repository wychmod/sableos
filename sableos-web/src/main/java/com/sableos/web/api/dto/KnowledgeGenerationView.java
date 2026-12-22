package com.sableos.web.api.dto;

import com.sableos.core.knowledge.KnowledgeGeneration;
import java.time.Instant;

/** 双缓冲索引代状态。 */
public record KnowledgeGenerationView(
    String id,
    String kbId,
    long generationNo,
    String status,
    Integer embeddingDim,
    int docCount,
    int chunkCount,
    String errorSummary,
    String createdAt,
    String activatedAt) {

  public static KnowledgeGenerationView from(KnowledgeGeneration generation) {
    return new KnowledgeGenerationView(
        generation.id(),
        generation.kbId(),
        generation.generationNo(),
        generation.status().name(),
        generation.embeddingDim(),
        generation.docCount(),
        generation.chunkCount(),
        generation.errorSummary(),
        text(generation.createdAt()),
        text(generation.activatedAt()));
  }

  private static String text(Instant value) {
    return value == null ? null : value.toString();
  }
}
