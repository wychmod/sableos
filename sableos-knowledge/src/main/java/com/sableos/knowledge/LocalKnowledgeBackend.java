package com.sableos.knowledge;

import com.sableos.core.knowledge.ChunkStore;
import com.sableos.core.knowledge.EmbeddingProvider;
import com.sableos.core.knowledge.KnowledgeBackend;
import com.sableos.core.knowledge.KnowledgeBase;
import com.sableos.core.knowledge.KnowledgeBaseStatus;
import com.sableos.core.knowledge.KnowledgeCreateRequest;
import com.sableos.core.knowledge.KnowledgeDocument;
import com.sableos.core.knowledge.KnowledgeErrorCode;
import com.sableos.core.knowledge.KnowledgeException;
import com.sableos.core.knowledge.KnowledgeGeneration;
import com.sableos.core.knowledge.KnowledgeGenerationStatus;
import com.sableos.core.knowledge.KnowledgeIds;
import com.sableos.core.knowledge.KnowledgeIngestResult;
import com.sableos.core.knowledge.KnowledgeSearchRequest;
import com.sableos.core.knowledge.KnowledgeSearchResult;
import com.sableos.core.knowledge.RetrievalOptions;
import com.sableos.core.knowledge.RetrievalPipeline;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** 单机知识库门面：元数据落 {@link ChunkStore}，摄取只经两段式管线，检索只读当前 ACTIVE 代。 */
public final class LocalKnowledgeBackend implements KnowledgeBackend {

