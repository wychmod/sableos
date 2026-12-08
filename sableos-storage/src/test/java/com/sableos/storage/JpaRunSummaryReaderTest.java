package com.sableos.storage;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.provider.FinishReason;
import com.sableos.core.provider.LlmCallAuditEntry;
import com.sableos.core.provider.Usage;
import com.sableos.core.recovery.RecoveryAction;
import com.sableos.core.run.AuditRunSummaryReader;
import com.sableos.core.run.RunAuditReader;
import com.sableos.core.run.RunSummary;
import com.sableos.core.run.RunSummaryReader;
import com.sableos.core.security.SensitiveDataSanitizer;
import com.sableos.core.tool.ToolExecutionMode;
import com.sableos.core.tool.ToolInvocationAuditEntry;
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
 * 035 US2：按 runId 的运行摘要在真 SQLite + 真 Flyway 上的验收（T010）。
 *
 * <p>一次「像样的」运行应同时含：两个模型步骤各因限流重试一次（4 次尝试 / 2 次重试）、一次真实工具执行、一次授权拒绝，外加一条
 * 「工具不存在」——后者必须<b>不</b>计入实际执行次数。同一会话再放一次干净运行，证明摘要严格按 runId 过滤，互不串账（FR-007）。
 */
@SpringBootTest(classes = StorageTestApplication.class)
class JpaRunSummaryReaderTest {

  private static final String DB_URL = "jdbc:sqlite:" + tempDbPath();

  @DynamicPropertySource
  static void overrideDatasource(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", () -> DB_URL);
    registry.add(
        "spring.jpa.database-platform", () -> "org.hibernate.community.dialect.SQLiteDialect");
    registry.add("spring.flyway.locations", () -> "classpath:db/migration/{vendor}");
    // 与 boot application.yaml 同口径：Instant 走 setTimestamp，sqlite 以 INTEGER 毫秒往返。
    registry.add(
        "spring.jpa.properties.hibernate.type.preferred_instant_jdbc_type", () -> "TIMESTAMP");
  }

