package com.sableos.knowledge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.sableos.core.knowledge.EmbeddingProvider;
import com.sableos.core.knowledge.EmbeddingVector;
import com.sableos.core.knowledge.KnowledgeBase;
import com.sableos.core.knowledge.KnowledgeCreateRequest;
import com.sableos.core.knowledge.KnowledgeDocument;
import com.sableos.core.knowledge.KnowledgeDocumentStatus;
import com.sableos.core.knowledge.KnowledgeErrorCode;
import com.sableos.core.knowledge.KnowledgeException;
import com.sableos.core.knowledge.KnowledgeGeneration;
import com.sableos.core.knowledge.KnowledgeGenerationStatus;
import com.sableos.core.knowledge.KnowledgeIngestResult;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** P0/P1 并发与故障注入：删除、激活、去重和 embedding 配置切换的生命周期不变量。 */
class KnowledgeLifecycleConcurrencyTest {

  private static final Duration WAIT = Duration.ofSeconds(10);

  @TempDir Path temp;

  @Test
  @DisplayName("删除时构建失败：保留文档行、旧 ACTIVE 代与分块，并把失败抛给调用方")
  void deleteFailurePreservesDocumentAndPreviousGeneration() throws Exception {
    ControlledEmbeddingProvider provider = new ControlledEmbeddingProvider("gate", "v1", 8);
    KnowledgeTestSupport.Fixture fixture =
        KnowledgeTestSupport.fixtureWithProviders(temp, Map.of("gate", provider), WAIT);
    KnowledgeBase kb =
        KnowledgeTestSupport.createKnowledgeBase(fixture.backend(), "delete-fail", "gate");
    KnowledgeGeneration first = ingest(fixture, kb.id(), "a.md", "# A\n\nalpha");
    KnowledgeGeneration second = ingest(fixture, kb.id(), "b.md", "# B\n\nbeta");
    List<String> beforeChunks =
        fixture.store().listChunks(second.id()).stream().map(chunk -> chunk.id()).toList();

    provider.fail.set(true);
    assertThatThrownBy(
            () ->
                fixture
                    .backend()
                    .deleteDocument(
                        kb.id(),
                        fixture.store().listDocuments(kb.id()).stream()
                            .filter(document -> document.path().equals("a.md"))
                            .findFirst()
                            .orElseThrow()
                            .id()))
        .isInstanceOfSatisfying(
            KnowledgeException.class,
            error -> assertThat(error.code()).isEqualTo(KnowledgeErrorCode.EMBEDDING_UNAVAILABLE));

    assertThat(fixture.store().listDocuments(kb.id())).hasSize(2);
    KnowledgeGeneration active = fixture.store().activeGeneration(kb.id()).orElseThrow();
    assertThat(active.id()).isEqualTo(second.id());
    assertThat(active.status()).isEqualTo(KnowledgeGenerationStatus.ACTIVE);
    assertThat(fixture.store().listChunks(active.id()))
        .extracting(chunk -> chunk.id())
        .containsExactlyElementsOf(beforeChunks);
    assertThat(first.id()).isNotEqualTo(active.id());
  }

  @Test
  @DisplayName("删除构建快速失败且 future 已移除：awaitDeletion 仍抛异常并保留文档行")
  void deleteFailureAfterFutureRemovedStillThrows() throws Exception {
    ControlledEmbeddingProvider provider = new ControlledEmbeddingProvider("gate", "v1", 8);
    KnowledgeTestSupport.Fixture fixture =
        KnowledgeTestSupport.fixtureWithProviders(temp, Map.of("gate", provider), WAIT);
    KnowledgeBase kb =
        KnowledgeTestSupport.createKnowledgeBase(fixture.backend(), "delete-fast-fail", "gate");
    ingest(fixture, kb.id(), "a.md", "# A\n\nalpha");
    KnowledgeGeneration second = ingest(fixture, kb.id(), "b.md", "# B\n\nbeta");
    KnowledgeDocument firstDocument =
        fixture.store().listDocuments(kb.id()).stream()
            .filter(document -> document.path().equals("a.md"))
            .findFirst()
            .orElseThrow();

    provider.fail.set(true);
    KnowledgeGeneration deletion = fixture.pipeline().deleteDocument(kb.id(), firstDocument.id());
    awaitCondition(
        () ->
            !fixture.pipeline().hasPendingBuild(deletion.id())
                && fixture
                    .store()
                    .findGeneration(deletion.id())
                    .map(generation -> generation.status() == KnowledgeGenerationStatus.FAILED)
                    .orElse(false));
    assertThat(fixture.pipeline().retainedFailureCount()).isEqualTo(1);

    assertThatThrownBy(() -> fixture.pipeline().awaitDeletion(deletion.id()))
        .isInstanceOfSatisfying(
            KnowledgeException.class,
            error -> {
              assertThat(error.code())
                  .isIn(
                      KnowledgeErrorCode.EMBEDDING_UNAVAILABLE,
                      KnowledgeErrorCode.INDEX_BUILD_FAILED);
              assertThat(error.getMessage()).contains("测试 embedding 故障");
            });
    assertThat(fixture.pipeline().retainedFailureCount()).isZero();

    assertThat(fixture.store().listDocuments(kb.id())).hasSize(2);
    assertThat(fixture.store().findDocument(kb.id(), firstDocument.id())).isPresent();
    KnowledgeGeneration active = fixture.store().activeGeneration(kb.id()).orElseThrow();
    assertThat(active.id()).isEqualTo(second.id());
    assertThat(active.status()).isEqualTo(KnowledgeGenerationStatus.ACTIVE);
  }

