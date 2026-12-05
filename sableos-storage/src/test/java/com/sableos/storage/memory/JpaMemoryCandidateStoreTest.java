package com.sableos.storage.memory;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.memory.CandidateStatus;
import com.sableos.core.memory.CandidateWriteStage;
import com.sableos.core.memory.MemoryCandidate;
import com.sableos.core.memory.MemoryCategory;
import com.sableos.core.memory.MemoryFactScope;
import com.sableos.storage.StorageTestApplication;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** 027：V15 迁移实测、候选条件 CAS、关联键唯一约束与遗留 WRITING 扫描。 */
@SpringBootTest(classes = StorageTestApplication.class)
class JpaMemoryCandidateStoreTest {

  private static final String DB_URL = "jdbc:sqlite:" + tempDbPath();
  private static final Instant NOW = Instant.parse("2026-12-03T04:00:00Z");

  @DynamicPropertySource
  static void overrideDatasource(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", () -> DB_URL);
    registry.add(
        "spring.jpa.database-platform", () -> "org.hibernate.community.dialect.SQLiteDialect");
    registry.add("spring.flyway.locations", () -> "classpath:db/migration/{vendor}");
    registry.add(
        "spring.jpa.properties.hibernate.type.preferred_instant_jdbc_type", () -> "TIMESTAMP");
  }

