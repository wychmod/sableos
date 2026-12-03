package com.sableos.storage;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.provider.FinishReason;
import com.sableos.core.provider.LlmCallAuditEntry;
import com.sableos.core.provider.Usage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** 020 TC-020-03：V10 迁移后缓存读写三态与 finish_reason 的持久化与回读。 */
@SpringBootTest(classes = StorageTestApplication.class)
class LlmCallCacheUsageMigrationTest {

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

  private static String tempDbPath() {
    try {
      Path path = Files.createTempFile("sableos-llm-cache-", ".db");
      path.toFile().deleteOnExit();
      return path.toAbsolutePath().toString();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  @Autowired private JpaLlmCallAuditor auditor;
  @Autowired private LlmCallRepository repository;
  @Autowired private JdbcTemplate jdbcTemplate;

  @BeforeEach
  void clean() {
    repository.deleteAll();
  }

  @Test
  @DisplayName("V10 迁移已应用且三列存在")
  void migrationApplied() {
    List<String> versions =
        jdbcTemplate.queryForList(
            "select version from flyway_schema_history order by installed_rank", String.class);
    assertThat(versions).contains("10");
    List<String> columns =
        jdbcTemplate.queryForList("pragma table_info(llm_calls)").stream()
            .map(row -> String.valueOf(row.get("name")))
            .toList();
    assertThat(columns).contains("cache_read_tokens", "cache_write_tokens", "finish_reason");
  }

  @Test
  @DisplayName("三态落库：正数、明确零、缺失分别保留原值")
  void threeStatesPersisted() {
    auditor.record(entry(new Usage(1000, 200, 1200, 600, 150), FinishReason.STOP, true));
    auditor.record(entry(new Usage(500, 100, 600, 0, 0), FinishReason.STOP, true));
    auditor.record(entry(new Usage(300, 50, 350), FinishReason.UNKNOWN, true));

    List<LlmCall> calls = repository.findAll();
    assertThat(calls).hasSize(3);
    LlmCall measured =
        calls.stream()
            .filter(call -> Integer.valueOf(600).equals(call.getCacheReadTokens()))
            .findFirst()
            .orElseThrow();
    assertThat(measured.getCacheWriteTokens()).isEqualTo(150);
    assertThat(measured.getPromptTokens()).isEqualTo(1000);
    assertThat(measured.getTotalTokens()).isEqualTo(1200);
    assertThat(measured.getFinishReason()).isEqualTo("STOP");

    LlmCall zero =
        calls.stream()
            .filter(call -> Integer.valueOf(0).equals(call.getCacheReadTokens()))
            .findFirst()
            .orElseThrow();
    assertThat(zero.getCacheWriteTokens()).isZero();

    LlmCall missing =
        calls.stream().filter(call -> call.getCacheReadTokens() == null).findFirst().orElseThrow();
    assertThat(missing.getCacheWriteTokens()).isNull();
  }

  @Test
  @DisplayName("失败路径 finish_reason=ERROR 且 usage 全空")
  void failurePersistsErrorReason() {
    auditor.record(
        new LlmCallAuditEntry(
            "s-1",
            "run-1",
            1,
            "deepseek",
            "deepseek-chat",
            null,
            FinishReason.ERROR,
            false,
            "upstream 500",
            42L));

    LlmCall call = repository.findAll().get(0);
    assertThat(call.isSuccess()).isFalse();
    assertThat(call.getFinishReason()).isEqualTo("ERROR");
    assertThat(call.getCacheReadTokens()).isNull();
    assertThat(call.getErrorMessage()).isEqualTo("upstream 500");
  }

  private static LlmCallAuditEntry entry(Usage usage, FinishReason reason, boolean success) {
    return new LlmCallAuditEntry(
        "s-1", "run-1", 1, "deepseek", "deepseek-chat", usage, reason, success, null, 10L);
  }
}