  @Test
  @DisplayName("删除已切代但清理回调失败：awaitDeletion 仍抛异常，且不把 ACTIVE 代改成 FAILED")
  void deleteAfterActivationCallbackFailureStillPropagates() throws Exception {
    ControlledEmbeddingProvider provider = new ControlledEmbeddingProvider("gate", "v1", 8);
    KnowledgeTestSupport.Fixture fixture =
        KnowledgeTestSupport.fixtureWithProviders(temp, Map.of("gate", provider), WAIT);
    KnowledgeBase kb =
        KnowledgeTestSupport.createKnowledgeBase(fixture.backend(), "delete-callback-fail", "gate");
    ingest(fixture, kb.id(), "a.md", "# A\n\nalpha");
    ingest(fixture, kb.id(), "b.md", "# B\n\nbeta");
    KnowledgeDocument firstDocument =
        fixture.store().listDocuments(kb.id()).stream()
            .filter(document -> document.path().equals("a.md"))
            .findFirst()
            .orElseThrow();

    fixture.store().failNextDocumentDelete();
    KnowledgeGeneration deletion = fixture.pipeline().deleteDocument(kb.id(), firstDocument.id());
    awaitCondition(
        () ->
            !fixture.pipeline().hasPendingBuild(deletion.id())
                && fixture
                    .store()
                    .findGeneration(deletion.id())
                    .map(generation -> generation.status() == KnowledgeGenerationStatus.ACTIVE)
                    .orElse(false));

    assertThat(fixture.store().activeGeneration(kb.id()).orElseThrow().id())
        .isEqualTo(deletion.id());
    assertThat(fixture.store().listDocuments(kb.id())).hasSize(2);
    assertThatThrownBy(() -> fixture.pipeline().awaitDeletion(deletion.id()))
        .isInstanceOfSatisfying(
            KnowledgeException.class,
            error -> {
              assertThat(error.code()).isEqualTo(KnowledgeErrorCode.INDEX_BUILD_FAILED);
              assertThat(error.getMessage()).contains("测试删除回调故障");
            });
    assertThat(fixture.pipeline().retainedFailureCount()).isZero();
    assertThat(fixture.store().findGeneration(deletion.id()).orElseThrow().status())
        .isEqualTo(KnowledgeGenerationStatus.ACTIVE);
    assertThat(fixture.store().findDocument(kb.id(), firstDocument.id())).isPresent();
  }

