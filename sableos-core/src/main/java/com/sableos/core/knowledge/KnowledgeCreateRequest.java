package com.sableos.core.knowledge;

/** 创建知识库请求；id 可由调用方提供，留空时由实现生成。 */
public record KnowledgeCreateRequest(
    String id,
    String name,
    String description,
    String embeddingProvider,
    String embeddingModel,
    Integer embeddingDim,
    Integer chunkSize,
    Integer chunkOverlap) {}
