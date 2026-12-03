package com.sableos.storage.prompt;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.prompt.ToolResultRef;
import com.sableos.core.prompt.ToolResultRefContent;
import com.sableos.core.prompt.ToolResultRefStatus;
import com.sableos.core.prompt.ToolResultRefStore;
import com.sableos.core.session.Session;
import com.sableos.core.tool.ToolResult;
import com.sableos.storage.JpaSessionManager;
import com.sableos.storage.SessionRepository;
import com.sableos.storage.StorageTestApplication;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** 019 T012：V9 建表、引用幂等登记、跨会话隔离、缓存失效回退与不可用状态。 */
@SpringBootTest(classes = StorageTestApplication.class)
class JpaToolResultRefStoreTest {

  private static final String DB_URL = "jdbc:sqlite:" + tempDbPath();
  private static final String SESSION_A = "web:alice:daily";
  private static final String SESSION_B = "web:bob:daily";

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
      Path path = Files.createTempFile("sableos-tool-ref-store-", ".db");
      path.toFile().deleteOnExit();
      return path.toAbsolutePath().toString();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  @Autowired private JpaToolResultRefStore store;
  @Autowired private ToolResultRefRepository refRepository;
  @Autowired private JpaSessionManager sessionManager;
  @Autowired private SessionRepository sessionRepository;
  @Autowired private JdbcTemplate jdbcTemplate;

  @BeforeEach
  void clean() {
    refRepository.deleteAll();
    sessionRepository.deleteAll();
  }

  @Test
  @DisplayName("V9建表_引用与摘要两表列齐_迁移历史含V9")
  void tables_haveRequiredColumns_andFlywayV9() {
    Set<String> refColumns = columnNames("tool_result_refs");
    assertThat(refColumns)
        .contains(
            "ref_id",
            "session_id",
            "run_id",
            "tool_invocation_id",
            "tool_call_id",
            "message_index",
            "tool_name",
            "original_chars",
            "original_tokens_est",
            "snippet_text",
            "content_sha256",
            "storage_kind",
            "cached_content",
            "artifact_id",
            "status",
            "created_at",
            "expires_at");
    Set<String> summaryColumns = columnNames("session_summaries");
    assertThat(summaryColumns)
        .contains(
            "id",
            "session_id",
            "summary_version",
            "history_version",
            "covered_until_index",
            "covered_digest",
            "summary_text",
            "summary_tokens",
            "status",
            "run_id",
            "llm_call_id",
            "error_message",
            "created_at",
            "updated_at");
    List<Map<String, Object>> applied =
        jdbcTemplate.queryForList(
            "select version from flyway_schema_history order by installed_rank");
    assertThat(applied.stream().map(row -> String.valueOf(row.get("version"))).toList())
        .contains("9");
  }

  @Test
  @DisplayName("同一会话同一下标幂等复用同一引用，原文不写入session表")
  void getOrCreate_isIdempotentPerMessage() {
    seedSessionWithToolResult(SESSION_A, "长网页正文".repeat(50));
    ToolResultRefStore.CreateToolResultRefCommand command =
        command(SESSION_A, 2, "长网页正文".repeat(50));

    ToolResultRef first = store.getOrCreate(command);
    ToolResultRef second = store.getOrCreate(command);

    assertThat(second.refId()).isEqualTo(first.refId());
    assertThat(store.listBySession(SESSION_A)).hasSize(1);
    assertThat(first.contentSha256()).hasSize(64);
    assertThat(first.originalChars()).isEqualTo("长网页正文".repeat(50).length());
    // sessions.messages_json 未被替换成片段
    String messagesJson =
        jdbcTemplate.queryForObject(
            "select messages_json from sessions where session_id = ?", String.class, SESSION_A);
    assertThat(messagesJson).contains("长网页正文".repeat(50));
  }

  @Test
  @DisplayName("引用读取强制会话过滤：跨会话 find / readContent 为空")
  void crossSessionAccess_isRejected() {
    seedSessionWithToolResult(SESSION_A, "会话A原文".repeat(30));
    ToolResultRef ref = store.getOrCreate(command(SESSION_A, 2, "会话A原文".repeat(30)));

    assertThat(store.find(SESSION_A, ref.refId())).isPresent();
    assertThat(store.find(SESSION_B, ref.refId())).isEmpty();
    assertThat(store.readContent(SESSION_B, ref.refId(), 0, 100)).isEmpty();
  }

