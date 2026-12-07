package com.sableos.storage;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.run.RunAuditReader;
import com.sableos.core.run.SessionAuditReader;
import com.sableos.core.run.SessionAuditReader.AuditPage;
import com.sableos.core.run.SessionAuditReader.AuditQuery;
import com.sableos.core.run.SessionAuditReader.AuditSlice;
import com.sableos.core.run.SessionAuditReader.AuditUsage;
import com.sableos.core.security.SensitiveDataSanitizer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * 审计查询 P1：按会话 / traceId 的游标分页在真 SQLite 上的验收。
 *
 * <p>游标用 {@code llm_calls.id} / {@code tool_invocations.id} 而非时间戳，本类专门构造「同一秒、同一毫秒」的多行，证明翻页既不重复
 * 也不遗漏；用量汇总额外验证三态口径。
 */
@SpringBootTest(classes = StorageTestApplication.class)
class JpaSessionAuditReaderTest {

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
      Path path = Files.createTempFile("sableos-session-audit-", ".db");
      path.toFile().deleteOnExit();
      return path.toAbsolutePath().toString();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static final Timestamp SAME_INSTANT = Timestamp.valueOf("2026-12-07 10:00:00");
  private static final String SESSION = "web:alice:default";
  private static final String TRACE = "4bf92f3577b34da6a3ce929d0e0e4736";

  @Autowired private LlmCallRepository llmCalls;
  @Autowired private ToolInvocationRepository toolInvocations;
  @Autowired private JdbcTemplate jdbcTemplate;

  private SessionAuditReader reader;

  @BeforeEach
  void setUp() {
    jdbcTemplate.update("DELETE FROM llm_calls");
    jdbcTemplate.update("DELETE FROM tool_invocations");
    reader =
        new JpaSessionAuditReader(llmCalls, toolInvocations, new SensitiveDataSanitizer(List.of()));
  }

  @Test
  @DisplayName("同一秒多行按 id 游标翻页不重不漏")
  void sameSecondRowsPaginateWithoutGapsOrDuplicates() {
    for (int i = 0; i < 5; i++) {
      insertLlm(SESSION, TRACE, true, 10, 20, 30, null, null);
    }
    for (int i = 0; i < 3; i++) {
      insertTool(SESSION, TRACE, "http_get");
    }
    // AUTOINCREMENT 在 DELETE 之后不会回退，期望值从库里取，而不是假设从 1 开始。
    List<Long> expectedLlmIds =
        jdbcTemplate.queryForList("SELECT id FROM llm_calls ORDER BY id DESC", Long.class);
    List<Long> expectedToolIds =
        jdbcTemplate.queryForList("SELECT id FROM tool_invocations ORDER BY id DESC", Long.class);

    List<Long> seenLlmIds = new ArrayList<>();
    Long llmCursor = null;
    int llmPages = 0;
    while (true) {
      AuditPage page =
          reader.readBySessionId(SESSION, new AuditQuery(2, llmCursor), new AuditQuery(50, null));
      llmPages++;
      seenLlmIds.addAll(
          page.llmCalls().items().stream().map(RunAuditReader.LlmCallAuditRecord::id).toList());
      if (!page.llmCalls().hasMore()) {
        assertThat(page.llmCalls().nextCursor()).isNull();
        break;
      }
      assertThat(page.llmCalls().nextCursor()).isNotNull();
      llmCursor = page.llmCalls().nextCursor();
    }

    assertThat(llmPages).isEqualTo(3);
    assertThat(seenLlmIds).containsExactlyElementsOf(expectedLlmIds).doesNotHaveDuplicates();

    List<Long> seenToolIds = new ArrayList<>();
    Long toolCursor = null;
    while (true) {
      AuditPage page =
          reader.readBySessionId(SESSION, new AuditQuery(50, null), new AuditQuery(2, toolCursor));
      seenToolIds.addAll(
          page.toolInvocations().items().stream()
              .map(RunAuditReader.ToolInvocationAuditRecord::id)
              .toList());
      if (!page.toolInvocations().hasMore()) {
        break;
      }
      toolCursor = page.toolInvocations().nextCursor();
    }
    assertThat(seenToolIds).containsExactlyElementsOf(expectedToolIds).doesNotHaveDuplicates();
  }