  @Test
  @DisplayName("REST 摄取与普通重建失败只落 FAILED 代，不在内存中长期保留异常")
  void asynchronousBuildFailuresAreNotRetained() throws Exception {
    ControlledEmbeddingProvider provider = new ControlledEmbeddingProvider("gate", "v1", 8);
    KnowledgeTestSupport.Fixture fixture =
        KnowledgeTestSupport.fixtureWithProviders(temp, Map.of("gate", provider), WAIT);
    KnowledgeBase kb =
        KnowledgeTestSupport.createKnowledgeBase(fixture.backend(), "async-failures", "gate");

    provider.fail.set(true);
    KnowledgeIngestResult failedIngest =
        fixture
            .backend()
            .ingestBytes(
                kb.id(),
                "failed.md",
                "# Failed\n\nbody".getBytes(java.nio.charset.StandardCharsets.UTF_8));
    awaitBuildFinished(fixture, failedIngest.generationId());
    assertThat(fixture.pipeline().retainedFailureCount()).isZero();
    assertThat(fixture.pipeline().awaitGeneration(failedIngest.generationId()).status())
        .isEqualTo(KnowledgeGenerationStatus.FAILED);

    provider.fail.set(false);
    KnowledgeIngestResult activeIngest =
        fixture
            .backend()
            .ingestBytes(
                kb.id(),
                "active.md",
                "# Active\n\nbody".getBytes(java.nio.charset.StandardCharsets.UTF_8));
    awaitBuildFinished(fixture, activeIngest.generationId());

    provider.fail.set(true);
    KnowledgeGeneration failedRebuild = fixture.backend().rebuild(kb.id());
    awaitBuildFinished(fixture, failedRebuild.id());
    assertThat(fixture.pipeline().retainedFailureCount()).isZero();
    assertThat(fixture.pipeline().awaitGeneration(failedRebuild.id()).status())
        .isEqualTo(KnowledgeGenerationStatus.FAILED);
  }

  @Test
  @DisplayName("首次构建中删除：删除等待构建完成；ACTIVE 代永不被改成 FAILED")
  void deleteWaitsForFirstBuildAndNeverFailsActiveGeneration() throws Exception {
    ControlledEmbeddingProvider provider = new ControlledEmbeddingProvider("gate", "v1", 8);
    KnowledgeTestSupport.Fixture fixture =
        KnowledgeTestSupport.fixtureWithProviders(temp, Map.of("gate", provider), WAIT);
    KnowledgeBase kb =
        KnowledgeTestSupport.createKnowledgeBase(fixture.backend(), "delete-first", "gate");
    Path source = KnowledgeTestSupport.write(temp, "first.md", "# First\n\nbody");
    provider.blockNext();

    ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    try {
      Future<KnowledgeIngestResult> ingest =
          executor.submit(() -> fixture.backend().ingest(kb.id(), source));
      KnowledgeIngestResult result = ingest.get(WAIT.toSeconds(), TimeUnit.SECONDS);
      assertThat(provider.awaitEmbedding()).isTrue();

      Future<KnowledgeGeneration> deletion =
          executor.submit(() -> fixture.backend().deleteDocument(kb.id(), result.documentId()));
      assertThat(deletion.isDone()).isFalse();
      provider.releaseEmbedding();

      assertThat(deletion.get(WAIT.toSeconds(), TimeUnit.SECONDS)).isNotNull();
      assertThat(fixture.store().listDocuments(kb.id())).isEmpty();
      assertThat(fixture.store().listGenerations(kb.id()))
          .noneMatch(generation -> generation.status() == KnowledgeGenerationStatus.FAILED);
      KnowledgeGeneration active = fixture.store().activeGeneration(kb.id()).orElseThrow();
      assertThat(active.status()).isEqualTo(KnowledgeGenerationStatus.ACTIVE);
      fixture.store().markGenerationFailed(active.id(), "must-not-overwrite-active");
      assertThat(fixture.store().findGeneration(active.id()).orElseThrow().status())
          .isEqualTo(KnowledgeGenerationStatus.ACTIVE);
    } finally {
      provider.releaseEmbedding();
      executor.shutdownNow();
    }
  }

