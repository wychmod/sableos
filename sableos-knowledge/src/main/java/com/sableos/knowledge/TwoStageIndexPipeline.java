package com.sableos.knowledge;

import com.sableos.core.knowledge.ChunkStore;
import com.sableos.core.knowledge.EmbeddingProvider;
import com.sableos.core.knowledge.EmbeddingVector;
import com.sableos.core.knowledge.KnowledgeBase;
import com.sableos.core.knowledge.KnowledgeChunk;
import com.sableos.core.knowledge.KnowledgeDocument;
import com.sableos.core.knowledge.KnowledgeDocumentStatus;
import com.sableos.core.knowledge.KnowledgeEmbedding;
import com.sableos.core.knowledge.KnowledgeErrorCode;
import com.sableos.core.knowledge.KnowledgeException;
import com.sableos.core.knowledge.KnowledgeGeneration;
import com.sableos.core.knowledge.KnowledgeGenerationStatus;
import com.sableos.core.knowledge.KnowledgeIds;
import com.sableos.core.knowledge.KnowledgeIngestResult;
import com.sableos.core.run.RuntimeContextSnapshot;
import com.sableos.knowledge.parser.DocumentParser;
import com.sableos.knowledge.parser.DocumentSecurityValidator;
import com.sableos.knowledge.parser.ParsedDocument;
import com.sableos.knowledge.parser.ValidatedDocument;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/**
 * 两段式索引构建：先把文档清单与文本分块写入新一代，再异步完成向量化并原子切代。
 *
 * <p>旧 {@code ACTIVE} 代在成功切代前从不修改；失败只标记新一代 {@code FAILED}，因此在线检索零空窗。向量化使用虚拟线程、有界队列与 {@link
 * Semaphore}，并显式安装调用线程捕获的 {@link RuntimeContextSnapshot}，不注册第二个 {@code TaskDecorator}。
 */
public final class TwoStageIndexPipeline {

  private static final int SAVE_BATCH = 500;
  private static final int MAX_ERROR_SUMMARY_CHARS = 500;

  private final ChunkStore store;
  private final EmbeddingProviderRegistry embeddings;
  private final DocumentSecurityValidator validator;
  private final DocumentParser parser;
  private final KnowledgePipelineOptions options;
  private final ConcurrentHashMap<String, CompletableFuture<Void>> builds =
      new ConcurrentHashMap<>();

  /** 只保存调用方会同步检查的构建异常（删除与变更锁内重建）；普通上传/重建失败以 FAILED 代表达，避免长期持有堆栈。 */
  private final ConcurrentHashMap<String, Throwable> buildFailures = new ConcurrentHashMap<>();

