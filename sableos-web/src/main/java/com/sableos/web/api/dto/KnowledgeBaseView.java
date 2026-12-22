package com.sableos.web.api.dto;

import com.sableos.core.knowledge.KnowledgeBase;
import com.sableos.core.knowledge.KnowledgeDocument;
import com.sableos.core.knowledge.KnowledgeGeneration;
import java.time.Instant;
import java.util.List;

/** 管理台知识库摘要：元数据 + 容量 + 当前索引代状态。 */
public record KnowledgeBaseView(
    String id,
    String name,
    String description,
    String embeddingProvider,
    String embeddingModel,
    Integer embeddingDim,
    int chunkSize,
    int chunkOverlap,
    String activeGenerationId,
    String status,
    String createdAt,
    String updatedAt,
    int documentCount,
    long totalBytes,
    int chunkCount,
    String generationStatus,
    Long generationNo) {

  public static KnowledgeBaseView from(
      KnowledgeBase base, List<KnowledgeDocument> documents, KnowledgeGeneration generation) {
    long totalBytes = 0L;
    for (KnowledgeDocument document : documents) {
      totalBytes += document.sizeBytes();
    }
    return new KnowledgeBaseView(
        base.id(),
        base.name(),
        base.description(),
        base.embeddingProvider(),
        base.embeddingModel(),
        base.embeddingDim(),
        base.chunkSize(),
        base.chunkOverlap(),
        base.activeGenerationId(),
        base.status().name(),
        text(base.createdAt()),
        text(base.updatedAt()),
        documents.size(),
        totalBytes,
        generation == null ? 0 : generation.chunkCount(),
        generation == null ? null : generation.status().name(),
        generation == null ? null : generation.generationNo());
  }

  private static String text(Instant value) {
    return value == null ? null : value.toString();
  }
}