  @Test
  @DisplayName("删除知识库等待进行中的摄取完成，完成后不留下分块、向量或索引代")
  void deleteKnowledgeBaseWaitsForInFlightIngestAndLeavesNoOrphans() throws Exception {
    ControlledEmbeddingProvider provider = new ControlledEmbeddingProvider("gate", "v1", 8);
    KnowledgeTestSupport.Fixture fixture =
        KnowledgeTestSupport.fixtureWithProviders(temp, Map.of("gate", provider), WAIT);
    KnowledgeBase kb =
        KnowledgeTestSupport.createKnowledgeBase(fixture.backend(), "delete-kb-lock", "gate");
    Path source = KnowledgeTestSupport.write(temp, "locked.md", "# Locked\n\nbody");
    provider.blockNext();

    ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    try {
      Future<KnowledgeIngestResult> ingest =
          executor.submit(() -> fixture.backend().ingest(kb.id(), source));
      assertThat(provider.awaitEmbedding()).isTrue();
      List<String> generationIds =
          fixture.store().listGenerations(kb.id()).stream().map(KnowledgeGeneration::id).toList();

      Future<Boolean> deletion =
          executor.submit(
              () -> {
                fixture.backend().delete(kb.id());
                return Boolean.TRUE;
              });
      Thread.sleep(150L);
      assertThat(deletion.isDone()).isFalse();
      assertThat(fixture.store().findKnowledgeBase(kb.id())).isPresent();

      provider.releaseEmbedding();
      assertThat(ingest.get(WAIT.toSeconds(), TimeUnit.SECONDS).generationId()).isNotBlank();
      assertThat(deletion.get(WAIT.toSeconds(), TimeUnit.SECONDS)).isTrue();

      assertThat(fixture.store().findKnowledgeBase(kb.id())).isEmpty();
      assertThat(fixture.store().listDocuments(kb.id())).isEmpty();
      assertThat(fixture.store().listGenerations(kb.id())).isEmpty();
      for (String generationId : generationIds) {
        assertThat(fixture.store().listChunks(generationId)).isEmpty();
        assertThat(fixture.store().embeddingsCount(generationId)).isZero();
      }
    } finally {
      provider.releaseEmbedding();
      executor.shutdownNow();
    }
  }

  @Test
  @DisplayName("并发上传串行化：不发生 stale ACTIVE 覆盖，最终 ACTIVE 含全部文档")
  void concurrentIngestsDoNotLoseDocuments() throws Exception {
    ControlledEmbeddingProvider provider = new ControlledEmbeddingProvider("gate", "v1", 8);
    KnowledgeTestSupport.Fixture fixture =
        KnowledgeTestSupport.fixtureWithProviders(temp, Map.of("gate", provider), WAIT);
    KnowledgeBase kb =
        KnowledgeTestSupport.createKnowledgeBase(fixture.backend(), "concurrent", "gate");
    Path first = KnowledgeTestSupport.write(temp, "one.md", "# One\n\nalpha");
    Path second = KnowledgeTestSupport.write(temp, "two.md", "# Two\n\nbeta");
    provider.blockNext();

    ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    try {
      Future<KnowledgeIngestResult> firstIngest =
          executor.submit(() -> fixture.backend().ingest(kb.id(), first));
      assertThat(provider.awaitEmbedding()).isTrue();
      Future<KnowledgeIngestResult> secondIngest =
          executor.submit(() -> fixture.backend().ingest(kb.id(), second));

      provider.releaseEmbedding();
      KnowledgeIngestResult firstResult = firstIngest.get(WAIT.toSeconds(), TimeUnit.SECONDS);
      KnowledgeIngestResult secondResult = secondIngest.get(WAIT.toSeconds(), TimeUnit.SECONDS);
      KnowledgeGeneration finalGeneration =
          fixture.pipeline().awaitGeneration(secondResult.generationId());

      assertThat(finalGeneration.status()).isEqualTo(KnowledgeGenerationStatus.ACTIVE);
      assertThat(activeDocPaths(fixture, kb.id())).containsExactlyInAnyOrder("one.md", "two.md");
      assertGenerationNumbersUnique(fixture, kb.id());
      assertThat(firstResult.generationId()).isNotEqualTo(secondResult.generationId());
    } finally {
      provider.releaseEmbedding();
      executor.shutdownNow();
    }
  }

  @Test
  @DisplayName("上传与重建交错：重建基于上传完成后的 ACTIVE，不覆盖新文档")
  void interleavedIngestAndRebuildKeepNewDocument() throws Exception {
    ControlledEmbeddingProvider provider = new ControlledEmbeddingProvider("gate", "v1", 8);
    KnowledgeTestSupport.Fixture fixture =
        KnowledgeTestSupport.fixtureWithProviders(temp, Map.of("gate", provider), WAIT);
    KnowledgeBase kb =
        KnowledgeTestSupport.createKnowledgeBase(fixture.backend(), "interleaved", "gate");
    ingest(fixture, kb.id(), "base.md", "# Base\n\nalpha");
    Path next = KnowledgeTestSupport.write(temp, "next.md", "# Next\n\nbeta");
    provider.blockNext();

    ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    try {
      Future<KnowledgeIngestResult> ingest =
          executor.submit(() -> fixture.backend().ingest(kb.id(), next));
      assertThat(provider.awaitEmbedding()).isTrue();
      Future<KnowledgeGeneration> rebuild =
          executor.submit(() -> fixture.backend().rebuild(kb.id()));

      provider.releaseEmbedding();
      KnowledgeGeneration rebuilt = rebuild.get(WAIT.toSeconds(), TimeUnit.SECONDS);
      assertThat(ingest.get(WAIT.toSeconds(), TimeUnit.SECONDS).generationId()).isNotBlank();
      assertThat(fixture.pipeline().awaitGeneration(rebuilt.id()).status())
          .isEqualTo(KnowledgeGenerationStatus.ACTIVE);
      assertThat(activeDocPaths(fixture, kb.id())).containsExactlyInAnyOrder("base.md", "next.md");
      assertGenerationNumbersUnique(fixture, kb.id());
    } finally {
      provider.releaseEmbedding();
      executor.shutdownNow();
    }
  }

