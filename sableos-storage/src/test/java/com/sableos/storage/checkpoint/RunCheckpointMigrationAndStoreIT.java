package com.sableos.storage.checkpoint;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.checkpoint.CheckpointKind;
import com.sableos.core.checkpoint.CheckpointStatus;
import com.sableos.core.checkpoint.CheckpointTerminalPhase;
import com.sableos.core.checkpoint.RunCheckpoint;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** 057 / V22：真 SQLite + 真 Flyway 下的建表、唯一约束与「终态之后拒绝过程快照」。 */
@SpringBootTest(classes = com.sableos.storage.StorageTestApplication.class)
@Tag("integration")
class RunCheckpointMigrationAndStoreIT {

  private static final String DB_URL = "jdbc:sqlite:" + tempDbPath();
  private static final Instant NOW = Instant.parse("2026-12-13T10:00:00Z");

  @DynamicPropertySource
  static void overrideDatasource(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", () -> DB_URL);
    registry.add(
        "spring.jpa.database-platform", () -> "org.hibernate.community.dialect.SQLiteDialect");
    registry.add("spring.flyway.locations", () -> "classpath:db/migration/{vendor}");
    registry.add(
        "spring.jpa.properties.hibernate.type.preferred_instant_jdbc_type", () -> "TIMESTAMP");
  }

  @Autowired private JpaRunCheckpointStore store;
  @Autowired private JdbcTemplate jdbcTemplate;

  @Test
  @DisplayName("V22 已应用，run_checkpoints 列与 (run_id, version) 唯一索引齐备")
  void migrationApplied() {
    List<String> versions =
        jdbcTemplate.queryForList(
            "select version from flyway_schema_history order by installed_rank", String.class);
    assertThat(versions).contains("22");

    List<Map<String, Object>> columns =
        jdbcTemplate.queryForList("pragma table_info(run_checkpoints)");
    assertThat(columns)
        .extracting(row -> String.valueOf(row.get("name")))
        .containsExactlyInAnyOrder(
            "checkpoint_id",
            "run_id",
            "session_id",
            "version",
            "kind",
            "status",
            "terminal_phase",
            "payload_json",
            "created_at");

    List<Map<String, Object>> indexes =
        jdbcTemplate.queryForList("pragma index_list(run_checkpoints)");
    assertThat(indexes)
        .extracting(row -> String.valueOf(row.get("name")))
        .contains("uk_run_checkpoints_run_version");
  }

  @Test
  @DisplayName("同一 (run_id, version) 只允许一条，版本推进可正常追加")
  void versionUniquenessIsEnforced() {
    String runId = "run_it_" + System.nanoTime();
    assertThat(store.append(checkpoint(runId, 1L, CheckpointStatus.RUNNING, null))).isTrue();
    assertThat(store.append(checkpoint(runId, 1L, CheckpointStatus.RUNNING, null))).isFalse();

    assertThat(store.append(checkpoint(runId, 2L, CheckpointStatus.RUNNING, null))).isTrue();
    assertThat(store.findLatestByRunId(runId).orElseThrow().version()).isEqualTo(2L);
  }

  @Test
  @DisplayName("COMPLETE 之后拒绝 RUNNING：迟到的过程快照不得覆盖终态")
  void runningAfterCompleteIsRejected() {
    String runId = "run_it_" + System.nanoTime();
    assertThat(store.append(checkpoint(runId, 1L, CheckpointStatus.RUNNING, null))).isTrue();
    assertThat(
            store.append(
                checkpoint(
                    runId, 2L, CheckpointStatus.COMPLETE, CheckpointTerminalPhase.CANCELLED)))
        .isTrue();

    assertThat(store.append(checkpoint(runId, 3L, CheckpointStatus.RUNNING, null))).isFalse();

    RunCheckpoint latest = store.findLatestByRunId(runId).orElseThrow();
    assertThat(latest.status()).isEqualTo(CheckpointStatus.COMPLETE);
    assertThat(latest.version()).isEqualTo(2L);
    assertThat(latest.terminalPhase()).isEqualTo(CheckpointTerminalPhase.CANCELLED);
  }

