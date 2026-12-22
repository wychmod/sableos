package com.sableos.storage.knowledge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sableos.core.knowledge.ChunkStore.EmbeddingConfiguration;
import com.sableos.core.knowledge.KnowledgeBase;
import com.sableos.core.knowledge.KnowledgeBaseStatus;
import com.sableos.core.knowledge.KnowledgeErrorCode;
import com.sableos.core.knowledge.KnowledgeException;
import com.sableos.core.knowledge.KnowledgeGeneration;
import com.sableos.core.knowledge.KnowledgeGenerationStatus;
import com.sableos.storage.StorageTestApplication;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementSetter;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** 063 存储层并发契约：ACTIVE 失败守卫、CAS 切代与并发代编号分配。 */
@SpringBootTest(classes = StorageTestApplication.class)
class JdbcKnowledgeChunkStoreTest {

  private static final String DB_URL = "jdbc:sqlite:" + tempDbPath();
  private static final Instant NOW = Instant.parse("2026-12-23T00:00:00Z");

  @DynamicPropertySource
  static void overrideDatasource(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", () -> DB_URL);
    registry.add(
        "spring.jpa.database-platform", () -> "org.hibernate.community.dialect.SQLiteDialect");
    registry.add("spring.flyway.locations", () -> "classpath:db/migration/{vendor}");
    registry.add("spring.datasource.hikari.data-source-properties.journal_mode", () -> "WAL");
    registry.add("spring.datasource.hikari.data-source-properties.busy_timeout", () -> "5000");
    registry.add(
        "spring.jpa.properties.hibernate.type.preferred_instant_jdbc_type", () -> "TIMESTAMP");
  }

  @Autowired private JdbcKnowledgeChunkStore store;
  @Autowired private KnowledgeBaseRepository knowledgeBases;
  @Autowired private KnowledgeGenerationRepository generations;
  @Autowired private KnowledgeDocumentRepository documents;
  @Autowired private KnowledgeChunkRepository chunks;
  @Autowired private KnowledgeEmbeddingRepository embeddings;
  @Autowired private JdbcTemplate jdbc;

  @Test
  @DisplayName("markGenerationFailed 对 ACTIVE 代是 no-op")
  void markFailedNeverTurnsActiveGenerationFailed() {
    String kbId = "kb_active_guard";
    store.createKnowledgeBase(base(kbId, "active-guard"));
    KnowledgeGeneration active = ready(kbId, null);
    store.activateGeneration(kbId, active.id(), null);

    store.markGenerationFailed(active.id(), "must-not-overwrite-active");

    KnowledgeGeneration unchanged = store.findGeneration(active.id()).orElseThrow();
    assertThat(unchanged.status()).isEqualTo(KnowledgeGenerationStatus.ACTIVE);
    assertThat(unchanged.errorSummary()).isNull();
  }

  @Test
  @DisplayName("metadata 更新不写 embedding 配置与 ACTIVE 代指针")
  void metadataUpdatePreservesEmbeddingAndActivePointer() {
    String kbId = "kb_metadata_only";
    store.createKnowledgeBase(
        new KnowledgeBase(
            kbId,
            "metadata-only",
            "old",
            "alpha",
            "model-alpha",
            8,
            800,
            120,
            null,
            KnowledgeBaseStatus.READY,
            NOW,
            NOW));
    KnowledgeGeneration active = ready(kbId, 8);
    store.activateGeneration(kbId, active.id(), null);

    store.updateKnowledgeBaseMetadata(
        new KnowledgeBase(
            kbId,
            "metadata-renamed",
            "new",
            "beta",
            "model-beta",
            16,
            900,
            100,
            "stale-generation",
            KnowledgeBaseStatus.READY,
            NOW,
            NOW.plusSeconds(1)));

    KnowledgeBase current = store.findKnowledgeBase(kbId).orElseThrow();
    assertThat(current.name()).isEqualTo("metadata-renamed");
    assertThat(current.description()).isEqualTo("new");
    assertThat(current.chunkSize()).isEqualTo(900);
    assertThat(current.chunkOverlap()).isEqualTo(100);
    assertThat(current.embeddingProvider()).isEqualTo("alpha");
    assertThat(current.embeddingModel()).isEqualTo("model-alpha");
    assertThat(current.embeddingDim()).isEqualTo(8);
    assertThat(current.activeGenerationId()).isEqualTo(active.id());
  }

