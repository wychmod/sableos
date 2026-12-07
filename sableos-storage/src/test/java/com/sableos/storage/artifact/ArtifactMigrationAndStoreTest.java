package com.sableos.storage.artifact;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sableos.core.artifact.ArtifactAvailability;
import com.sableos.core.artifact.ArtifactCategory;
import com.sableos.core.artifact.ArtifactConflictException;
import com.sableos.core.artifact.ArtifactNotFoundException;
import com.sableos.core.artifact.ArtifactObjectState;
import com.sableos.core.artifact.ArtifactReference;
import com.sableos.core.artifact.ArtifactRetentionPolicy;
import com.sableos.core.artifact.ArtifactStatus;
import com.sableos.core.artifact.ArtifactStore;
import com.sableos.core.artifact.CleanupItemState;
import com.sableos.core.artifact.CleanupRunStatus;
import com.sableos.core.artifact.ReferenceKind;
import com.sableos.core.artifact.TemporaryArtifact;
import com.sableos.storage.StorageTestApplication;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 034 / TC-034-01~04 的持久化层证据：Flyway V20 四表、登记往返、版本互斥、批次幂等与结算。
 *
 * <p>用真实 SQLite 文件启动仅存储上下文；文件 I/O 与 HTTP 由 {@code ArtifactRetentionIT} 覆盖。
 */
class ArtifactMigrationAndStoreTest {

  private static final Instant NOW = Instant.parse("2026-06-01T00:00:00Z");
  private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
  private static final String WORKSPACE = "ws-034-test";
  private static final String RUN_ID = "run-034";

  @TempDir static Path tempDir;

  private static final java.util.concurrent.atomic.AtomicInteger DB_SEQ =
      new java.util.concurrent.atomic.AtomicInteger();

  private ConfigurableApplicationContext context;

  @AfterEach
  void closeContext() {
    if (context != null) {
      context.close();
      context = null;
    }
  }

  private JpaArtifactStore store() {
    context =
        new SpringApplicationBuilder(StorageTestApplication.class)
            .web(WebApplicationType.NONE)
            .properties(
                "spring.datasource.url=jdbc:sqlite:"
                    + tempDir.resolve("sableos-" + DB_SEQ.incrementAndGet() + ".db"),
                "spring.datasource.hikari.data-source-properties.journal_mode=WAL",
                "spring.datasource.hikari.data-source-properties.busy_timeout=5000",
                "spring.jpa.database-platform=org.hibernate.community.dialect.SQLiteDialect",
                "spring.flyway.locations=classpath:db/migration/{vendor}",
                "spring.jpa.properties.hibernate.type.preferred_instant_jdbc_type=TIMESTAMP")
            .run();
    return new JpaArtifactStore(
        context.getBean(TemporaryArtifactRepository.class),
        context.getBean(ArtifactProtectedReferenceRepository.class),
        context.getBean(ArtifactCleanupRunRepository.class),
        context.getBean(ArtifactCleanupItemRepository.class),
        null,
        WORKSPACE,
        "rt-test",
        CLOCK);
  }

  private static TemporaryArtifact artifact(String id, String key, Instant publishedAt) {
    return new TemporaryArtifact(
        id,
        WORKSPACE,
        ArtifactCategory.TOOL_RESULT_CACHE,
        key,
        RUN_ID,
        "obj-" + id,
        "session-034",
        256L,
        "a".repeat(64),
        "v1:fingerprint",
        publishedAt,
        null,
        null,
        ArtifactStatus.ACTIVE,
        ArtifactObjectState.PRESENT,
        0L,
        null,
        null);
  }

  private static ArtifactStore.ClaimEvaluator elapsed(Clock clock) {
    Map<ArtifactCategory, Duration> ttls = new EnumMap<>(ArtifactCategory.class);
    ttls.put(ArtifactCategory.TOOL_RESULT_CACHE, Duration.ofDays(7));
    ArtifactRetentionPolicy policy = new ArtifactRetentionPolicy(ttls, clock);
    return (artifact, referenceCount) -> policy.evaluate(artifact, referenceCount, false);
  }

