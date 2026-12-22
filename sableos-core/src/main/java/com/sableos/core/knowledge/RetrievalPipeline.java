package com.sableos.core.knowledge;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 纯 RRF 融合管线：关键词与向量两路并行召回，单路失败按原因码降级，绝不把 500 抛给调用方。
 *
 * <p>本类只依赖 core 契约，不 import 解析器、存储适配器或 Spring；后续长期记忆可复用同一实现。
 */
public final class RetrievalPipeline {

  private final RetrievalOptions options;

  public RetrievalPipeline(RetrievalOptions options) {
    this.options = options == null ? RetrievalOptions.defaults() : options;
  }

  @FunctionalInterface
  public interface KeywordRetriever {
    List<ChunkStore.KeywordMatch> search(String kbId, String query, int limit);
  }

  @FunctionalInterface
  public interface VectorRetriever {
    List<ChunkStore.VectorMatch> search(String kbId, EmbeddingVector query, int limit);
  }

  /** 执行检索；{@code embeddingProvider == null} 表示未配置向量，直接关键词降级。 */
  public KnowledgeSearchResult retrieve(
      KnowledgeSearchRequest request,
      String generationId,
      EmbeddingProvider embeddingProvider,
      KeywordRetriever keywordRetriever,
      VectorRetriever vectorRetriever) {
    long started = System.nanoTime();
    int limit = request.effectiveTopK(options.defaultTopK(), options.maxTopK());
    ExecutorService executor = newRetrievalExecutor();
    try {
      Future<List<ChunkStore.KeywordMatch>> keywordFuture =
          executor.submit(() -> keywordRetriever.search(request.kbId(), request.query(), limit));

      Future<List<ChunkStore.VectorMatch>> vectorFuture = null;
      if (embeddingProvider != null && vectorRetriever != null) {
        vectorFuture =
            executor.submit(
                () -> {
                  EmbeddingVector vector = embeddingProvider.embed(request.query());
                  if (vector == null) {
                    throw new KnowledgeException(
                        KnowledgeErrorCode.EMBEDDING_UNAVAILABLE, "嵌入服务返回空向量", true);
                  }
                  int expected = embeddingProvider.dimension();
                  if (expected > 0 && vector.dimension() != expected) {
                    throw new KnowledgeException(
                        KnowledgeErrorCode.EMBEDDING_DIMENSION_MISMATCH,
                        "查询向量维度 "
                            + vector.dimension()
                            + " 与配置维度 "
                            + expected
                            + " 不一致；需全量重建新 STAGING 代",
                        false);
                  }
                  return vectorRetriever.search(request.kbId(), vector, limit);
                });
      }

      List<ChunkStore.KeywordMatch> keywordMatches;
      try {
        keywordMatches = await(keywordFuture, options.backendTimeout());
      } catch (RuntimeException keywordFailure) {
        throw new KnowledgeException(
            KnowledgeErrorCode.SEARCH_FAILED,
            "关键词检索失败：" + safeMessage(keywordFailure),
            true,
            keywordFailure);
      }

      KnowledgeDegradeReason degradeReason = null;
      List<ChunkStore.VectorMatch> vectorMatches = List.of();
      if (vectorFuture == null) {
        degradeReason = KnowledgeDegradeReason.EMBEDDING_NOT_CONFIGURED;
      } else {
        try {
          vectorMatches = await(vectorFuture, options.embeddingTimeout());
        } catch (RuntimeException vectorFailure) {
          vectorFuture.cancel(true);
          degradeReason = KnowledgeDegradeReason.EMBEDDING_UNAVAILABLE;
        }
      }

      List<KnowledgeHit> hits = fuse(keywordMatches, vectorMatches);
      List<KnowledgeHit> top = hits.size() <= limit ? hits : List.copyOf(hits.subList(0, limit));
      long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
      if (degradeReason == null) {
        return new KnowledgeSearchResult(request.kbId(), generationId, false, null, top, elapsed);
      }
      return KnowledgeSearchResult.keywordOnly(
          request.kbId(), generationId, degradeReason, top, elapsed);
    } finally {
      // 超时路径只取消 Future 并立即 shutdownNow；绝不 close()/awaitTermination() 等待不响应中断的上游。
      executor.shutdownNow();
    }
  }