  private static String tempDbPath() {
    try {
      Path path = Files.createTempFile("sableos-memory-candidate-", ".db");
      path.toFile().deleteOnExit();
      return path.toAbsolutePath().toString();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  @Autowired private JpaMemoryCandidateStore store;
  @Autowired private MemoryCandidateRepository candidateRepository;
  @Autowired private MemoryEntryRepository entryRepository;
  @Autowired private JdbcTemplate jdbcTemplate;

  @BeforeEach
  void clean() {
    candidateRepository.deleteAll();
    entryRepository.deleteAll();
  }

  @Test
  @DisplayName("V15 迁移已应用：memory_entries 扩列 + memory_candidates 建表")
  void migrationApplied() {
    List<String> versions =
        jdbcTemplate.queryForList(
            "select version from flyway_schema_history order by installed_rank", String.class);
    assertThat(versions).contains("15");
    List<String> entryColumns =
        jdbcTemplate.queryForList("pragma table_info(memory_entries)").stream()
            .map(row -> String.valueOf(row.get("name")))
            .toList();
    assertThat(entryColumns)
        .contains(
            "source_run_id",
            "source_session_id",
            "category",
            "expires_at",
            "invalidated_at",
            "invalidated_by",
            "correlation_id");
    List<String> candidateColumns =
        jdbcTemplate.queryForList("pragma table_info(memory_candidates)").stream()
            .map(row -> String.valueOf(row.get("name")))
            .toList();
    assertThat(candidateColumns)
        .contains("profile_name", "fact_summary", "status", "write_stage", "correlation_id");
  }

  @Test
  @DisplayName("插入后按 Agent 隔离查询")
  void insertAndFindByProfile() {
    store.insert(candidate("mc_1", "alpha", CandidateStatus.PENDING, CandidateWriteStage.NONE));

    assertThat(store.findByProfileAndId("alpha", "mc_1")).isPresent();
    assertThat(store.findByProfileAndId("beta", "mc_1")).isEmpty();
    assertThat(store.findById("mc_1")).isPresent();
  }

  @Test
  @DisplayName("PENDING -> WRITING 条件 CAS 仅首次生效")
  void claimForWrite_onlyOnce() {
    store.insert(candidate("mc_1", "alpha", CandidateStatus.PENDING, CandidateWriteStage.NONE));

    boolean first =
        store.claimForWrite(
            "mc_1",
            MemoryFactScope.CORE,
            "内容",
            MemoryCategory.CONVENTION,
            null,
            "fp-1",
            "cid-1",
            "admin-1",
            NOW);
    boolean second =
        store.claimForWrite(
            "mc_1",
            MemoryFactScope.CORE,
            "内容",
            MemoryCategory.CONVENTION,
            null,
            "fp-1",
            "cid-1",
            "admin-1",
            NOW);

    assertThat(first).isTrue();
    assertThat(second).isFalse();
    MemoryCandidate stored = store.findById("mc_1").orElseThrow();
    assertThat(stored.status()).isEqualTo(CandidateStatus.WRITING);
    assertThat(stored.writeStage()).isEqualTo(CandidateWriteStage.PRE_SUBMIT);
    assertThat(stored.attemptCount()).isEqualTo(1);
    assertThat(stored.correlationId()).isEqualTo("cid-1");
    assertThat(stored.targetScope()).isEqualTo(MemoryFactScope.CORE);
  }

  @Test
  @DisplayName("markSubmitting / markApproved 推进并固化 writtenEntryId")
  void fullApprovalFlow() {
    store.insert(candidate("mc_1", "alpha", CandidateStatus.PENDING, CandidateWriteStage.NONE));
    store.claimForWrite(
        "mc_1",
        MemoryFactScope.CORE,
        "内容",
        MemoryCategory.FACT,
        null,
        "fp-1",
        "cid-1",
        "admin-1",
        NOW);
    assertThat(store.markSubmitting("mc_1", NOW)).isTrue();
    assertThat(store.markApproved("mc_1", CandidateWriteStage.CONFIRMED, "101", null, NOW))
        .isTrue();

    MemoryCandidate stored = store.findById("mc_1").orElseThrow();
    assertThat(stored.status()).isEqualTo(CandidateStatus.APPROVED);
    assertThat(stored.writeStage()).isEqualTo(CandidateWriteStage.CONFIRMED);
    assertThat(stored.writtenEntryId()).isEqualTo("101");
  }

  @Test
  @DisplayName("提交前回退 PENDING(FAILED_RETRYABLE)，之后可重新 claim")
  void rollbackToRetryablePending() {
    store.insert(candidate("mc_1", "alpha", CandidateStatus.PENDING, CandidateWriteStage.NONE));
    store.claimForWrite(
        "mc_1",
        MemoryFactScope.CORE,
        "内容",
        MemoryCategory.FACT,
        null,
        "fp-1",
        "cid-1",
        "admin-1",
        NOW);

    assertThat(store.rollbackToRetryablePending("mc_1", "连接被拒", NOW)).isTrue();
    MemoryCandidate rolledBack = store.findById("mc_1").orElseThrow();
    assertThat(rolledBack.status()).isEqualTo(CandidateStatus.PENDING);
    assertThat(rolledBack.writeStage()).isEqualTo(CandidateWriteStage.FAILED_RETRYABLE);

    assertThat(
            store.claimForWrite(
                "mc_1",
                MemoryFactScope.CORE,
                "内容",
                MemoryCategory.FACT,
                null,
                "fp-1",
                "cid-1",
                "admin-1",
                NOW))
        .isTrue();
    assertThat(store.findById("mc_1").orElseThrow().attemptCount()).isEqualTo(2);
  }

  @Test
  @DisplayName("待对账 -> 仅 NOT_FOUND 允许 reclaim；探针不可知时保持原态")
  void pendingReconciliationAndReclaim() {
    store.insert(candidate("mc_1", "alpha", CandidateStatus.PENDING, CandidateWriteStage.NONE));
    store.claimForWrite(
        "mc_1",
        MemoryFactScope.CORE,
        "内容",
        MemoryCategory.FACT,
        null,
        "fp-1",
        "cid-1",
        "admin-1",
        NOW);
    store.markSubmitting("mc_1", NOW);
    assertThat(store.markPendingReconciliation("mc_1", "TIMEOUT", NOW)).isTrue();

    assertThat(store.recordReconciliationIndeterminate("mc_1", "分页截断", NOW)).isTrue();
    MemoryCandidate stuck = store.findById("mc_1").orElseThrow();
    assertThat(stuck.status()).isEqualTo(CandidateStatus.PENDING_RECONCILIATION);
    assertThat(stuck.statusReason()).isEqualTo("分页截断");

    assertThat(store.reclaimFromReconciliation("mc_1", "admin-1", NOW)).isTrue();
    assertThat(store.findById("mc_1").orElseThrow().status()).isEqualTo(CandidateStatus.WRITING);
  }

  @Test
  @DisplayName("已到期 PENDING 被条件切为 EXPIRED")
  void expirePendingBefore() {
    store.insert(
        candidate(
            "mc_expired",
            "alpha",
            CandidateStatus.PENDING,
            CandidateWriteStage.NONE,
            NOW.minus(1, ChronoUnit.DAYS)));
    store.insert(candidate("mc_fresh", "alpha", CandidateStatus.PENDING, CandidateWriteStage.NONE));

    int expired = store.expirePendingBefore(NOW);

    assertThat(expired).isEqualTo(1);
    assertThat(store.findById("mc_expired").orElseThrow().status())
        .isEqualTo(CandidateStatus.EXPIRED);
    assertThat(store.findById("mc_fresh").orElseThrow().status())
        .isEqualTo(CandidateStatus.PENDING);
  }

  @Test
  @DisplayName("markRejected 零后端写入且重复拒绝幂等返回")
  void markRejected_once() {
    store.insert(candidate("mc_1", "alpha", CandidateStatus.PENDING, CandidateWriteStage.NONE));
    assertThat(store.markRejected("mc_1", "admin-1", "一次性请求", NOW)).isTrue();
    assertThat(store.markRejected("mc_1", "admin-1", "一次性请求", NOW)).isFalse();
    assertThat(store.findById("mc_1").orElseThrow().status()).isEqualTo(CandidateStatus.REJECTED);
  }

  @Test
  @DisplayName("遗留 WRITING / PENDING_RECONCILIATION 被启动扫描捞出")
  void findUnfinishedWrites() {
    store.insert(
        candidate("mc_writing", "alpha", CandidateStatus.WRITING, CandidateWriteStage.SUBMITTING));
    store.insert(
        candidate(
            "mc_pending_rec",
            "alpha",
            CandidateStatus.PENDING_RECONCILIATION,
            CandidateWriteStage.AMBIGUOUS));
    store.insert(
        candidate("mc_done", "alpha", CandidateStatus.APPROVED, CandidateWriteStage.CONFIRMED));

    List<MemoryCandidate> unfinished = store.findUnfinishedWrites();

    assertThat(unfinished)
        .extracting(MemoryCandidate::id)
        .containsExactlyInAnyOrder("mc_writing", "mc_pending_rec");
  }

  private static MemoryCandidate candidate(
      String id, String profileName, CandidateStatus status, CandidateWriteStage stage) {
    return candidate(id, profileName, status, stage, null);
  }

  private static MemoryCandidate candidate(
      String id,
      String profileName,
      CandidateStatus status,
      CandidateWriteStage stage,
      Instant expiresAt) {
    return new MemoryCandidate(
        id,
        profileName,
        "run-1",
        "web:u1:" + profileName,
        "u1",
        "protected",
        null,
        null,
        "统一使用 ReentrantLock",
        null,
        MemoryCategory.CONVENTION,
        MemoryFactScope.CORE,
        null,
        "fp-" + id,
        null,
        status,
        stage,
        null,
        false,
        null,
        0,
        null,
        expiresAt,
        null,
        null,
        NOW,
        NOW);
  }
}