  @Test
  @DisplayName("V20 建齐四张表，登记往返保留存储键、大小与版本")
  void migratesAndRoundTripsRegistration() {
    JpaArtifactStore store = store();
    JdbcTemplate jdbc = context.getBean(JdbcTemplate.class);
    for (String table :
        List.of(
            "temporary_artifacts",
            "artifact_protected_references",
            "artifact_cleanup_runs",
            "artifact_cleanup_items")) {
      Integer count =
          jdbc.queryForObject(
              "select count(*) from sqlite_master where type = 'table' and name = ?",
              Integer.class,
              table);
      assertThat(count).as(table).isEqualTo(1);
    }

    TemporaryArtifact saved =
        store.insert(
            artifact("art_1", "cache/ref-1.txt", NOW.minus(Duration.ofDays(30))),
            List.of(new ArtifactReference(ReferenceKind.ACTIVE_RUN, RUN_ID, null)));
    assertThat(saved.artifactId()).isEqualTo("art_1");
    assertThat(saved.version()).isZero();
    assertThat(store.find("art_1"))
        .isPresent()
        .get()
        .satisfies(
            loaded -> {
              assertThat(loaded.storageKey()).isEqualTo("cache/ref-1.txt");
              assertThat(loaded.sizeBytes()).isEqualTo(256L);
              assertThat(loaded.availability()).isEqualTo(ArtifactAvailability.AVAILABLE);
            });
    assertThat(store.find("art_missing")).isEmpty();
    assertThat(store.countReferences("art_1")).isEqualTo(1);
  }

  @Test
  @DisplayName("同一存储键只能登记一次：重建必须新键")
  void rejectsDuplicateStorageKey() {
    JpaArtifactStore store = store();
    store.insert(artifact("art_1", "cache/ref-1.txt", NOW.minus(Duration.ofDays(30))), List.of());
    assertThatThrownBy(() -> store.insert(artifact("art_2", "cache/ref-1.txt", NOW), List.of()))
        .isInstanceOf(ArtifactConflictException.class);
  }

  @Test
  @DisplayName("引用申请与延长的版本推进互斥：引用先成立时删除资格拿不到")
  void serializesProtectionAgainstClaim() {
    JpaArtifactStore store = store();
    store.insert(artifact("art_1", "cache/ref-1.txt", NOW.minus(Duration.ofDays(30))), List.of());

    ArtifactReference read = new ArtifactReference(ReferenceKind.READ, "read-1", "lead");
    ArtifactStore.ProtectResult protectedNow = store.protect("art_1", read, NOW);
    assertThat(protectedNow.availability()).isEqualTo(ArtifactAvailability.AVAILABLE);
    assertThat(protectedNow.referencePersisted()).isTrue();
    assertThat(store.find("art_1")).get().extracting(TemporaryArtifact::version).isEqualTo(1L);

    ArtifactStore.CleanupRunRecord run =
        store.createRun("key-1", "digest-1", "lead", List.of("art_1"), "trace-034", "rt-test", NOW);
    ArtifactStore.ClaimOutcome claim =
        store.claim(run.cleanupRunId(), "art_1", "token-1", NOW, elapsed(CLOCK));
    assertThat(claim.claimed()).isFalse();
    assertThat(claim.reasonCode()).isEqualTo("PROTECTED_REFERENCE");
    assertThat(store.find("art_1"))
        .get()
        .extracting(TemporaryArtifact::status)
        .isEqualTo(ArtifactStatus.ACTIVE);

    store.release("art_1", read);
    assertThat(store.countReferences("art_1")).isZero();

    // 失败 / 保留项的重试通过新批次产生单独记录（契约 §2.4）。
    ArtifactStore.CleanupRunRecord second =
        store.createRun("key-2", "digest-1", "lead", List.of("art_1"), "trace-034", "rt-test", NOW);
    ArtifactStore.ClaimOutcome retried =
        store.claim(second.cleanupRunId(), "art_1", "token-2", NOW, elapsed(CLOCK));
    assertThat(retried.claimed()).isTrue();
    assertThat(store.find("art_1"))
        .get()
        .satisfies(
            current -> {
              assertThat(current.status()).isEqualTo(ArtifactStatus.CLAIMING_DELETE);
              assertThat(current.objectState()).isEqualTo(ArtifactObjectState.UNKNOWN);
              assertThat(current.availability())
                  .isEqualTo(ArtifactAvailability.CLEANUP_IN_PROGRESS);
            });
  }