  @Test
  @DisplayName("FAILED 文档可用相同 SHA-256 重新上传并重新索引，不返回 deduplicated")
  void failedDocumentReuploadRetriesInsteadOfDeduplicating() throws Exception {
    ControlledEmbeddingProvider provider = new ControlledEmbeddingProvider("gate", "v1", 8);
    KnowledgeTestSupport.Fixture fixture =
        KnowledgeTestSupport.fixtureWithProviders(temp, Map.of("gate", provider), WAIT);
    KnowledgeBase kb =
        KnowledgeTestSupport.createKnowledgeBase(fixture.backend(), "retry-upload", "gate");
    Path source = KnowledgeTestSupport.write(temp, "retry.md", "# Retry\n\ncontent");
    provider.fail.set(true);

    KnowledgeIngestResult failed = fixture.backend().ingest(kb.id(), source);
    assertThat(fixture.pipeline().awaitGeneration(failed.generationId()).status())
        .isEqualTo(KnowledgeGenerationStatus.FAILED);
    assertThat(fixture.store().findDocument(kb.id(), failed.documentId()).orElseThrow().status())
        .isEqualTo(KnowledgeDocumentStatus.FAILED);

    provider.fail.set(false);
    KnowledgeIngestResult retried = fixture.backend().ingest(kb.id(), source);
    assertThat(retried.deduplicated()).isFalse();
    assertThat(retried.documentId()).isEqualTo(failed.documentId());
    assertThat(fixture.pipeline().awaitGeneration(retried.generationId()).status())
        .isEqualTo(KnowledgeGenerationStatus.ACTIVE);
    assertThat(fixture.store().findDocument(kb.id(), retried.documentId()).orElseThrow().status())
        .isEqualTo(KnowledgeDocumentStatus.INDEXED);
    assertThat(activeDocPaths(fixture, kb.id())).containsExactly("retry.md");
  }

  @Test
  @DisplayName("PUT 省略 embedding 字段保留原配置；显式修改则同步重建并切换 ACTIVE")
  void updatePreservesOmittedEmbeddingSettingsAndRebuildsOnChange() throws Exception {
    CountingEmbeddingProvider alpha = new CountingEmbeddingProvider("alpha", "model-alpha", 8);
    CountingEmbeddingProvider beta = new CountingEmbeddingProvider("beta", "model-beta", 8);
    KnowledgeTestSupport.Fixture fixture =
        KnowledgeTestSupport.fixtureWithProviders(temp, Map.of("alpha", alpha, "beta", beta), WAIT);
    KnowledgeBase created =
        fixture
            .backend()
            .create(
                new KnowledgeCreateRequest(
                    null, "embedding-update", null, "alpha", "model-alpha", 8, 120, 20));
    KnowledgeGeneration before = ingest(fixture, created.id(), "doc.md", "# Doc\n\nbody");

    KnowledgeBase omitted =
        fixture
            .backend()
            .update(
                created.id(),
                new KnowledgeCreateRequest(
                    null, null, "new description", null, null, null, null, null));
    assertThat(omitted.embeddingProvider()).isEqualTo("alpha");
    assertThat(omitted.embeddingModel()).isEqualTo("model-alpha");
    assertThat(omitted.embeddingDim()).isEqualTo(8);
    assertThat(omitted.description()).isEqualTo("new description");
    assertThat(fixture.store().activeGeneration(created.id()).orElseThrow().id())
        .isEqualTo(before.id());

    int betaCallsBefore = beta.embedCalls.get();
    KnowledgeBase changed =
        fixture
            .backend()
            .update(
                created.id(),
                new KnowledgeCreateRequest(null, null, null, "beta", "model-beta", 8, null, null));
    KnowledgeGeneration active = fixture.store().activeGeneration(created.id()).orElseThrow();
    assertThat(changed.embeddingProvider()).isEqualTo("beta");
    assertThat(changed.embeddingModel()).isEqualTo("model-beta");
    assertThat(active.id()).isNotEqualTo(before.id());
    assertThat(active.status()).isEqualTo(KnowledgeGenerationStatus.ACTIVE);
    assertThat(beta.embedCalls.get()).isGreaterThan(betaCallsBefore);
  }

