package com.sableos.storage;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.tool.ToolExecutionMode;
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
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * 021：十参审计契约落库——授权拒绝的 {@code execution_mode=DENIED}、{@code run_id} / {@code tool_call_id} 与 018
 * 事件精确对账，复用 V8 既有列（无新增迁移）。
 */
@SpringBootTest(classes = StorageTestApplication.class)
class ToolInvocationAuthorizationAuditTest {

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
      Path path = Files.createTempFile("sableos-tool-authz-audit-", ".db");
      path.toFile().deleteOnExit();
      return path.toAbsolutePath().toString();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  @Autowired private ToolInvocationRepository repository;
  @Autowired private JpaToolInvocationAuditor auditor;

  @BeforeEach
  void cleanTable() {
    repository.deleteAll();
  }

  @Test
  @DisplayName("十参契约_DENIED 与 run_id/tool_call_id 逐列落库")
  void deniedAuditPersistsAllColumns() {
    auditor.record(
        "s-1",
        "run-9",
        "call-3",
        "shell",
        "{\"executable\":\"rm\"}",
        null,
        false,
        "[DENIED:RUN_GRANT_DENIED] 本次运行授权不包含工具：shell",
        ToolExecutionMode.DENIED,
        7L);

    List<ToolInvocation> rows = repository.findAll();
    assertThat(rows).hasSize(1);
    ToolInvocation row = rows.get(0);
    assertThat(row.getSessionId()).isEqualTo("s-1");
    assertThat(row.getRunId()).isEqualTo("run-9");
    assertThat(row.getToolCallId()).isEqualTo("call-3");
    assertThat(row.getExecutionMode()).isEqualTo("DENIED");
    assertThat(row.isSuccess()).isFalse();
    assertThat(row.getResultJson()).isNull();
    assertThat(row.getErrorMessage()).contains("RUN_GRANT_DENIED");
  }

  @Test
  @DisplayName("旧七参契约_仍按 REAL 落库且 run_id 为 null")
  void legacySevenParamStillWorks() {
    auditor.record("s-2", "http_get", "{}", "{}", true, null, 3L);

    List<ToolInvocation> rows = repository.findAll();
    assertThat(rows).hasSize(1);
    assertThat(rows.get(0).getExecutionMode()).isNull();
    assertThat(rows.get(0).getRunId()).isNull();
  }
}
