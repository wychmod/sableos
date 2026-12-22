package com.sableos.core.knowledge;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

/** 知识库门面（依赖倒置）：上层只依赖本接口，不依赖解析、存储或具体嵌入实现。 */
public interface KnowledgeBackend {

  KnowledgeBase create(KnowledgeCreateRequest request);

  Optional<KnowledgeBase> find(String kbId);

  List<KnowledgeBase> list();

  KnowledgeIngestResult ingest(String kbId, Path source);

  KnowledgeSearchResult search(KnowledgeSearchRequest request);

  List<KnowledgeGeneration> generations(String kbId);

  Optional<KnowledgeGeneration> activeGeneration(String kbId);

  /** 显式重试失败的索引代；旧 ACTIVE 代保持不变。 */
  void retryGeneration(String generationId);
}