  @Test
  @DisplayName("metadata 回滚按字段恢复，不覆盖并发改名、embedding 或 ACTIVE 代")
  void metadataRollbackRestoresOnlyFieldsStillHoldingAppliedValues() {
    String kbId = "kb_metadata_rollback";
    KnowledgeBase previous =
        new KnowledgeBase(
            kbId,
            "rollback-original",
            "original-description",
            "alpha",
            "model-alpha",
            8,
            800,
            120,
            null,
            KnowledgeBaseStatus.READY,
            NOW,
            NOW);
    store.createKnowledgeBase(previous);
    KnowledgeGeneration active = ready(kbId, 8);
    store.activateGeneration(kbId, active.id(), null);
    KnowledgeBase applied =
        new KnowledgeBase(
            kbId,
            "rollback-applied",
            "applied-description",
            "beta",
            "model-beta",
            16,
            900,
            100,
            active.id(),
            KnowledgeBaseStatus.READY,
            NOW,
            NOW.plusSeconds(1));

    store.updateKnowledgeBaseMetadata(applied);
    store.updateKnowledgeBaseMetadata(
        new KnowledgeBase(
            kbId,
            "concurrent-name",
            applied.description(),
            applied.embeddingProvider(),
            applied.embeddingModel(),
            applied.embeddingDim(),
            applied.chunkSize(),
            applied.chunkOverlap(),
            applied.activeGenerationId(),
            applied.status(),
            applied.createdAt(),
            NOW.plusSeconds(2)));

    assertThat(store.restoreMetadataIfUnchanged(kbId, applied, previous, NOW.plusSeconds(3)))
        .isTrue();

    KnowledgeBase current = store.findKnowledgeBase(kbId).orElseThrow();
    assertThat(current.name()).isEqualTo("concurrent-name");
    assertThat(current.description()).isEqualTo("original-description");
    assertThat(current.chunkSize()).isEqualTo(800);
    assertThat(current.chunkOverlap()).isEqualTo(120);
    assertThat(current.embeddingProvider()).isEqualTo("alpha");
    assertThat(current.embeddingModel()).isEqualTo("model-alpha");
    assertThat(current.embeddingDim()).isEqualTo(8);
    assertThat(current.activeGenerationId()).isEqualTo(active.id());
  }

  @Test
  @DisplayName("embedding CAS 只改 embedding 三列，不覆盖 ACTIVE 代与名称")
  void embeddingCasPreservesActivePointerAndMetadata() {
    String kbId = "kb_embedding_cas";
    store.createKnowledgeBase(
        new KnowledgeBase(
            kbId,
            "embedding-cas",
            "keep",
            "alpha",
            "model-alpha",
            8,
            800,
            120,
            null,
            KnowledgeBaseStatus.READY,
            NOW,
            NOW));
    KnowledgeGeneration active = ready(kbId, 8);
    store.activateGeneration(kbId, active.id(), null);

    boolean changed =
        store.compareAndSetEmbedding(
            kbId,
            new EmbeddingConfiguration("alpha", "model-alpha", 8),
            new EmbeddingConfiguration("beta", "model-beta", 16),
            NOW.plusSeconds(1));

    assertThat(changed).isTrue();
    KnowledgeBase current = store.findKnowledgeBase(kbId).orElseThrow();
    assertThat(current.name()).isEqualTo("embedding-cas");
    assertThat(current.description()).isEqualTo("keep");
    assertThat(current.activeGenerationId()).isEqualTo(active.id());
    assertThat(current.embeddingProvider()).isEqualTo("beta");
    assertThat(current.embeddingModel()).isEqualTo("model-beta");
    assertThat(current.embeddingDim()).isEqualTo(16);

    assertThat(
            store.compareAndSetEmbedding(
                kbId,
                new EmbeddingConfiguration("alpha", "model-alpha", 8),
                new EmbeddingConfiguration("gamma", "model-gamma", 32),
                NOW.plusSeconds(2)))
        .isFalse();
    assertThat(store.findKnowledgeBase(kbId).orElseThrow().embeddingProvider()).isEqualTo("beta");
  }

  @Test
  @DisplayName("embedding CAS 支持空配置到已配置的条件更新")
  void embeddingCasHandlesNullExpectedConfiguration() {
    String kbId = "kb_embedding_null_cas";
    store.createKnowledgeBase(base(kbId, "embedding-null-cas"));

    boolean changed =
        store.compareAndSetEmbedding(
            kbId,
            new EmbeddingConfiguration(null, null, null),
            new EmbeddingConfiguration("alpha", "model-alpha", 8),
            NOW.plusSeconds(1));

    assertThat(changed).isTrue();
    KnowledgeBase current = store.findKnowledgeBase(kbId).orElseThrow();
    assertThat(current.embeddingProvider()).isEqualTo("alpha");
    assertThat(current.embeddingModel()).isEqualTo("model-alpha");
    assertThat(current.embeddingDim()).isEqualTo(8);
  }