  @Test
  @DisplayName("首页不满不返回游标，满页返回最后一条 id")
  void cursorBoundaries() {
    for (int i = 0; i < 3; i++) {
      insertLlm(SESSION, TRACE, true, 1, 2, 3, null, null);
    }
    List<Long> ids =
        jdbcTemplate.queryForList("SELECT id FROM llm_calls ORDER BY id DESC", Long.class);
    AuditPage exact =
        reader.readBySessionId(SESSION, new AuditQuery(3, null), new AuditQuery(50, null));
    assertThat(exact.llmCalls().items()).hasSize(3);
    assertThat(exact.llmCalls().hasMore()).isFalse();
    assertThat(exact.llmCalls().nextCursor()).isNull();

    AuditPage oneShort =
        reader.readBySessionId(SESSION, new AuditQuery(2, null), new AuditQuery(50, null));
    assertThat(oneShort.llmCalls().items()).hasSize(2);
    assertThat(oneShort.llmCalls().hasMore()).isTrue();
    assertThat(oneShort.llmCalls().nextCursor()).isEqualTo(ids.get(1));
  }

  @Test
  @DisplayName("traceId 过滤只取本链路的记录，不串会话")
  void traceFilterIsolatesSessions() {
    insertLlm(SESSION, TRACE, true, 1, 1, 2, null, null);
    insertLlm("web:bob:default", TRACE, true, 5, 5, 10, null, null);
    insertLlm(SESSION, "other-trace", true, 100, 100, 200, null, null);

    AuditPage page =
        reader.readByTraceId(TRACE, new AuditQuery(50, null), new AuditQuery(50, null));
    assertThat(page.llmCalls().items()).hasSize(2);
    assertThat(page.llmCalls().items()).allMatch(record -> TRACE.equals(record.traceId()));
    assertThat(page.usage().promptTokens()).isEqualTo(6);
  }

  @Test
  @DisplayName("用量聚合区分 null 与 0，且不把缓存再加回 prompt/total")
  void usageAggregationKeepsThreeStates() {
    insertLlm(SESSION, TRACE, true, 10, 20, 30, 7, 3);
    insertLlm(SESSION, TRACE, true, 0, 0, 0, 0, 0);

    AuditPage page =
        reader.readBySessionId(SESSION, new AuditQuery(50, null), new AuditQuery(50, null));
    AuditUsage usage = page.usage();
    assertThat(usage.llmCallCount()).isEqualTo(2);
    assertThat(usage.promptTokens()).isEqualTo(10); // 0 参与求和，但不能被当成缺失
    assertThat(usage.completionTokens()).isEqualTo(20);
    assertThat(usage.totalTokens()).isEqualTo(30);
    assertThat(usage.cacheReadTokens()).isEqualTo(7);
    assertThat(usage.cacheWriteTokens()).isEqualTo(3);
    // 缓存已含在 prompt/total 内，不得重复相加
    assertThat(usage.promptTokens()).isNotEqualTo(10 + 7);
    assertThat(usage.totalTokens()).isNotEqualTo(30 + 7 + 3);
  }

  @Test
  @DisplayName("成功调用缺指标时该指标判不可用而不是按 0 相加；失败调用不计入求和")
  void missingMetricYieldsNullAndFailedCallsExcluded() {
    insertLlm(SESSION, TRACE, true, 5, 5, 10, null, null);
    insertLlm(SESSION, TRACE, true, null, null, null, null, null);
    insertLlm(SESSION, TRACE, false, 999, 999, 999, 999, 999);

    AuditUsage usage =
        reader.readBySessionId(SESSION, new AuditQuery(50, null), new AuditQuery(50, null)).usage();
    assertThat(usage.llmCallCount()).isEqualTo(3);
    assertThat(usage.promptTokens()).isNull();
    assertThat(usage.completionTokens()).isNull();
    assertThat(usage.totalTokens()).isNull();
    assertThat(usage.cacheReadTokens()).isNull();
    assertThat(usage.cacheWriteTokens()).isNull();
  }

