package com.sableos.core.knowledge;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** 知识库持久化端口：实现负责方言差异、FTS/tsvector 与单事务切代。 */
public interface ChunkStore {

  KnowledgeBase createKnowledgeBase(KnowledgeBase knowledgeBase);

  KnowledgeBase updateKnowledgeBase(KnowledgeBase knowledgeBase);

  /** 仅更新名称、描述、分块参数与状态，不触碰 embedding 配置或 ACTIVE 代指针。 */
  KnowledgeBase updateKnowledgeBaseMetadata(KnowledgeBase knowledgeBase);

  /** 按字段条件回滚元数据；已并发改走的字段保持现值，且永不触碰 embedding 或 ACTIVE 代指针。 */
  boolean restoreMetadataIfUnchanged(
      String kbId, KnowledgeBase applied, KnowledgeBase previous, Instant updatedAt);

  /** 单次条件更新 embedding 三列；ACTIVE 代指针、名称与描述保持不变。 */
  boolean compareAndSetEmbedding(
      String kbId,
      EmbeddingConfiguration expected,
      EmbeddingConfiguration updated,
      Instant updatedAt);

  Optional<KnowledgeBase> findKnowledgeBase(String kbId);

  Optional<KnowledgeBase> findKnowledgeBaseByName(String name);

  List<KnowledgeBase> listKnowledgeBases();

  Optional<KnowledgeDocument> findDocumentBySha256(String kbId, String sha256);

  Optional<KnowledgeDocument> findDocument(String kbId, String documentId);

  List<KnowledgeDocument> listDocuments(String kbId);

  KnowledgeDocument saveDocument(KnowledgeDocument document);

  KnowledgeDocument updateDocumentStatus(
      String documentId, KnowledgeDocumentStatus status, String errorSummary);

  /** 仅删除文档清单行；按代隔离的历史分块保留给审计，ACTIVE 新代已剔除该文档。 */
  default void deleteDocument(String kbId, String documentId) {
    throw new UnsupportedOperationException("当前存储不支持删除文档");
  }

  KnowledgeGeneration createGeneration(String kbId, Integer embeddingDim);

  Optional<KnowledgeGeneration> findGeneration(String generationId);

  List<KnowledgeGeneration> listGenerations(String kbId);

  Optional<KnowledgeGeneration> activeGeneration(String kbId);

  void saveChunks(List<KnowledgeChunk> chunks);

  List<KnowledgeChunk> listChunks(String generationId);

  void saveEmbedding(KnowledgeEmbedding embedding);

  void deleteEmbeddingsForGeneration(String generationId);

  void markGenerationReady(String generationId, int docCount, int chunkCount, Integer embeddingDim);

  void markGenerationFailed(String generationId, String errorSummary);

  /**
   * 单事务：旧 ACTIVE 置 RETIRED、目标 READY 置 ACTIVE、知识库指针按 expected 做 CAS 切换。
   *
   * <p>{@code expectedActiveGenerationId} 必须等于调用方构建快照时看到的 ACTIVE 代；为 {@code null} 时要求知识库当前没有 ACTIVE
   * 代。 指针已被其他写入推进时拒绝激活，避免旧快照覆盖新代。
   */
  void activateGeneration(String kbId, String generationId, String expectedActiveGenerationId);

  /** 级联删除该知识库的文档、分块、向量、索引代与元数据。 */
  default void deleteKnowledgeBase(String kbId) {
    throw new UnsupportedOperationException("当前存储不支持删除知识库");
  }

  List<KeywordMatch> keywordSearch(String kbId, String query, int limit);

  List<VectorMatch> vectorSearch(String kbId, EmbeddingVector query, int limit);

  /** 一代内已声明/已观察到的向量维度；无向量返回空。 */
  Optional<Integer> embeddingDimension(String generationId);

  /** 关键词后端命中（未融合）；rawScore 为 BM25/ts_rank 或等价分值。 */
  record KeywordMatch(KnowledgeChunk chunk, double rawScore) {
    public KeywordMatch {
      if (chunk == null) {
        throw new IllegalArgumentException("chunk 不能为空");
      }
    }
  }

  /** 向量后端命中（未融合）；rawScore 为余弦相似度。 */
  record VectorMatch(KnowledgeChunk chunk, double rawScore) {
    public VectorMatch {
      if (chunk == null) {
        throw new IllegalArgumentException("chunk 不能为空");
      }
    }
  }

  /** 知识库 embedding provider/model/dimension 三元组。 */
  record EmbeddingConfiguration(String provider, String model, Integer dimension) {}
}
