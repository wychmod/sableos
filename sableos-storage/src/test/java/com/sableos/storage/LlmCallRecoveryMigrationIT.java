package com.sableos.storage;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.provider.FinishReason;
import com.sableos.core.provider.LlmCallAuditEntry;
import com.sableos.core.provider.Usage;
import com.sableos.core.recovery.FailureCategory;
import com.sableos.core.recovery.RecoveryAction;
import com.sableos.core.run.RunAuditReader.LlmCallAuditRecord;
import com.sableos.core.security.SensitiveDataSanitizer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** 032 / TC-032-01：V19 双列迁移、逐次尝试审计与按 runId 重启对账隔离。 */
@SpringBootTest(classes = StorageTestApplication.class)
@Tag("integration")
class LlmCallRecoveryMigrationIT {

  private static final String DB_URL = "jdbc:sqlite:" + tempDbPath();

  @DynamicPropertySource
  static void overrideDatasource(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", () -> DB_URL);
    registry.add(
        "spring.jpa.database-platform", () -> "org.hibernate.community.dialect.SQLiteDialect");
    registry.add("spring.flyway.locations", () -> "classpath:db/migration/{vendor}");
    registry.add(
        "spring.jpa.properties.hibernate.type.preferred_instant_jdbc_type", () -> "TIMESTAMP");
  }

  @Autowired private JpaLlmCallAuditor auditor;
  @Autowired private LlmCallRepository repository;
  @Autowired private ToolInvocationRepository toolInvocationRepository;
  @Autowired private JdbcTemplate jdbcTemplate;

  private JpaRunAuditReader reader;

  @BeforeEach
  void setUp() {
    repository.deleteAll();
    reader =
        new JpaRunAuditReader(
            repository, toolInvocationRepository, new SensitiveDataSanitizer(List.of()));
  }

  @Test
  @DisplayName("V19 已应用且 failure_category / recovery_action 两列为可空 TEXT")
  void migrationApplied() {
    List<String> versions =
        jdbcTemplate.queryForList(
            "select version from flyway_schema_history order by installed_rank", String.class);
    assertThat(versions).contains("19");
    List<Map<String, Object>> columns =
        jdbcTemplate.queryForList("pragma table_info(llm_calls)");
    Map<String, Object> category =
        columns.stream()
            .filter(row -> "failure_category".equals(String.valueOf(row.get("name"))))
            .findFirst()
            .orElseThrow();
    Map<String, Object> action =
        columns.stream()
            .filter(row -> "recovery_action".equals(String.valueOf(row.get("name"))))
            .findFirst()
            .orElseThrow();
    assertThat(category.get("type")).isEqualTo("TEXT");
    assertThat(category.get("notnull")).isEqualTo(0);
    assertThat(action.get("type")).isEqualTo("TEXT");
    assertThat(action.get("notnull")).isEqualTo(0);
  }

  @Test
  @DisplayName("每次物理尝试独立 append-only 落库，按 runId 回读两次尝试与分类/动作")
  void attemptsAreAppendOnlyAndReadBackByRunId() {
    auditor.record(
        new LlmCallAuditEntry(
            "s-032",
            "run-current",
            1,
            "stub",
            "stub-model",
            null,
            FinishReason.ERROR,
            FailureCategory.RATE_LIMIT,
            RecoveryAction.NONE,
            false,
            "HTTP 429: slow down",
            12L));
    auditor.record(
        new LlmCallAuditEntry(
            "s-032",
            "run-current",
            2,
            "stub",
            "stub-model",
            new Usage(100, 20, 120),
            FinishReason.STOP,
            null,
            RecoveryAction.RETRY_AFTER_BACKOFF,
            true,
            null,
            34L));

    List<LlmCallAuditRecord> calls = reader.readByRunId("run-current").llmCalls();

    assertThat(calls).hasSize(2);
    assertThat(calls.get(0).attemptIndex()).isEqualTo(1);
    assertThat(calls.get(0).failureCategory()).isEqualTo(FailureCategory.RATE_LIMIT);
    assertThat(calls.get(0).recoveryAction()).isEqualTo(RecoveryAction.NONE);
    assertThat(calls.get(0).finishReason()).isEqualTo(FinishReason.ERROR);
    assertThat(calls.get(1).attemptIndex()).isEqualTo(2);
    assertThat(calls.get(1).failureCategory()).isNull();
    assertThat(calls.get(1).recoveryAction()).isEqualTo(RecoveryAction.RETRY_AFTER_BACKOFF);
    assertThat(calls.get(1).finishReason()).isEqualTo(FinishReason.STOP);
    assertThat(calls.get(1).usage().totalTokens()).isEqualTo(120);
  }

  @Test
  @DisplayName("同会话同 traceId 的历史运行不会被当前 runId 串账")
  void historicalRunOnSameSessionIsIsolated() {
    auditor.record(
        new LlmCallAuditEntry(
            "s-032",
            "run-history",
            1,
            "stub",
            "stub-model",
            null,
            FinishReason.ERROR,
            FailureCategory.UNRECOVERABLE,
            RecoveryAction.NONE,
            false,
            "historical auth failure",
            5L));
    auditor.record(
        new LlmCallAuditEntry(
            "s-032",
            "run-current",
            1,
            "stub",
            "stub-model",
            null,
            FinishReason.ERROR,
            FailureCategory.RATE_LIMIT,
            RecoveryAction.NONE,
            false,
            "HTTP 429",
            6L));

    List<LlmCallAuditRecord> current = reader.readByRunId("run-current").llmCalls();
    List<LlmCallAuditRecord> history = reader.readByRunId("run-history").llmCalls();

    assertThat(current).hasSize(1);
    assertThat(current.get(0).failureCategory()).isEqualTo(FailureCategory.RATE_LIMIT);
    assertThat(history).hasSize(1);
    assertThat(history.get(0).failureCategory()).isEqualTo(FailureCategory.UNRECOVERABLE);
  }

  @Test
  @DisplayName("032 前旧审计条目继续以 NULL 分类落库")
  void legacyEntriesRemainNull() {
    auditor.record(
        new LlmCallAuditEntry(
            "s-1", "run-old", 1, "deepseek", "deepseek-chat", null, true, null, 10L));

    LlmCall call = repository.findAll().get(0);

    assertThat(call.getFailureCategory()).isNull();
    assertThat(call.getRecoveryAction()).isNull();
  }

  private static String tempDbPath() {
    try {
      Path path = Files.createTempFile("sableos-llm-recovery-", ".db");
      path.toFile().deleteOnExit();
      return path.toAbsolutePath().toString();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