  @Test
  @DisplayName("激活 CAS 拒绝 stale expected ACTIVE，旧代与指针保持不变")
  void activationCasRejectsStaleExpectedGeneration() {
    String kbId = "kb_cas";
    store.createKnowledgeBase(base(kbId, "cas"));
    KnowledgeGeneration first = ready(kbId, null);
    store.activateGeneration(kbId, first.id(), null);
    KnowledgeGeneration second = ready(kbId, null);

    assertThatThrownBy(() -> store.activateGeneration(kbId, second.id(), null))
        .isInstanceOfSatisfying(
            KnowledgeException.class,
            error -> assertThat(error.code()).isEqualTo(KnowledgeErrorCode.INDEX_BUILD_FAILED));

    assertThat(store.activeGeneration(kbId).orElseThrow().id()).isEqualTo(first.id());
    assertThat(store.findGeneration(first.id()).orElseThrow().status())
        .isEqualTo(KnowledgeGenerationStatus.ACTIVE);
    assertThat(store.findGeneration(second.id()).orElseThrow().status())
        .isEqualTo(KnowledgeGenerationStatus.READY);
  }

  @Test
  @DisplayName("FTS 与 LIKE 都因数据库错误失败时，keywordSearch 抛 SEARCH_FAILED 而不是空命中")
  void keywordSearchPropagatesLikeFallbackDatabaseFailure() {
    JdbcTemplate failing =
        new JdbcTemplate(jdbc.getDataSource()) {
          @Override
          public <T> List<T> query(String sql, Object[] args, RowMapper<T> rowMapper) {
            throw new DataAccessResourceFailureException("forced keyword failure");
          }

          @Override
          public <T> List<T> query(
              String sql, PreparedStatementSetter pss, RowMapper<T> rowMapper) {
            throw new DataAccessResourceFailureException("forced keyword failure");
          }
        };
    JdbcKnowledgeChunkStore failingStore =
        new JdbcKnowledgeChunkStore(
            knowledgeBases, generations, documents, chunks, embeddings, failing);

    assertThatThrownBy(() -> failingStore.keywordSearch("kb_search_fail", "alpha", 5))
        .isInstanceOfSatisfying(
            KnowledgeException.class,
            error -> assertThat(error.code()).isEqualTo(KnowledgeErrorCode.SEARCH_FAILED));
  }

  @Test
  @DisplayName("并发分配 generation_no 不触发 uk_knowledge_generations_kb_no")
  void concurrentGenerationAllocationIsSafe() throws Exception {
    String kbId = "kb_generation_concurrency";
    store.createKnowledgeBase(base(kbId, "generation-concurrency"));
    int tasks = 24;
    CountDownLatch start = new CountDownLatch(1);
    ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    try {
      List<Future<KnowledgeGeneration>> futures = new ArrayList<>(tasks);
      for (int index = 0; index < tasks; index++) {
        futures.add(
            executor.submit(
                () -> {
                  start.await();
                  return store.createGeneration(kbId, 8);
                }));
      }
      start.countDown();

      List<Long> numbers = new ArrayList<>(tasks);
      for (Future<KnowledgeGeneration> future : futures) {
        numbers.add(future.get(10L, TimeUnit.SECONDS).generationNo());
      }
      assertThat(numbers).doesNotHaveDuplicates().hasSize(tasks);
    } finally {
      executor.shutdownNow();
    }
  }

  private KnowledgeGeneration ready(String kbId, Integer embeddingDim) {
    KnowledgeGeneration generation = store.createGeneration(kbId, embeddingDim);
    store.markGenerationReady(generation.id(), 0, 0, embeddingDim);
    return store.findGeneration(generation.id()).orElseThrow();
  }

  private static KnowledgeBase base(String id, String name) {
    return new KnowledgeBase(
        id, name, null, null, null, null, 800, 120, null, KnowledgeBaseStatus.READY, NOW, NOW);
  }

  private static String tempDbPath() {
    try {
      Path path = Files.createTempFile("sableos-knowledge-store-", ".db");
      path.toFile().deleteOnExit();
      return path.toAbsolutePath().toString();
    } catch (IOException error) {
      throw new UncheckedIOException(error);
    }
  }
}
