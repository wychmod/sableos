package com.sableos.web.api.dto;

import com.sableos.core.knowledge.KnowledgeCreateRequest;

/** 新建 / 更新知识库请求（063）。 */
public record KnowledgeBaseRequest(
    String id,
    String name,
    String description,
    String embeddingProvider,
    String embeddingModel,
    Integer embeddingDim,
    Integer chunkSize,
    Integer chunkOverlap) {

  public KnowledgeCreateRequest toCreateRequest(String pathId) {
    return new KnowledgeCreateRequest(
        id == null || id.isBlank() ? pathId : id.trim(),
        name,
        description,
        embeddingProvider,
        embeddingModel,
        embeddingDim,
        chunkSize,
        chunkOverlap);
  }
}