  private final ChunkStore store;
  private final TwoStageIndexPipeline pipeline;
  private final EmbeddingProviderRegistry embeddings;
  private final RetrievalPipeline retrieval;
  private final int defaultChunkSize;
  private final int defaultChunkOverlap;

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：ChunkStore 是 Boot 注入的共享协作者，本类只调用其方法、不返回该字段，也不修改其内部状态。"
              + "撤销条件：新增返回 store 的访问器或在本类替换 store 引用。")
  public LocalKnowledgeBackend(
      ChunkStore store,
      TwoStageIndexPipeline pipeline,
      EmbeddingProviderRegistry embeddings,
      RetrievalOptions retrievalOptions,
      int defaultChunkSize,
      int defaultChunkOverlap) {
    this.store = store;
    this.pipeline = pipeline;
    this.embeddings = embeddings;
    this.retrieval = new RetrievalPipeline(retrievalOptions);
    this.defaultChunkSize = defaultChunkSize <= 0 ? 800 : defaultChunkSize;
    this.defaultChunkOverlap =
        Math.max(0, Math.min(defaultChunkOverlap, this.defaultChunkSize - 1));
  }

  @Override
  public KnowledgeBase create(KnowledgeCreateRequest request) {
    if (request == null || request.name() == null || request.name().isBlank()) {
      throw new KnowledgeException(KnowledgeErrorCode.INVALID_REQUEST, "知识库名称不能为空");
    }
    String name = request.name().trim();
    if (store.findKnowledgeBaseByName(name).isPresent()) {
      throw new KnowledgeException(
          KnowledgeErrorCode.KNOWLEDGE_BASE_NAME_CONFLICT, "知识库名称已存在：" + name);
    }
    Optional<EmbeddingProvider> provider = configuredProvider(request);
    Instant now = Instant.now();
    KnowledgeBase value =
        new KnowledgeBase(
            request.id() == null || request.id().isBlank()
                ? KnowledgeIds.newKnowledgeBaseId()
                : request.id().trim(),
            name,
            request.description(),
            firstNonBlank(
                request.embeddingProvider(), provider.map(EmbeddingProvider::name).orElse(null)),
            firstNonBlank(
                request.embeddingModel(), provider.map(EmbeddingProvider::model).orElse(null)),
            positiveOrNull(request.embeddingDim()) != null
                ? request.embeddingDim()
                : provider.map(EmbeddingProvider::dimension).filter(dim -> dim > 0).orElse(null),
            request.chunkSize() == null ? defaultChunkSize : request.chunkSize(),
            request.chunkOverlap() == null ? defaultChunkOverlap : request.chunkOverlap(),
            null,
            KnowledgeBaseStatus.READY,
            now,
            now);
    return store.createKnowledgeBase(value);
  }

  @Override
  public KnowledgeBase update(String kbId, KnowledgeCreateRequest request) {
    return pipeline.withMutationLock(kbId, () -> updateLocked(kbId, request));
  }

  private KnowledgeBase updateLocked(String kbId, KnowledgeCreateRequest request) {
    KnowledgeBase current = requireBase(kbId);
    if (request == null) {
      throw new KnowledgeException(KnowledgeErrorCode.INVALID_REQUEST, "请求体不能为空");
    }
    String name =
        request.name() == null || request.name().isBlank() ? current.name() : request.name().trim();
    store
        .findKnowledgeBaseByName(name)
        .filter(existing -> !existing.id().equals(kbId))
        .ifPresent(
            conflict -> {
              throw new KnowledgeException(
                  KnowledgeErrorCode.KNOWLEDGE_BASE_NAME_CONFLICT, "知识库名称已存在：" + name);
            });
    explicitProvider(request);
    String embeddingProvider =
        request.embeddingProvider() == null || request.embeddingProvider().isBlank()
            ? current.embeddingProvider()
            : request.embeddingProvider().trim();
    String embeddingModel =
        request.embeddingModel() == null || request.embeddingModel().isBlank()
            ? current.embeddingModel()
            : request.embeddingModel().trim();
    Integer embeddingDim =
        positiveOrNull(request.embeddingDim()) == null
            ? current.embeddingDim()
            : request.embeddingDim();
    KnowledgeBase updated =
        new KnowledgeBase(
            current.id(),
            name,
            request.description() == null ? current.description() : request.description(),
            embeddingProvider,
            embeddingModel,
            embeddingDim,
            request.chunkSize() == null ? current.chunkSize() : request.chunkSize(),
            request.chunkOverlap() == null ? current.chunkOverlap() : request.chunkOverlap(),
            current.activeGenerationId(),
            current.status(),
            current.createdAt(),
            Instant.now());
    boolean embeddingChanged =
        !Objects.equals(current.embeddingProvider(), updated.embeddingProvider())
            || !Objects.equals(current.embeddingModel(), updated.embeddingModel())
            || !Objects.equals(current.embeddingDim(), updated.embeddingDim());
    store.updateKnowledgeBaseMetadata(updated);
    try {
      if (embeddingChanged) {
        applyEmbeddingChange(kbId, current, updated);
      }
      return requireBase(kbId);
    } catch (RuntimeException failure) {
      restoreMetadata(kbId, current, updated, failure);
      throw failure;
    }
  }

  private void restoreMetadata(
      String kbId, KnowledgeBase previous, KnowledgeBase applied, RuntimeException failure) {
    try {
      store.restoreMetadataIfUnchanged(kbId, applied, previous, Instant.now());
    } catch (RuntimeException restoreFailure) {
      failure.addSuppressed(restoreFailure);
    }
  }

  private void applyEmbeddingChange(String kbId, KnowledgeBase current, KnowledgeBase updated) {
    ChunkStore.EmbeddingConfiguration expected = embeddingConfiguration(current);
    ChunkStore.EmbeddingConfiguration requested = embeddingConfiguration(updated);
    if (store.activeGeneration(kbId).isEmpty()) {
      applyEmbeddingOrThrow(kbId, expected, requested);
      return;
    }

    boolean embeddingApplied = false;
    try {
      KnowledgeGeneration finished =
          pipeline.rebuildWithinMutationLock(
              kbId, updated.embeddingProvider(), updated.embeddingDim());
      if (finished.status() != KnowledgeGenerationStatus.ACTIVE) {
        throw new KnowledgeException(
            KnowledgeErrorCode.INDEX_BUILD_FAILED, "embedding 配置更新后的重建未完成", true);
      }
      embeddingApplied = store.compareAndSetEmbedding(kbId, expected, requested, Instant.now());
      if (!embeddingApplied) {
        throw new KnowledgeException(
            KnowledgeErrorCode.INDEX_BUILD_FAILED, "embedding 配置已被并发修改，请重试", true);
      }
    } catch (RuntimeException failure) {
      if (embeddingApplied) {
        try {
          store.compareAndSetEmbedding(kbId, requested, expected, Instant.now());
        } catch (RuntimeException restoreFailure) {
          failure.addSuppressed(restoreFailure);
        }
      }
      throw failure;
    }
  }

  private void applyEmbeddingOrThrow(
      String kbId,
      ChunkStore.EmbeddingConfiguration expected,
      ChunkStore.EmbeddingConfiguration requested) {
    if (!store.compareAndSetEmbedding(kbId, expected, requested, Instant.now())) {
      throw new KnowledgeException(
          KnowledgeErrorCode.INDEX_BUILD_FAILED, "embedding 配置已被并发修改，请重试", true);
    }
  }

  private static ChunkStore.EmbeddingConfiguration embeddingConfiguration(KnowledgeBase base) {
    return new ChunkStore.EmbeddingConfiguration(
        base.embeddingProvider(), base.embeddingModel(), base.embeddingDim());
  }

  @Override
  public Optional<KnowledgeBase> find(String kbId) {
    return store.findKnowledgeBase(kbId);
  }

  @Override
  public List<KnowledgeBase> list() {
    return store.listKnowledgeBases();
  }

  @Override
  public KnowledgeIngestResult ingest(String kbId, Path source) {
    return pipeline.ingest(kbId, source);
  }

  @Override
  public KnowledgeIngestResult ingestBytes(String kbId, String fileName, byte[] content) {
    return pipeline.ingestBytes(kbId, fileName, content);
  }

  @Override
  public List<KnowledgeDocument> documents(String kbId) {
    requireBase(kbId);
    return store.listDocuments(kbId);
  }

  @Override
  public KnowledgeGeneration deleteDocument(String kbId, String documentId) {
    KnowledgeGeneration generation = pipeline.deleteDocument(kbId, documentId);
    return generation == null ? null : pipeline.awaitDeletion(generation.id());
  }

  @Override
  public KnowledgeSearchResult search(KnowledgeSearchRequest request) {
    KnowledgeBase base =
        store
            .findKnowledgeBase(request.kbId())
            .orElseThrow(
                () ->
                    new KnowledgeException(
                        KnowledgeErrorCode.KNOWLEDGE_BASE_NOT_FOUND, "知识库不存在：" + request.kbId()));
    Optional<KnowledgeGeneration> active = store.activeGeneration(base.id());
    EmbeddingProvider provider = providerFor(base, active.orElse(null));
    return retrieval.retrieve(
        request,
        active.map(KnowledgeGeneration::id).orElse(null),
        provider,
        store::keywordSearch,
        store::vectorSearch);
  }

  @Override
  public List<KnowledgeGeneration> generations(String kbId) {
    requireBase(kbId);
    return store.listGenerations(kbId);
  }

  @Override
  public Optional<KnowledgeGeneration> activeGeneration(String kbId) {
    requireBase(kbId);
    return store.activeGeneration(kbId);
  }

  @Override
  public KnowledgeGeneration rebuild(String kbId) {
    return pipeline.rebuild(kbId);
  }

  @Override
  public KnowledgeGeneration awaitGeneration(String generationId) {
    return pipeline.awaitGeneration(generationId);
  }

  @Override
  public void retryGeneration(String generationId) {
    pipeline.retryGeneration(generationId);
  }

  @Override
  public void delete(String kbId) {
    pipeline.withMutationLock(
        kbId,
        () -> {
          requireBase(kbId);
          store.deleteKnowledgeBase(kbId);
          return Boolean.TRUE;
        });
  }

  private EmbeddingProvider providerFor(KnowledgeBase base, KnowledgeGeneration active) {
    if (active == null || store.embeddingDimension(active.id()).isEmpty()) {
      return null;
    }
    if (base.embeddingProvider() != null && !base.embeddingProvider().isBlank()) {
      return embeddings.find(base.embeddingProvider()).orElse(null);
    }
    return embeddings.defaultEmbeddingProvider().orElse(null);
  }

  private Optional<EmbeddingProvider> configuredProvider(KnowledgeCreateRequest request) {
    if (request.embeddingProvider() != null && !request.embeddingProvider().isBlank()) {
      Optional<EmbeddingProvider> explicit = embeddings.find(request.embeddingProvider());
      if (explicit.isEmpty()) {
        throw new KnowledgeException(
            KnowledgeErrorCode.EMBEDDING_NOT_CONFIGURED,
            "知识库引用的 embedding provider 未登记：" + request.embeddingProvider().trim());
      }
      return explicit;
    }
    return embeddings.defaultEmbeddingProvider();
  }

  private Optional<EmbeddingProvider> explicitProvider(KnowledgeCreateRequest request) {
    if (request.embeddingProvider() == null || request.embeddingProvider().isBlank()) {
      return Optional.empty();
    }
    return Optional.of(
        embeddings
            .find(request.embeddingProvider())
            .orElseThrow(
                () ->
                    new KnowledgeException(
                        KnowledgeErrorCode.EMBEDDING_NOT_CONFIGURED,
                        "知识库引用的 embedding provider 未登记：" + request.embeddingProvider().trim())));
  }

  private KnowledgeBase requireBase(String kbId) {
    return store
        .findKnowledgeBase(kbId)
        .orElseThrow(
            () ->
                new KnowledgeException(
                    KnowledgeErrorCode.KNOWLEDGE_BASE_NOT_FOUND, "知识库不存在：" + kbId));
  }

  private static Integer positiveOrNull(Integer value) {
    return value == null || value <= 0 ? null : value;
  }

  private static String firstNonBlank(String left, String right) {
    if (left != null && !left.isBlank()) {
      return left.trim();
    }
    return right == null || right.isBlank() ? null : right.trim();
  }
}