  @Test
  @DisplayName("派生缓存被034清理后回退读原始会话历史，状态为FALLBACK_RAW_RECORD")
  void cacheExpiry_fallsBackToRawHistory() {
    String original = "原始网页正文".repeat(40);
    seedSessionWithToolResult(SESSION_A, original);
    ToolResultRef ref =
        store.getOrCreate(
            new ToolResultRefStore.CreateToolResultRefCommand(
                SESSION_A,
                "run-1",
                null,
                "call-1",
                2,
                "web_fetch",
                original,
                estimatedTokens("web_fetch", original),
                "[tref_compact]",
                Instant.now().plusSeconds(3600)));

    assertThat(store.readContent(SESSION_A, ref.refId(), 0, 100).orElseThrow().effectiveStatus())
        .isEqualTo(ToolResultRefStatus.AVAILABLE);

    // 模拟 034 清理：外置缓存被删，行标 CACHE_EXPIRED
    jdbcTemplate.update(
        "update tool_result_refs set status = 'CACHE_EXPIRED', cached_content = null, artifact_id = 'art-1' where ref_id = ?",
        ref.refId());

    ToolResultRefContent content = store.readContent(SESSION_A, ref.refId(), 0, 100).orElseThrow();
    assertThat(content.effectiveStatus()).isEqualTo(ToolResultRefStatus.FALLBACK_RAW_RECORD);
    assertThat(content.content()).isEqualTo(original.substring(0, 100));
    assertThat(content.totalChars()).isEqualTo(original.length());

    // 034 回调按 artifactId 标记过期
    assertThat(store.markCacheExpiredByArtifactId("art-1")).isZero();
  }

  @Test
  @DisplayName("缓存与原始历史都不可得时返回可识别的 EXPIRED / UNAVAILABLE，不伪造空串")
  void bothSourcesGone_reportsStructuredStatus() {
    // 不写 sessions 行：原始历史不可得；缓存已过保留期且副本已被清理
    ToolResultRef ref = store.getOrCreate(command(SESSION_A, 7, "只有缓存".repeat(20)));
    jdbcTemplate.update(
        "update tool_result_refs set status = 'CACHE_EXPIRED', cached_content = null,"
            + " expires_at = ? where ref_id = ?",
        java.sql.Timestamp.from(Instant.now().minusSeconds(3600)),
        ref.refId());

    ToolResultRefContent content = store.readContent(SESSION_A, ref.refId(), 0, 100).orElseThrow();
    assertThat(content.content()).isNull();
    assertThat(content.effectiveStatus()).isEqualTo(ToolResultRefStatus.EXPIRED);
    assertThat(content.unavailableReason()).isNotBlank();
  }

  @Test
  @DisplayName("Minor 7：入库复用调用方 refId，与片段里写的引用 ID 一致")
  void getOrCreate_reusesCallerRefId() {
    String original = "正文".repeat(50);
    seedSessionWithToolResult(SESSION_A, original);
    String refId = "tref_0123456789abcdef";

    ToolResultRef ref =
        store.getOrCreate(
            new ToolResultRefStore.CreateToolResultRefCommand(
                refId,
                SESSION_A,
                "run-1",
                null,
                "call-1",
                2,
                "web_fetch",
                original,
                10,
                "[snippet ref_id: " + refId + "]",
                null));

    assertThat(ref.refId()).isEqualTo(refId);
    assertThat(store.find(SESSION_A, refId)).isPresent();
    assertThat(store.readContent(SESSION_A, refId, 0, 10)).isPresent();
  }

  private void seedSessionWithToolResult(String sessionId, String toolContent) {
    Session session = new Session(sessionId, "daily", "web", sessionId.split(":")[1]);
    session.appendUserMessage("抓取网页");
    session.appendAssistantMessage(
        new com.sableos.core.provider.ProviderResponse(
            null,
            List.of(new com.sableos.core.provider.ToolCallRequest("call-1", "web_fetch", "{}")),
            null));
    session.appendToolResult("web_fetch", ToolResult.success(toolContent));
    sessionManager.save(session);
  }

  private static ToolResultRefStore.CreateToolResultRefCommand command(
      String sessionId, int messageIndex, String content) {
    return new ToolResultRefStore.CreateToolResultRefCommand(
        sessionId,
        null,
        null,
        null,
        messageIndex,
        "web_fetch",
        content,
        estimatedTokens("web_fetch", content),
        "[tref_compact]",
        null);
  }

  private static int estimatedTokens(String toolName, String content) {
    return Math.max(1, (content.length() + toolName.length()) / 3);
  }

  private Set<String> columnNames(String table) {
    return jdbcTemplate.queryForList("pragma table_info('" + table + "')").stream()
        .map(row -> String.valueOf(row.get("name")))
        .collect(Collectors.toSet());
  }
}