  @Test
  @DisplayName("结算写登记、逐项与批次；批次幂等键不允许改选范围")
  void settlesAndAggregatesRun() {
    JpaArtifactStore store = store();
    store.insert(artifact("art_1", "cache/ref-1.txt", NOW.minus(Duration.ofDays(30))), List.of());
    store.insert(artifact("art_2", "cache/ref-2.txt", NOW.minus(Duration.ofDays(30))), List.of());

    ArtifactStore.CleanupRunRecord run =
        store.createRun(
            "key-1", "digest-1", "lead", List.of("art_1", "art_2"), "trace-034", "rt-test", NOW);
    assertThat(run.status()).isEqualTo(CleanupRunStatus.QUEUED);
    assertThat(store.findRunByIdempotency("lead", "key-1")).isPresent();

    store.markRunning(run.cleanupRunId(), "rt-test", NOW);
    assertThat(store.claim(run.cleanupRunId(), "art_1", "token-1", NOW, elapsed(CLOCK)).claimed())
        .isTrue();
    store.claim(run.cleanupRunId(), "art_2", "token-2", NOW, elapsed(CLOCK));
    store.settle(
        new ArtifactStore.SettleCommand(
            run.cleanupRunId(),
            "art_1",
            "token-1",
            ArtifactStore.SettleOutcome.DELETED,
            256L,
            null,
            NOW));
    store.settle(
        new ArtifactStore.SettleCommand(
            run.cleanupRunId(),
            "art_2",
            "token-2",
            ArtifactStore.SettleOutcome.ALREADY_ABSENT,
            0L,
            "ALREADY_EXPIRED",
            NOW));
    store.finishRun(run.cleanupRunId(), NOW);

    ArtifactStore.CleanupRunRecord settled = store.findRun(run.cleanupRunId()).orElseThrow();
    assertThat(settled.status()).isEqualTo(CleanupRunStatus.COMPLETED);
    assertThat(settled.finishedAt()).isEqualTo(NOW);
    List<ArtifactStore.ItemRecord> items = new ArrayList<>(settled.items());
    assertThat(items)
        .extracting(ArtifactStore.ItemRecord::state)
        .containsExactly(CleanupItemState.DELETED, CleanupItemState.ALREADY_ABSENT);

    assertThat(store.find("art_1"))
        .get()
        .satisfies(
            current -> {
              assertThat(current.status()).isEqualTo(ArtifactStatus.DELETED);
              assertThat(current.objectState()).isEqualTo(ArtifactObjectState.ABSENT);
              assertThat(current.deletedAt()).isEqualTo(NOW);
            });
  }

  @Test
  @DisplayName("创建批次时任一 ID 不在当前工作区返回 404 语义")
  void rejectsUnknownArtifactInSelection() {
    JpaArtifactStore store = store();
    store.insert(artifact("art_1", "cache/ref-1.txt", NOW), List.of());
    assertThatThrownBy(
            () ->
                store.createRun(
                    "key-1", "digest-1", "lead", List.of("art_1", "art_missing"), null, "rt", NOW))
        .isInstanceOf(ArtifactNotFoundException.class);
  }

  @Test
  @DisplayName("保留期只向后推")
  void extendsOnlyForward() {
    JpaArtifactStore store = store();
    store.insert(artifact("art_1", "cache/ref-1.txt", NOW), List.of());
    Instant later = NOW.plus(Duration.ofDays(10));
    assertThat(store.extend("art_1", later, "OPS_EXTEND", NOW)).isTrue();
    assertThat(store.extend("art_1", NOW.plus(Duration.ofDays(5)), "OPS_EXTEND", NOW)).isFalse();
    assertThat(store.find("art_1"))
        .get()
        .extracting(TemporaryArtifact::retainUntil)
        .isEqualTo(later);
  }
}