  @Test
  @DisplayName("同一运行至多一条 COMPLETE")
  void secondCompleteIsRejected() {
    String runId = "run_it_" + System.nanoTime();
    assertThat(
            store.append(
                checkpoint(
                    runId, 1L, CheckpointStatus.COMPLETE, CheckpointTerminalPhase.COMPLETED)))
        .isTrue();
    assertThat(
            store.append(
                checkpoint(runId, 2L, CheckpointStatus.COMPLETE, CheckpointTerminalPhase.FAILED)))
        .isFalse();

    assertThat(store.findLatestByRunId(runId).orElseThrow().terminalPhase())
        .isEqualTo(CheckpointTerminalPhase.COMPLETED);
  }

  @Test
  @DisplayName("按会话列出时每个运行只保留最新一条")
  void latestPerRunPerSession() {
    String sessionId = "sess_it_" + System.nanoTime();
    String runA = "run_a_" + System.nanoTime();
    String runB = "run_b_" + System.nanoTime();
    store.append(checkpoint(runA, 1L, sessionId, CheckpointStatus.RUNNING, null));
    store.append(checkpoint(runA, 2L, sessionId, CheckpointStatus.RUNNING, null));
    store.append(checkpoint(runB, 1L, sessionId, CheckpointStatus.RUNNING, null));

    List<RunCheckpoint> latest = store.findLatestBySessionId(sessionId);

    assertThat(latest).extracting(RunCheckpoint::runId).containsExactlyInAnyOrder(runA, runB);
    assertThat(
            latest.stream()
                .filter(row -> row.runId().equals(runA))
                .findFirst()
                .orElseThrow()
                .version())
        .isEqualTo(2L);
  }

  @Test
  @DisplayName("双轨迁移文件同时存在且结构一致（sqlite / postgresql）")
  void dualTrackMigrationsMatch() {
    String sqlite = read("src/main/resources/db/migration/sqlite/V22__run_checkpoints.sql");
    String postgres = read("src/main/resources/db/migration/postgresql/V22__run_checkpoints.sql");

    for (String table : List.of("run_checkpoints")) {
      assertThat(sqlite).containsIgnoringCase("create table if not exists " + table);
      assertThat(postgres).containsIgnoringCase("create table if not exists " + table);
    }
    assertThat(sqlite)
        .containsIgnoringCase("unique index if not exists uk_run_checkpoints_run_version");
    assertThat(postgres)
        .containsIgnoringCase("unique index if not exists uk_run_checkpoints_run_version");
    assertThat(sqlite).containsIgnoringCase("(run_id, version)");
    assertThat(postgres).containsIgnoringCase("(run_id, version)");
  }

  private static RunCheckpoint checkpoint(
      String runId, long version, CheckpointStatus status, CheckpointTerminalPhase phase) {
    return checkpoint(runId, version, "sess_" + runId, status, phase);
  }

  private static RunCheckpoint checkpoint(
      String runId,
      long version,
      String sessionId,
      CheckpointStatus status,
      CheckpointTerminalPhase phase) {
    return new RunCheckpoint(
        "ckp_" + runId + "_" + version,
        runId,
        sessionId,
        version,
        phase == null ? CheckpointKind.TASK_START : CheckpointKind.TERMINAL,
        status,
        phase,
        "{\"schemaVersion\":1}",
        NOW.plusMillis(version));
  }

  private static String read(String relative) {
    try {
      return Files.readString(Path.of(relative));
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    }
  }

  private static String tempDbPath() {
    try {
      Path file = Files.createTempFile("sableos-checkpoint-it-", ".db");
      file.toFile().deleteOnExit();
      return file.toAbsolutePath().toString().replace('\\', '/');
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    }
  }
}