  @Test
  @DisplayName("embedding 更新失败不覆盖并发推进的 ACTIVE 代与元数据")
  void failedEmbeddingUpdateDoesNotClobberConcurrentState() throws Exception {
    CountingEmbeddingProvider alpha = new CountingEmbeddingProvider("alpha", "model-alpha", 8);
    ControlledEmbeddingProvider beta = new ControlledEmbeddingProvider("beta", "model-beta", 8);
    KnowledgeTestSupport.Fixture fixture =
        KnowledgeTestSupport.fixtureWithProviders(temp, Map.of("alpha", alpha, "beta", beta), WAIT);
    KnowledgeBase kb =
        fixture
            .backend()
            .create(
                new KnowledgeCreateRequest(
                    null, "atomic-update", "original", "alpha", "model-alpha", 8, 120, 20));
    KnowledgeGeneration initial = ingest(fixture, kb.id(), "doc.md", "# Doc\n\nbody");
    KnowledgeGeneration concurrent = fixture.store().createGeneration(kb.id(), 8);
    fixture.store().markGenerationReady(concurrent.id(), 0, 0, 8);

    beta.fail.set(true);
    beta.blockNext();
    ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    Future<KnowledgeBase> update =
        executor.submit(
            () ->
                fixture
                    .backend()
                    .update(
                        kb.id(),
                        new KnowledgeCreateRequest(
                            null,
                            "requested-name",
                            "requested-description",
                            "beta",
                            "model-beta",
                            8,
                            300,
                            40)));
    try {
      assertThat(beta.awaitEmbedding()).isTrue();

      fixture.store().activateGeneration(kb.id(), concurrent.id(), initial.id());
      KnowledgeBase latest = fixture.store().findKnowledgeBase(kb.id()).orElseThrow();
      fixture
          .store()
          .updateKnowledgeBaseMetadata(
              new KnowledgeBase(
                  latest.id(),
                  "concurrent-name",
                  latest.description(),
                  latest.embeddingProvider(),
                  latest.embeddingModel(),
                  latest.embeddingDim(),
                  latest.chunkSize(),
                  latest.chunkOverlap(),
                  latest.activeGenerationId(),
                  latest.status(),
                  latest.createdAt(),
                  java.time.Instant.now()));
    } finally {
      beta.releaseEmbedding();
    }

    try {
      Throwable thrown = catchThrowable(() -> update.get(WAIT.toSeconds(), TimeUnit.SECONDS));
      assertThat(thrown).isInstanceOf(ExecutionException.class);
      assertThat(thrown.getCause())
          .isInstanceOfSatisfying(
              KnowledgeException.class,
              error ->
                  assertThat(error.code()).isEqualTo(KnowledgeErrorCode.EMBEDDING_UNAVAILABLE));
    } finally {
      executor.shutdownNow();
    }

    KnowledgeBase current = fixture.store().findKnowledgeBase(kb.id()).orElseThrow();
    assertThat(current.activeGenerationId()).isEqualTo(concurrent.id());
    assertThat(fixture.store().activeGeneration(kb.id()).orElseThrow().id())
        .isEqualTo(concurrent.id());
    assertThat(current.name()).isEqualTo("concurrent-name");
    assertThat(current.description()).isEqualTo("original");
    assertThat(current.chunkSize()).isEqualTo(120);
    assertThat(current.chunkOverlap()).isEqualTo(20);
    assertThat(current.embeddingProvider()).isEqualTo("alpha");
    assertThat(current.embeddingModel()).isEqualTo("model-alpha");
    assertThat(current.embeddingDim()).isEqualTo(8);
    assertThat(fixture.pipeline().retainedFailureCount()).isZero();
  }