  private static String tempDbPath() {
    try {
      Path path = Files.createTempFile("sableos-run-summary-", ".db");
      path.toFile().deleteOnExit();
      return path.toAbsolutePath().toString();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static final String SESSION = "cli-run:ci:summary-agent:abc";
  private static final String OTHER_SESSION = "cli-run:ci:summary-agent:def";
  private static final String BUSY_RUN = "run_busy";
  private static final String CLEAN_RUN = "run_clean";

  @Autowired private JpaLlmCallAuditor llmCallAuditor;
  @Autowired private JpaToolInvocationAuditor toolInvocationAuditor;
  @Autowired private LlmCallRepository llmCalls;
  @Autowired private ToolInvocationRepository toolInvocations;

  private RunSummaryReader summaryReader;

  @BeforeEach
  void setUp() {
    llmCalls.deleteAll();
    toolInvocations.deleteAll();
    // 摘要读取口与 boot 的 RunConfiguration 同构：JpaRunAuditReader → AuditRunSummaryReader。
    RunAuditReader auditReader =
        new JpaRunAuditReader(llmCalls, toolInvocations, new SensitiveDataSanitizer(List.of()));
    summaryReader = new AuditRunSummaryReader(auditReader);
  }

  @Test
  @DisplayName("重试 + 实际执行 + 授权拒绝 + 工具不存在：五项计数逐项核对，未知工具不计入执行")
  void summaryMatchesAuditLineByLine() {
    // —— 模型：步骤 1 与步骤 2 各重试一次。attempt_index 每步从 1 重新开始（035 的关键坑）。——
    llm(BUSY_RUN, SESSION, 1, RecoveryAction.NONE, false, "上游限流");
    llm(BUSY_RUN, SESSION, 2, RecoveryAction.RETRY_AFTER_BACKOFF, true, null);
    llm(BUSY_RUN, SESSION, 1, RecoveryAction.NONE, false, "上游限流");
    llm(BUSY_RUN, SESSION, 2, RecoveryAction.RETRY_AFTER_BACKOFF, true, null);

    // —— 工具：一次真正执行、一次授权拒绝、一次工具不存在（NOT_EXECUTED）。——
    tool(SESSION, BUSY_RUN, "call-read", "http_get", ToolExecutionMode.REAL, true);
    tool(SESSION, BUSY_RUN, "call-shell", "shell", ToolExecutionMode.DENIED, false);
    tool(SESSION, BUSY_RUN, "call-ghost", "mcp_unknown", ToolExecutionMode.NOT_EXECUTED, false);

    // —— 同会话的另一次运行：干净收尾，只有一个模型调用、没有工具。——
    llm(CLEAN_RUN, SESSION, 1, RecoveryAction.NONE, true, null);

    RunSummary busy = summaryReader.readByRunId(BUSY_RUN);

    assertThat(busy.runId()).isEqualTo(BUSY_RUN);
    assertThat(busy.llmCallCount()).isEqualTo(4);
    assertThat(busy.attemptCount()).isEqualTo(4);
    assertThat(busy.retryCount()).isEqualTo(2);
    assertThat(busy.toolExecutedCount()).isEqualTo(1);
    assertThat(busy.toolDeniedCount()).isEqualTo(1);

    RunSummary clean = summaryReader.readByRunId(CLEAN_RUN);
    assertThat(clean.llmCallCount()).isEqualTo(1);
    assertThat(clean.attemptCount()).isEqualTo(1);
    assertThat(clean.retryCount()).isZero();
    assertThat(clean.toolExecutedCount()).isZero();
    assertThat(clean.toolDeniedCount()).isZero();
  }

  @Test
  @DisplayName("同会话另一运行的工具审计不会被算进来；未知工具单独成 run 时实际执行数为 0")
  void unknownToolAloneCountsZeroExecutionsAndRunsStayIsolated() {
    // 运行 A：只有一条「工具不存在」。
    tool(SESSION, CLEAN_RUN, "call-ghost", "mcp_unknown", ToolExecutionMode.NOT_EXECUTED, false);
    // 同一会话的运行 B：真执行两次。
    tool(SESSION, BUSY_RUN, "call-1", "http_get", ToolExecutionMode.REAL, true);
    tool(SESSION, BUSY_RUN, "call-2", "read_file", ToolExecutionMode.REAL, true);

    RunSummary a = summaryReader.readByRunId(CLEAN_RUN);
    RunSummary b = summaryReader.readByRunId(BUSY_RUN);

    assertThat(a.toolExecutedCount()).isZero();
    assertThat(a.toolDeniedCount()).isZero();
    assertThat(b.toolExecutedCount()).isEqualTo(2);
    assertThat(b.toolDeniedCount()).isZero();
  }

  @Test
  @DisplayName("跨会话的审计按 runId 各自独立，不互相串账")
  void differentSessionsDoNotBleed() {
    llm(BUSY_RUN, SESSION, 1, RecoveryAction.NONE, true, null);
    tool(SESSION, BUSY_RUN, "call-1", "http_get", ToolExecutionMode.REAL, true);
    // 另一会话、另一个 runId：不能进本运行的摘要。
    tool(OTHER_SESSION, "other-run", "call-2", "read_file", ToolExecutionMode.REAL, true);

    RunSummary summary = summaryReader.readByRunId(BUSY_RUN);

    assertThat(summary.llmCallCount()).isEqualTo(1);
    assertThat(summary.toolExecutedCount()).isEqualTo(1);
  }

  private void llm(
      String runId,
      String sessionId,
      Integer attemptIndex,
      RecoveryAction action,
      boolean success,
      String error) {
    llmCallAuditor.record(
        new LlmCallAuditEntry(
            sessionId,
            runId,
            attemptIndex,
            "stub",
            "stub-model",
            success ? new Usage(10, 5, 15, null, null) : null,
            success ? FinishReason.STOP : FinishReason.ERROR,
            null,
            action,
            success,
            error,
            8L));
  }

  private void tool(
      String sessionId,
      String runId,
      String toolCallId,
      String toolName,
      ToolExecutionMode mode,
      boolean success) {
    toolInvocationAuditor.record(
        new ToolInvocationAuditEntry(
            sessionId,
            runId,
            toolCallId,
            mode,
            toolName,
            "{}",
            success ? "ok" : null,
            success,
            success ? null : "失败原因",
            3L));
  }
}