  private final ConcurrentHashMap<String, ReentrantLock> mutationLocks = new ConcurrentHashMap<>();

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：ChunkStore 是 Boot 注入的共享协作者，本类只调用其方法、不返回该字段，也不修改其内部状态。"
              + "撤销条件：新增返回 store 的访问器或在本类替换 store 引用。")
  public TwoStageIndexPipeline(
      ChunkStore store,
      EmbeddingProviderRegistry embeddings,
      DocumentSecurityValidator validator,
      DocumentParser parser,
      KnowledgePipelineOptions options) {
    this.store = store;
    this.embeddings = embeddings;
    this.validator = validator;
    this.parser = parser;
    this.options = options == null ? KnowledgePipelineOptions.defaults() : options;
  }

  public KnowledgeIngestResult ingest(String kbId, Path source) {
    requireBase(kbId);
    return ingestValidated(kbId, validator.validate(source));
  }

  public KnowledgeIngestResult ingestBytes(String kbId, String fileName, byte[] content) {
    requireBase(kbId);
    return ingestValidated(kbId, validator.validateUpload(fileName, content));
  }

  private KnowledgeIngestResult ingestValidated(String kbId, ValidatedDocument validated) {
    ParsedDocument parsed = parser.parse(validated);
    if (parsed.text().isBlank()) {
      throw new KnowledgeException(KnowledgeErrorCode.DOCUMENT_REJECTED, "文档解析后没有正文");
    }
    return runLocked(kbId, prepared -> prepareIngest(kbId, validated, parsed, prepared));
  }

  private void prepareIngest(
      String kbId,
      ValidatedDocument validated,
      ParsedDocument parsed,
      CompletableFuture<KnowledgeIngestResult> prepared) {
    KnowledgeBase knowledgeBase = requireBase(kbId);
    Optional<KnowledgeDocument> existing = store.findDocumentBySha256(kbId, validated.sha256());
    if (existing.isPresent() && isDeduplicable(knowledgeBase, existing.get())) {
      prepared.complete(deduplicated(knowledgeBase, existing.get()));
      return;
    }

    Optional<EmbeddingProvider> provider = embeddingProvider(knowledgeBase);
    Integer expectedDim = expectedDimension(knowledgeBase, provider.orElse(null));
    Optional<KnowledgeGeneration> active = store.activeGeneration(kbId);
    String expectedActiveGenerationId = active.map(KnowledgeGeneration::id).orElse(null);
    Instant now = Instant.now();
    KnowledgeDocument document = indexingDocument(knowledgeBase, validated, parsed, existing, now);

    KnowledgeGeneration generation = null;
    try {
      document = store.saveDocument(document);
      KnowledgeGeneration created = store.createGeneration(kbId, expectedDim);
      generation = created;
      List<KnowledgeChunk> chunks = new ArrayList<>();
      if (active.isPresent()) {
        chunks.addAll(copyChunks(active.get().id(), created.id()));
      }
      List<KnowledgeChunk> newChunks =
          new MarkdownAwareChunker(knowledgeBase.chunkSize(), knowledgeBase.chunkOverlap())
              .chunk(kbId, created.id(), document, parsed);
      if (newChunks.isEmpty()) {
        throw new KnowledgeException(KnowledgeErrorCode.DOCUMENT_REJECTED, "切分后没有有效分块");
      }
      chunks.addAll(newChunks);
      saveChunks(chunks);

      Set<String> docIds = distinctDocIds(chunks);
      Set<String> pendingDocumentIds = Set.of(document.id());
      CompletableFuture<Void> build = registerBuild(created.id());
      prepared.complete(
          new KnowledgeIngestResult(
              kbId,
              document.id(),
              validated.sha256(),
              false,
              created.id(),
              KnowledgeGenerationStatus.BUILDING,
              newChunks.size()));
      executeBuild(
          created,
          expectedActiveGenerationId,
          docIds,
          pendingDocumentIds,
          false,
          null,
          build,
          null,
          FailureRetention.DISCARD);
    } catch (RuntimeException failure) {
      String summary = safeSummary(failure);
      if (generation != null) {
        store.markGenerationFailed(generation.id(), summary);
      }
      try {
        store.updateDocumentStatus(document.id(), KnowledgeDocumentStatus.FAILED, summary);
      } catch (RuntimeException ignored) {
        // 保留原始摄取失败原因；文档行不存在时状态收尾不应覆盖它。
      }
      throw failure;
    }
  }

  /** 以当前 ACTIVE 代的文本分块为输入创建下一代并异步重建向量。 */
  public KnowledgeGeneration rebuild(String kbId) {
    return runLocked(
        kbId,
        prepared -> {
          KnowledgeBase base = requireBase(kbId);
          KnowledgeGeneration active =
              store
                  .activeGeneration(kbId)
                  .orElseThrow(
                      () ->
                          new KnowledgeException(
                              KnowledgeErrorCode.INDEX_NOT_READY, "知识库尚无 ACTIVE 代"));
          createGenerationFrom(
              active,
              active.id(),
              expectedDimension(base, embeddingProvider(base).orElse(null)),
              Set.of(),
              false,
              null,
              prepared);
        });
  }

  /** 在调用方已持有的同一 KB 变更锁内重建，失败直接抛出而不走异步等待。 */
  KnowledgeGeneration rebuildWithinMutationLock(
      String kbId, String providerName, Integer embeddingDim) {
    requireBase(kbId);
    KnowledgeGeneration active =
        store
            .activeGeneration(kbId)
            .orElseThrow(
                () -> new KnowledgeException(KnowledgeErrorCode.INDEX_NOT_READY, "知识库尚无 ACTIVE 代"));
    Optional<EmbeddingProvider> provider = embeddingProvider(providerName);
    Integer expectedDim = expectedDimension(embeddingDim, provider.orElse(null));
    KnowledgeGeneration target =
        createGenerationFrom(
            active,
            active.id(),
            expectedDim,
            Set.of(),
            false,
            null,
            new CompletableFuture<>(),
            new EmbeddingPlan(provider, expectedDim),
            FailureRetention.RETAIN);
    Throwable failure = buildFailures.remove(target.id());
    if (failure != null) {
      throw buildFailure(failure, null);
    }
    KnowledgeGeneration finished = requireGeneration(target.id());
    if (finished.status() != KnowledgeGenerationStatus.ACTIVE) {
      throw new KnowledgeException(KnowledgeErrorCode.INDEX_BUILD_FAILED, "重建未完成", true);
    }
    return finished;
  }

  /** 重试失败/未就绪代：复制其文本分块到全新的 BUILDING 代，旧 ACTIVE 代保持不变。 */
  public void retryGeneration(String generationId) {
    KnowledgeGeneration source =
        store
            .findGeneration(generationId)
            .orElseThrow(
                () ->
                    new KnowledgeException(
                        KnowledgeErrorCode.INDEX_NOT_READY, "索引代不存在：" + generationId));
    if (source.status() == KnowledgeGenerationStatus.ACTIVE) {
      return;
    }
    this.<KnowledgeGeneration>runLocked(
        source.kbId(),
        prepared -> {
          KnowledgeBase base = requireBase(source.kbId());
          String expectedActiveGenerationId =
              store.activeGeneration(source.kbId()).map(KnowledgeGeneration::id).orElse(null);
          createGenerationFrom(
              source,
              expectedActiveGenerationId,
              expectedDimension(base, embeddingProvider(base).orElse(null)),
              Set.of(),
              false,
              null,
              prepared);
        });
  }

  /** 删除文档：新代复制其余分块；构建并原子切代成功后才删除文档清单行。 */
  public KnowledgeGeneration deleteDocument(String kbId, String documentId) {
    return runLocked(
        kbId,
        prepared -> {
          KnowledgeBase base = requireBase(kbId);
          KnowledgeDocument document =
              store
                  .findDocument(kbId, documentId)
                  .orElseThrow(
                      () ->
                          new KnowledgeException(
                              KnowledgeErrorCode.DOCUMENT_NOT_FOUND, "文档不存在：" + documentId));
          Optional<KnowledgeGeneration> active = store.activeGeneration(kbId);
          if (active.isEmpty()) {
            store.deleteDocument(kbId, documentId);
            prepared.complete(null);
            return;
          }
          List<KnowledgeChunk> copied = new ArrayList<>();
          for (KnowledgeChunk chunk : store.listChunks(active.get().id())) {
            if (!document.id().equals(chunk.docId())) {
              copied.add(chunk);
            }
          }
          KnowledgeGeneration target =
              store.createGeneration(
                  kbId, expectedDimension(base, embeddingProvider(base).orElse(null)));
          List<KnowledgeChunk> next = new ArrayList<>(copied.size());
          for (KnowledgeChunk chunk : copied) {
            next.add(withGeneration(chunk, target.id()));
          }
          saveChunks(next);
          CompletableFuture<Void> build = registerBuild(target.id());
          prepared.complete(target);
          executeBuild(
              target,
              active.get().id(),
              distinctDocIds(next),
              Set.of(),
              true,
              () -> store.deleteDocument(kbId, documentId),
              build,
              null,
              FailureRetention.RETAIN);
        });
  }

  /** 等待异步构建收口并返回最新状态；构建失败以 FAILED 代状态表达，而不是把工具调用线程炸掉。 */
  public KnowledgeGeneration awaitGeneration(String generationId) {
    return awaitGeneration(generationId, false);
  }

  /** 删除路径必须把构建失败暴露给调用方，不能把「未切代就删行」伪装成成功。 */
  KnowledgeGeneration awaitDeletion(String generationId) {
    return awaitGeneration(generationId, true);
  }

  private KnowledgeGeneration awaitGeneration(String generationId, boolean propagateFailure) {
    CompletableFuture<Void> build = builds.get(generationId);
    if (build != null) {
      try {
        build.get(options.buildWaitTimeout().toMillis(), TimeUnit.MILLISECONDS);
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        throw new KnowledgeException(
            KnowledgeErrorCode.INDEX_BUILD_FAILED, "等待索引构建被中断", true, interrupted);
      } catch (TimeoutException timeout) {
        throw new KnowledgeException(
            KnowledgeErrorCode.INDEX_BUILD_FAILED, "等待索引构建超时", true, timeout);
      } catch (ExecutionException failed) {
        Throwable cause = failed.getCause() == null ? failed : failed.getCause();
        Throwable recorded = buildFailures.remove(generationId);
        if (!propagateFailure) {
          return requireGeneration(generationId);
        }
        throw buildFailure(recorded == null ? cause : recorded, null);
      }
    }
    KnowledgeGeneration generation = requireGeneration(generationId);
    Throwable recorded = buildFailures.remove(generationId);
    if (!propagateFailure) {
      return generation;
    }
    if (recorded != null) {
      throw buildFailure(recorded, null);
    }
    if (generation.status() == KnowledgeGenerationStatus.FAILED) {
      throw buildFailure(null, generation.errorSummary());
    }
    return generation;
  }

  private static KnowledgeException buildFailure(Throwable cause, String summary) {
    if (cause instanceof KnowledgeException knowledgeFailure) {
      return knowledgeFailure;
    }
    String reason = summary == null || summary.isBlank() ? safeSummary(cause) : summary;
    return new KnowledgeException(
        KnowledgeErrorCode.INDEX_BUILD_FAILED, "索引构建失败：" + reason, true, cause);
  }

  private KnowledgeGeneration requireGeneration(String generationId) {
    return store
        .findGeneration(generationId)
        .orElseThrow(
            () ->
                new KnowledgeException(
                    KnowledgeErrorCode.INDEX_NOT_READY, "索引代不存在：" + generationId));
  }

  /** 维度一致性守卫：同代只允许一个维度；命中变化时提示新建 STAGING 代全量重建。 */
  public static void validateDimension(Integer generationDim, int vectorDim) {
    if (generationDim != null && generationDim > 0 && generationDim != vectorDim) {
      throw new KnowledgeException(
          KnowledgeErrorCode.EMBEDDING_DIMENSION_MISMATCH,
          "索引代维度 " + generationDim + " 与本次向量维度 " + vectorDim + " 不一致；禁止同代混存，请新建 STAGING 代全量重建",
          false);
    }
  }

  private KnowledgeGeneration createGenerationFrom(
      KnowledgeGeneration source,
      String expectedActiveGenerationId,
      Integer expectedDim,
      Set<String> pendingDocumentIds,
      boolean allowEmpty,
      Runnable afterActivate,
      CompletableFuture<KnowledgeGeneration> prepared) {
    return createGenerationFrom(
        source,
        expectedActiveGenerationId,
        expectedDim,
        pendingDocumentIds,
        allowEmpty,
        afterActivate,
        prepared,
        null,
        FailureRetention.DISCARD);
  }

  private KnowledgeGeneration createGenerationFrom(
      KnowledgeGeneration source,
      String expectedActiveGenerationId,
      Integer expectedDim,
      Set<String> pendingDocumentIds,
      boolean allowEmpty,
      Runnable afterActivate,
      CompletableFuture<KnowledgeGeneration> prepared,
      EmbeddingPlan embeddingPlan,
      FailureRetention failureRetention) {
    List<KnowledgeChunk> chunks = copyChunks(source.id(), null);
    if (chunks.isEmpty() && !allowEmpty) {
      throw new KnowledgeException(KnowledgeErrorCode.INDEX_NOT_READY, "源索引代没有可重试的分块");
    }
    KnowledgeGeneration target = store.createGeneration(source.kbId(), expectedDim);
    List<KnowledgeChunk> copied = new ArrayList<>(chunks.size());
    for (KnowledgeChunk chunk : chunks) {
      copied.add(withGeneration(chunk, target.id()));
    }
    saveChunks(copied);
    CompletableFuture<Void> build = registerBuild(target.id());
    prepared.complete(target);
    executeBuild(
        target,
        expectedActiveGenerationId,
        distinctDocIds(copied),
        pendingDocumentIds,
        allowEmpty,
        afterActivate,
        build,
        embeddingPlan,
        failureRetention);
    return target;
  }

  private CompletableFuture<Void> registerBuild(String generationId) {
    CompletableFuture<Void> future = new CompletableFuture<>();
    builds.put(generationId, future);
    future.whenComplete((ignored, error) -> builds.remove(generationId, future));
    return future;
  }

  boolean hasPendingBuild(String generationId) {
    return builds.containsKey(generationId);
  }

  int retainedFailureCount() {
    return buildFailures.size();
  }

  private void executeBuild(
      KnowledgeGeneration generation,
      String expectedActiveGenerationId,
      Set<String> docIds,
      Set<String> pendingDocumentIds,
      boolean allowEmpty,
      Runnable afterActivate,
      CompletableFuture<Void> future,
      EmbeddingPlan embeddingPlan,
      FailureRetention failureRetention) {
    try {
      build(
          generation,
          expectedActiveGenerationId,
          docIds,
          pendingDocumentIds,
          allowEmpty,
          afterActivate,
          embeddingPlan);
      future.complete(null);
    } catch (RuntimeException failure) {
      if (failureRetention == FailureRetention.RETAIN) {
        buildFailures.put(generation.id(), failure);
      }
      future.completeExceptionally(failure);
    }
  }

  private void build(
      KnowledgeGeneration generation,
      String expectedActiveGenerationId,
      Set<String> docIds,
      Set<String> pendingDocumentIds,
      boolean allowEmpty,
      Runnable afterActivate,
      EmbeddingPlan plan) {
    try {
      EmbeddingPlan effectivePlan = plan == null ? embeddingPlan(generation.kbId()) : plan;
      Optional<EmbeddingProvider> provider = effectivePlan.provider();
      Integer expectedDim = effectivePlan.expectedDim();
      List<KnowledgeChunk> chunks = store.listChunks(generation.id());
      if (chunks.isEmpty() && !allowEmpty) {
        throw new KnowledgeException(KnowledgeErrorCode.INDEX_BUILD_FAILED, "索引代没有文本分块");
      }
      if (provider.isPresent()) {
        store.deleteEmbeddingsForGeneration(generation.id());
        embedAll(generation, chunks, provider.get(), expectedDim);
      }
      store.markGenerationReady(
          generation.id(), docIds.size(), chunks.size(), provider.isPresent() ? expectedDim : null);
      for (String docId : pendingDocumentIds) {
        store.updateDocumentStatus(docId, KnowledgeDocumentStatus.INDEXED, null);
      }
      store.activateGeneration(generation.kbId(), generation.id(), expectedActiveGenerationId);
      if (afterActivate != null) {
        afterActivate.run();
      }
    } catch (RuntimeException failure) {
      String summary = safeSummary(failure);
      store.markGenerationFailed(generation.id(), summary);
      for (String docId : pendingDocumentIds) {
        try {
          store.updateDocumentStatus(docId, KnowledgeDocumentStatus.FAILED, summary);
        } catch (RuntimeException ignored) {
          // 文档已删除时不让状态收尾覆盖真正的构建失败原因。
        }
      }
      throw failure;
    }
  }

  @FunctionalInterface
  private interface LockedOperation<T> {
    void run(CompletableFuture<T> prepared);
  }

  private record EmbeddingPlan(Optional<EmbeddingProvider> provider, Integer expectedDim) {}

  private enum FailureRetention {
    RETAIN,
    DISCARD
  }

  <T> T withMutationLock(String kbId, Supplier<T> operation) {
    return runLocked(kbId, prepared -> prepared.complete(operation.get()));
  }

  private <T> T runLocked(String kbId, LockedOperation<T> operation) {
    CompletableFuture<T> prepared = new CompletableFuture<>();
    RuntimeContextSnapshot snapshot = RuntimeContextSnapshot.capture();
    Thread.ofVirtual()
        .name("knowledge-mutation-" + kbId)
        .start(
            snapshot.wrapRunnable(
                () -> {
                  ReentrantLock lock =
                      mutationLocks.computeIfAbsent(kbId, ignored -> new ReentrantLock());
                  lock.lock();
                  try {
                    operation.run(prepared);
                  } catch (RuntimeException failure) {
                    prepared.completeExceptionally(failure);
                  } finally {
                    lock.unlock();
                  }
                }));
    return awaitPrepared(prepared);
  }

  private <T> T awaitPrepared(CompletableFuture<T> prepared) {
    try {
      return prepared.get(options.buildWaitTimeout().toMillis(), TimeUnit.MILLISECONDS);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new KnowledgeException(
          KnowledgeErrorCode.INDEX_BUILD_FAILED, "等待索引构建准备被中断", true, interrupted);
    } catch (TimeoutException timeout) {
      throw new KnowledgeException(
          KnowledgeErrorCode.INDEX_BUILD_FAILED, "等待索引构建准备超时", true, timeout);
    } catch (ExecutionException failed) {
      Throwable cause = failed.getCause() == null ? failed : failed.getCause();
      if (cause instanceof KnowledgeException knowledgeFailure) {
        throw knowledgeFailure;
      }
      throw new KnowledgeException(
          KnowledgeErrorCode.INDEX_BUILD_FAILED, "索引构建准备失败：" + safeSummary(cause), true, cause);
    }
  }

  private boolean isDeduplicable(KnowledgeBase base, KnowledgeDocument document) {
    if (document.status() != KnowledgeDocumentStatus.INDEXED) {
      return false;
    }
    Optional<KnowledgeGeneration> active = store.activeGeneration(base.id());
    if (active.isEmpty()) {
      return false;
    }
    for (KnowledgeChunk chunk : store.listChunks(active.get().id())) {
      if (chunk.docId().equals(document.id())) {
        return true;
      }
    }
    return false;
  }

  private static KnowledgeDocument indexingDocument(
      KnowledgeBase base,
      ValidatedDocument validated,
      ParsedDocument parsed,
      Optional<KnowledgeDocument> existing,
      Instant now) {
    if (existing.isEmpty()) {
      return new KnowledgeDocument(
          KnowledgeIds.newDocumentId(),
          base.id(),
          validated.displayPath(),
          parsed.title(),
          parsed.contentType(),
          validated.sha256(),
          validated.sizeBytes(),
          KnowledgeDocumentStatus.INDEXING,
          null,
          now,
          now);
    }
    KnowledgeDocument previous = existing.get();
    return new KnowledgeDocument(
        previous.id(),
        base.id(),
        validated.displayPath(),
        parsed.title(),
        parsed.contentType(),
        validated.sha256(),
        validated.sizeBytes(),
        KnowledgeDocumentStatus.INDEXING,
        null,
        previous.createdAt(),
        now);
  }

  private void embedAll(
      KnowledgeGeneration generation,
      List<KnowledgeChunk> chunks,
      EmbeddingProvider provider,
      Integer expectedDim) {
    validateDimension(expectedDim, provider.dimension());
    int queueCapacity = options.maxPendingChunks();
    Semaphore pending = new Semaphore(queueCapacity);
    AtomicReference<KnowledgeException> firstFailure = new AtomicReference<>();
    try (ExecutorService executor =
        new ThreadPoolExecutor(
            options.embeddingConcurrency(),
            options.embeddingConcurrency(),
            0L,
            TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(queueCapacity),
            Thread.ofVirtual().name("knowledge-embed-", 0).factory())) {
      List<Future<?>> futures = new ArrayList<>(chunks.size());
      RuntimeContextSnapshot snapshot = RuntimeContextSnapshot.capture();
      for (KnowledgeChunk chunk : chunks) {
        if (firstFailure.get() != null) {
          break;
        }
        try {
          pending.acquire();
        } catch (InterruptedException interrupted) {
          Thread.currentThread().interrupt();
          throw new KnowledgeException(
              KnowledgeErrorCode.INDEX_BUILD_FAILED, "向量化排队被中断", true, interrupted);
        }
        try {
          futures.add(
              executor.submit(
                  snapshot.wrapCallable(
                      () -> {
                        try {
                          embedOne(generation, chunk, provider, expectedDim);
                        } catch (KnowledgeException failure) {
                          firstFailure.compareAndSet(null, failure);
                          throw failure;
                        } finally {
                          pending.release();
                        }
                        return null;
                      })));
        } catch (RuntimeException rejected) {
          pending.release();
          throw rejected;
        }
      }
      for (Future<?> future : futures) {
        try {
          future.get();
        } catch (InterruptedException interrupted) {
          Thread.currentThread().interrupt();
          throw new KnowledgeException(
              KnowledgeErrorCode.INDEX_BUILD_FAILED, "等待向量化被中断", true, interrupted);
        } catch (ExecutionException failure) {
          Throwable cause = failure.getCause() == null ? failure : failure.getCause();
          if (cause instanceof KnowledgeException knowledgeFailure) {
            throw knowledgeFailure;
          }
          throw new KnowledgeException(
              KnowledgeErrorCode.INDEX_BUILD_FAILED, "向量化失败：" + safeSummary(cause), true, cause);
        }
      }
      KnowledgeException failure = firstFailure.get();
      if (failure != null) {
        throw failure;
      }
    }
  }

  private void embedOne(
      KnowledgeGeneration generation,
      KnowledgeChunk chunk,
      EmbeddingProvider provider,
      Integer expectedDim) {
    EmbeddingVector vector = provider.embed(chunk.content());
    if (vector == null) {
      throw new KnowledgeException(
          KnowledgeErrorCode.EMBEDDING_UNAVAILABLE, "embedding 返回空向量", true);
    }
    validateDimension(expectedDim, vector.dimension());
    store.saveEmbedding(
        new KnowledgeEmbedding(
            chunk.id(), chunk.kbId(), generation.id(), vector.dimension(), vector));
  }

  private Optional<EmbeddingProvider> embeddingProvider(KnowledgeBase base) {
    if (base.embeddingProvider() != null && !base.embeddingProvider().isBlank()) {
      return embeddings.find(base.embeddingProvider());
    }
    return embeddings.defaultEmbeddingProvider();
  }

  private Optional<EmbeddingProvider> embeddingProvider(String providerName) {
    if (providerName != null && !providerName.isBlank()) {
      return embeddings.find(providerName);
    }
    return embeddings.defaultEmbeddingProvider();
  }

  private static Integer expectedDimension(KnowledgeBase base, EmbeddingProvider provider) {
    return expectedDimension(base.embeddingDim(), provider);
  }

  private static Integer expectedDimension(Integer configuredDim, EmbeddingProvider provider) {
    if (provider != null && provider.dimension() > 0) {
      if (configuredDim != null && configuredDim > 0 && configuredDim != provider.dimension()) {
        throw new KnowledgeException(
            KnowledgeErrorCode.EMBEDDING_DIMENSION_MISMATCH,
            "知识库配置维度 "
                + configuredDim
                + " 与 embedding provider 维度 "
                + provider.dimension()
                + " 不一致；请新建 STAGING 代全量重建",
            false);
      }
      return provider.dimension();
    }
    return configuredDim;
  }

  private EmbeddingPlan embeddingPlan(String kbId) {
    KnowledgeBase base = requireBase(kbId);
    Optional<EmbeddingProvider> provider = embeddingProvider(base);
    return new EmbeddingPlan(provider, expectedDimension(base, provider.orElse(null)));
  }

  private KnowledgeIngestResult deduplicated(KnowledgeBase base, KnowledgeDocument document) {
    Optional<KnowledgeGeneration> active = store.activeGeneration(base.id());
    int chunkCount = 0;
    if (active.isPresent()) {
      for (KnowledgeChunk chunk : store.listChunks(active.get().id())) {
        if (chunk.docId().equals(document.id())) {
          chunkCount++;
        }
      }
    }
    return new KnowledgeIngestResult(
        base.id(),
        document.id(),
        document.sha256(),
        true,
        active.map(KnowledgeGeneration::id).orElse(null),
        active.map(KnowledgeGeneration::status).orElse(KnowledgeGenerationStatus.BUILDING),
        chunkCount);
  }

  private KnowledgeBase requireBase(String kbId) {
    return store
        .findKnowledgeBase(kbId)
        .orElseThrow(
            () ->
                new KnowledgeException(
                    KnowledgeErrorCode.KNOWLEDGE_BASE_NOT_FOUND, "知识库不存在：" + kbId));
  }

  private void saveChunks(List<KnowledgeChunk> chunks) {
    for (int start = 0; start < chunks.size(); start += SAVE_BATCH) {
      int end = Math.min(chunks.size(), start + SAVE_BATCH);
      store.saveChunks(List.copyOf(chunks.subList(start, end)));
    }
  }

  private List<KnowledgeChunk> copyChunks(String sourceGenerationId, String targetGenerationId) {
    List<KnowledgeChunk> source = store.listChunks(sourceGenerationId);
    if (targetGenerationId == null) {
      return source;
    }
    List<KnowledgeChunk> copied = new ArrayList<>(source.size());
    for (KnowledgeChunk chunk : source) {
      copied.add(withGeneration(chunk, targetGenerationId));
    }
    return List.copyOf(copied);
  }

  private static KnowledgeChunk withGeneration(KnowledgeChunk chunk, String generationId) {
    return new KnowledgeChunk(
        KnowledgeIds.newChunkId(),
        chunk.kbId(),
        generationId,
        chunk.docId(),
        chunk.docPath(),
        chunk.title(),
        chunk.headingPath(),
        chunk.chunkIndex(),
        chunk.startLine(),
        chunk.endLine(),
        chunk.startPage(),
        chunk.endPage(),
        chunk.content(),
        chunk.tokenEstimate(),
        chunk.contentSha256());
  }

  private static Set<String> distinctDocIds(List<KnowledgeChunk> chunks) {
    Set<String> ids = new LinkedHashSet<>();
    for (KnowledgeChunk chunk : chunks) {
      ids.add(chunk.docId());
    }
    return Set.copyOf(ids);
  }

  private static String safeSummary(Throwable error) {
    String message = error == null ? "unknown" : error.getMessage();
    if (message == null || message.isBlank()) {
      message = error == null ? "unknown" : error.getClass().getSimpleName();
    }
    String safe = message.replaceAll("[\r\n]", "_");
    return safe.length() <= MAX_ERROR_SUMMARY_CHARS
        ? safe
        : safe.substring(0, MAX_ERROR_SUMMARY_CHARS);
  }
}