  private static KnowledgeGeneration ingest(
      KnowledgeTestSupport.Fixture fixture, String kbId, String name, String content)
      throws IOException {
    KnowledgeIngestResult result =
        fixture.backend().ingest(kbId, KnowledgeTestSupport.write(fixture.root(), name, content));
    return fixture.pipeline().awaitGeneration(result.generationId());
  }

  private static Set<String> activeDocPaths(KnowledgeTestSupport.Fixture fixture, String kbId) {
    KnowledgeGeneration active = fixture.store().activeGeneration(kbId).orElseThrow();
    return fixture.store().listChunks(active.id()).stream()
        .map(chunk -> chunk.docPath())
        .collect(Collectors.toSet());
  }

  private static void awaitCondition(BooleanSupplier condition) throws InterruptedException {
    long deadline = System.nanoTime() + WAIT.toNanos();
    while (!condition.getAsBoolean()) {
      if (System.nanoTime() >= deadline) {
        throw new AssertionError("等待条件超时");
      }
      Thread.sleep(10L);
    }
  }

  private static void awaitBuildFinished(KnowledgeTestSupport.Fixture fixture, String generationId)
      throws InterruptedException {
    awaitCondition(
        () ->
            !fixture.pipeline().hasPendingBuild(generationId)
                && fixture
                    .store()
                    .findGeneration(generationId)
                    .map(
                        generation ->
                            generation.status() != KnowledgeGenerationStatus.BUILDING
                                && generation.status() != KnowledgeGenerationStatus.READY)
                    .orElse(false));
  }

  private static void assertGenerationNumbersUnique(
      KnowledgeTestSupport.Fixture fixture, String kbId) {
    List<Long> numbers =
        fixture.store().listGenerations(kbId).stream()
            .map(KnowledgeGeneration::generationNo)
            .toList();
    assertThat(numbers).doesNotHaveDuplicates();
  }

  private static final class CountingEmbeddingProvider implements EmbeddingProvider {
    private final MockEmbeddingProvider delegate;
    private final AtomicInteger embedCalls = new AtomicInteger();

    private CountingEmbeddingProvider(String name, String model, int dimension) {
      this.delegate = new MockEmbeddingProvider(name, model, dimension);
    }

    @Override
    public String name() {
      return delegate.name();
    }

    @Override
    public String model() {
      return delegate.model();
    }

    @Override
    public int dimension() {
      return delegate.dimension();
    }

    @Override
    public EmbeddingVector embed(String text) {
      embedCalls.incrementAndGet();
      return delegate.embed(text);
    }
  }

  private static final class ControlledEmbeddingProvider implements EmbeddingProvider {
    private final MockEmbeddingProvider delegate;
    private final AtomicBoolean fail = new AtomicBoolean();
    private final AtomicBoolean blockOnce = new AtomicBoolean();
    private volatile CountDownLatch entered = new CountDownLatch(0);
    private volatile CountDownLatch release = new CountDownLatch(0);

    private ControlledEmbeddingProvider(String name, String model, int dimension) {
      this.delegate = new MockEmbeddingProvider(name, model, dimension);
    }

    private void blockNext() {
      entered = new CountDownLatch(1);
      release = new CountDownLatch(1);
      blockOnce.set(true);
    }

    private boolean awaitEmbedding() throws InterruptedException {
      return entered.await(WAIT.toSeconds(), TimeUnit.SECONDS);
    }

    private void releaseEmbedding() {
      release.countDown();
    }

    @Override
    public String name() {
      return delegate.name();
    }

    @Override
    public String model() {
      return delegate.model();
    }

    @Override
    public int dimension() {
      return delegate.dimension();
    }

    @Override
    public EmbeddingVector embed(String text) {
      if (blockOnce.compareAndSet(true, false)) {
        entered.countDown();
        try {
          release.await(WAIT.toSeconds(), TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
          Thread.currentThread().interrupt();
          throw new KnowledgeException(
              KnowledgeErrorCode.EMBEDDING_UNAVAILABLE, "测试 embedding 被中断", true, interrupted);
        }
      }
      if (fail.get()) {
        throw new KnowledgeException(
            KnowledgeErrorCode.EMBEDDING_UNAVAILABLE, "测试 embedding 故障", true);
      }
      return delegate.embed(text);
    }
  }
}