  @Test
  @DisplayName("空页返回空切片且用量全 null、条数 0")
  void emptyResult() {
    AuditPage page =
        reader.readBySessionId(SESSION, new AuditQuery(50, null), new AuditQuery(50, null));
    assertThat(page.llmCalls().items()).isEmpty();
    assertThat(page.toolInvocations().items()).isEmpty();
    assertThat(page.llmCalls()).isEqualTo(AuditSlice.empty());
    AuditUsage usage = page.usage();
    assertThat(usage.llmCallCount()).isZero();
    assertThat(usage.promptTokens()).isNull();
  }

  @Test
  @DisplayName("limit 越界与空会话标识在构造/入口即拒绝")
  void invalidArgumentsRejected() {
    assertThat(
            org.junit.jupiter.api.Assertions.assertThrows(
                IllegalArgumentException.class, () -> new AuditQuery(0, null)))
        .hasMessageContaining("limit");
    assertThat(
            org.junit.jupiter.api.Assertions.assertThrows(
                IllegalArgumentException.class,
                () ->
                    reader.readBySessionId("  ", new AuditQuery(1, null), new AuditQuery(1, null))))
        .hasMessageContaining("sessionId");
    assertThat(
            org.junit.jupiter.api.Assertions.assertThrows(
                IllegalArgumentException.class,
                () -> reader.readByTraceId(null, new AuditQuery(1, null), new AuditQuery(1, null))))
        .hasMessageContaining("traceId");
  }

  @Test
  @DisplayName("错误文本读出时脱敏，与按 runId 读取同口径")
  void errorMessageIsSanitized() {
    insertLlm(
        SESSION,
        TRACE,
        false,
        null,
        null,
        null,
        null,
        null,
        "Authorization: Bearer sk-abcdefghijklmnop");
    AuditPage page =
        reader.readBySessionId(SESSION, new AuditQuery(50, null), new AuditQuery(50, null));
    assertThat(page.llmCalls().items().get(0).errorMessage()).doesNotContain("sk-abcdefghijklmnop");
  }

  private void insertLlm(
      String sessionId,
      String traceId,
      boolean success,
      Integer prompt,
      Integer completion,
      Integer total,
      Integer cacheRead,
      Integer cacheWrite) {
    insertLlm(sessionId, traceId, success, prompt, completion, total, cacheRead, cacheWrite, null);
  }

  private void insertLlm(
      String sessionId,
      String traceId,
      boolean success,
      Integer prompt,
      Integer completion,
      Integer total,
      Integer cacheRead,
      Integer cacheWrite,
      String errorMessage) {
    jdbcTemplate.update(
        """
        INSERT INTO llm_calls (session_id, run_id, attempt_index, provider, model,
          prompt_tokens, completion_tokens, total_tokens, cache_read_tokens, cache_write_tokens,
          trace_id, success, error_message, duration_ms, created_at)
        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
        """,
        sessionId,
        "run-" + sessionId,
        1,
        "deepseek",
        "deepseek-chat",
        prompt,
        completion,
        total,
        cacheRead,
        cacheWrite,
        traceId,
        success ? 1 : 0,
        errorMessage,
        12L,
        SAME_INSTANT);
  }

  private void insertTool(String sessionId, String traceId, String toolName) {
    jdbcTemplate.update(
        """
        INSERT INTO tool_invocations (session_id, run_id, tool_call_id, execution_mode, tool_name,
          input_json, result_json, success, error_message, duration_ms, trace_id, created_at)
        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
        """,
        sessionId,
        "run-" + sessionId,
        "call-1",
        "REAL",
        toolName,
        "{}",
        "ok",
        1,
        null,
        5L,
        traceId,
        SAME_INSTANT);
  }
}
