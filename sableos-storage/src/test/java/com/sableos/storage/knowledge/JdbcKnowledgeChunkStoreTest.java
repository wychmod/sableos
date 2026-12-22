package com.sableos.storage.knowledge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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