  private static <T> T await(Future<T> future, java.time.Duration timeout) {
    try {
      return future.get(Math.max(1L, timeout.toMillis()), TimeUnit.MILLISECONDS);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      future.cancel(true);
      throw new KnowledgeException(KnowledgeErrorCode.SEARCH_FAILED, "检索被中断", true, interrupted);
    } catch (TimeoutException timeoutFailure) {
      future.cancel(true);
      throw new KnowledgeException(
          KnowledgeErrorCode.EMBEDDING_UNAVAILABLE, "检索上游超时", true, timeoutFailure);
    } catch (ExecutionException executionFailure) {
      Throwable cause =
          executionFailure.getCause() == null ? executionFailure : executionFailure.getCause();
      if (cause instanceof KnowledgeException knowledgeException) {
        throw knowledgeException;
      }
      throw new KnowledgeException(
          KnowledgeErrorCode.EMBEDDING_UNAVAILABLE, "检索上游失败：" + safeMessage(cause), true, cause);
    }
  }

  /** Java 21 虚拟线程逐任务模型；P3C 规则针对固定线程池，无池参数可调。 */
  @SuppressWarnings("PMD.ThreadPoolCreationRule")
  private static ExecutorService newRetrievalExecutor() {
    return Executors.newVirtualThreadPerTaskExecutor();
  }

  private List<KnowledgeHit> fuse(
      List<ChunkStore.KeywordMatch> keywordMatches, List<ChunkStore.VectorMatch> vectorMatches) {
    Map<String, Fused> fused = new LinkedHashMap<>();
    for (int index = 0; index < keywordMatches.size(); index++) {
      ChunkStore.KeywordMatch match = keywordMatches.get(index);
      fused.computeIfAbsent(match.chunk().id(), ignored -> new Fused(match.chunk())).keywordRank =
          index + 1;
      Fused item = fused.get(match.chunk().id());
      item.keywordScore = match.rawScore();
    }
    for (int index = 0; index < vectorMatches.size(); index++) {
      ChunkStore.VectorMatch match = vectorMatches.get(index);
      fused.computeIfAbsent(match.chunk().id(), ignored -> new Fused(match.chunk())).vectorRank =
          index + 1;
      Fused item = fused.get(match.chunk().id());
      item.vectorScore = match.rawScore();
    }

    List<KnowledgeHit> hits = new ArrayList<>(fused.size());
    for (Fused item : fused.values()) {
      double score = 0.0d;
      if (item.keywordRank != null) {
        score += options.keywordWeight() / (options.rrfK() + item.keywordRank);
      }
      if (item.vectorRank != null) {
        score += options.vectorWeight() / (options.rrfK() + item.vectorRank);
      }
      hits.add(
          new KnowledgeHit(
              item.chunk, score, item.keywordRank, item.vectorRank, explanation(item, score)));
    }
    hits.sort(
        Comparator.comparingDouble(KnowledgeHit::score)
            .reversed()
            .thenComparing(hit -> hit.chunk().citation(), String.CASE_INSENSITIVE_ORDER));
    return List.copyOf(hits);
  }

  private String explanation(Fused item, double score) {
    StringBuilder out = new StringBuilder();
    if (item.keywordRank != null) {
      out.append("keywordRank=")
          .append(item.keywordRank)
          .append(",keywordScore=")
          .append(String.format(Locale.ROOT, "%.4f", item.keywordScore));
    }
    if (item.vectorRank != null) {
      if (out.length() > 0) {
        out.append(';');
      }
      out.append("vectorRank=")
          .append(item.vectorRank)
          .append(",cosine=")
          .append(String.format(Locale.ROOT, "%.4f", item.vectorScore));
    }
    if (out.length() > 0) {
      out.append(';');
    }
    out.append("rrfScore=").append(String.format(Locale.ROOT, "%.8f", score));
    return out.toString();
  }

  private static String safeMessage(Throwable error) {
    String message = error == null ? "unknown" : error.getMessage();
    return message == null || message.isBlank() ? "unknown" : message.replaceAll("[\r\n]", "_");
  }

  private static final class Fused {
    private final KnowledgeChunk chunk;
    private Integer keywordRank;
    private Integer vectorRank;
    private double keywordScore;
    private double vectorScore;

    private Fused(KnowledgeChunk chunk) {
      this.chunk = chunk;
    }
  }
}
