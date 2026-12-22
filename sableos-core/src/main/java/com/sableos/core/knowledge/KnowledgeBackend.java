package com.sableos.core.knowledge;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

/** 知识库门面（依赖倒置）：上层只依赖本接口，不依赖解析、存储或具体嵌入实现。 */
public interface KnowledgeBackend {

  KnowledgeBase create(KnowledgeCreateRequest request);

  /** 更新知识库元数据；实现必须保留文档与索引代。 */
  default KnowledgeBase update(String kbId, KnowledgeCreateRequest request) {
    throw new UnsupportedOperationException("当前知识库后端不支持更新");
  }

  Optional<KnowledgeBase> find(String kbId);

  List<KnowledgeBase> list();

  KnowledgeIngestResult ingest(String kbId, Path source);

  /** 管理台上传：按原始文件名与字节摄取，安全校验与路径导入共用同一套规则。 */
  default KnowledgeIngestResult ingestBytes(String kbId, String fileName, byte[] content) {
    throw new UnsupportedOperationException("当前知识库后端不支持字节上传");
  }

  default List<KnowledgeDocument> documents(String kbId) {
    throw new UnsupportedOperationException("当前知识库后端不支持文档列表");
  }

  /** 删除文档并原子切换到不含该文档的新索引代。 */
  default KnowledgeGeneration deleteDocument(String kbId, String documentId) {
    throw new UnsupportedOperationException("当前知识库后端不支持删除文档");
  }

  KnowledgeSearchResult search(KnowledgeSearchRequest request);

  List<KnowledgeGeneration> generations(String kbId);

  Optional<KnowledgeGeneration> activeGeneration(String kbId);

  /** 以当前 ACTIVE 代的文本分块触发新一代异步构建。 */
  default KnowledgeGeneration rebuild(String kbId) {
    throw new UnsupportedOperationException("当前知识库后端不支持重建");
  }

  /** 等待指定索引代异步构建收口；返回最新持久化状态。 */
  default KnowledgeGeneration awaitGeneration(String generationId) {
    throw new UnsupportedOperationException("当前知识库后端不支持等待索引代");
  }

  /** 显式重试失败的索引代；旧 ACTIVE 代保持不变。 */
  void retryGeneration(String generationId);

  /** 删除知识库及其五张知识库表数据；调用方必须先做 Agent 绑定保护。 */
  default void delete(String kbId) {
    throw new UnsupportedOperationException("当前知识库后端不支持删除");
  }
}
