package com.sableos.boot.knowledge;

import com.sableos.core.knowledge.RetrievalOptions;
import com.sableos.knowledge.KnowledgePipelineOptions;
import java.nio.file.Path;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** 知识库摄取、检索与异步构建边界（{@code sableos.knowledge.*}）。 */
@ConfigurationProperties(prefix = "sableos.knowledge")
public record KnowledgeProperties(
    @DefaultValue("") String importRoot,
    @DefaultValue("20971520") long maxFileBytes,
    @DefaultValue("true") boolean validateBindingsOnStartup,
    @DefaultValue("5") int defaultTopK,
    @DefaultValue("20") int maxTopK,
    @DefaultValue("60") int rrfK,
    @DefaultValue("1.0") double keywordWeight,
    @DefaultValue("1.0") double vectorWeight,
    @DefaultValue("10s") Duration embeddingTimeout,
    @DefaultValue("15s") Duration backendTimeout,
    @DefaultValue("4") int embeddingConcurrency,
    @DefaultValue("256") int maxPendingChunks,
    @DefaultValue("5m") Duration buildWaitTimeout,
    @DefaultValue("800") int defaultChunkSize,
    @DefaultValue("120") int defaultChunkOverlap) {

  private static final long MAX_FILE_BYTES = 20L * 1024L * 1024L;
  private static final int MAX_TOP_K = 20;
  private static final double ZERO_WEIGHT = 0.0d;

  public KnowledgeProperties {
    importRoot = importRoot == null ? "" : importRoot.trim();
    if (maxFileBytes < 1 || maxFileBytes > MAX_FILE_BYTES) {
      throw new IllegalArgumentException(
          "sableos.knowledge.max-file-bytes 必须在 [1, " + MAX_FILE_BYTES + "] 内");
    }
    if (defaultTopK < 1 || maxTopK < 1 || defaultTopK > maxTopK || maxTopK > MAX_TOP_K) {
      throw new IllegalArgumentException(
          "sableos.knowledge Top-K 必须满足 1 ≤ default ≤ max ≤ " + MAX_TOP_K);
    }
    if (rrfK < 1) {
      throw new IllegalArgumentException("sableos.knowledge.rrf-k 必须 ≥ 1");
    }
    if (keywordWeight < ZERO_WEIGHT
        || vectorWeight < ZERO_WEIGHT
        || keywordWeight + vectorWeight <= ZERO_WEIGHT) {
      throw new IllegalArgumentException("sableos.knowledge 两路权重必须非负且不能同时为 0");
    }
    if (embeddingTimeout == null || embeddingTimeout.isZero() || embeddingTimeout.isNegative()) {
      throw new IllegalArgumentException("sableos.knowledge.embedding-timeout 必须为正时长");
    }
    if (backendTimeout == null || backendTimeout.isZero() || backendTimeout.isNegative()) {
      throw new IllegalArgumentException("sableos.knowledge.backend-timeout 必须为正时长");
    }
    if (embeddingConcurrency < 1 || maxPendingChunks < 1) {
      throw new IllegalArgumentException("sableos.knowledge 向量化并发与待处理上限必须 ≥ 1");
    }
    if (defaultChunkSize < 1
        || defaultChunkOverlap < 0
        || defaultChunkOverlap >= defaultChunkSize) {
      throw new IllegalArgumentException("sableos.knowledge 分块大小必须为正且 overlap < size");
    }
  }

  public Path resolveImportRoot(String workspaceRoot) {
    return importRoot.isBlank()
        ? Path.of(workspaceRoot, "knowledge", "imports").toAbsolutePath().normalize()
        : Path.of(importRoot).toAbsolutePath().normalize();
  }

  public RetrievalOptions retrievalOptions() {
    return new RetrievalOptions(
        defaultTopK, maxTopK, rrfK, keywordWeight, vectorWeight, embeddingTimeout, backendTimeout);
  }

  public KnowledgePipelineOptions pipelineOptions() {
    return new KnowledgePipelineOptions(embeddingConcurrency, maxPendingChunks, buildWaitTimeout);
  }
}
