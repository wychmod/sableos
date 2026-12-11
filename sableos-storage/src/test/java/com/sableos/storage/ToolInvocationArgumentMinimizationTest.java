package com.sableos.storage;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.core.interaction.CompositeTargetVersionResolver;
import com.sableos.core.security.SensitiveDataSanitizer;
import com.sableos.core.tool.ToolExecutionMode;
import com.sableos.core.tool.ToolInvocationAuditEntry;
import com.sableos.core.trace.TraceContext;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * 048：真 SQLite + 真 Flyway 下的落库口径。
 *
 * <p>钉三件事：① {@code input_json} 不含文件正文 / 替换文本 / 假 token；② 仍含目标路径与 {@code paramsHash} （并且指纹与 022
 * 审批同一实现同值）；③ 可按 {@code runId} / {@code toolCallId} 查回。
 */
@SpringBootTest(classes = StorageTestApplication.class)
class ToolInvocationArgumentMinimizationTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final String SECRET = "sk-test-SECRET-123";
  private static final String SESSION = "web:alice:mock-agent";
  private static final String RUN_ID = "run-048";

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
      Path path = Files.createTempFile("sableos-048-", ".db");
      path.toFile().deleteOnExit();
      return path.toAbsolutePath().toString();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  @Autowired private ToolInvocationRepository repository;
  @Autowired private LlmCallRepository llmCalls;
  @Autowired private JpaToolInvocationAuditor auditor;

  @BeforeEach
  void cleanTable() {
    repository.deleteAll();
  }

  @AfterEach
  void clearTraceContext() {
    TraceContext.clear();
  }

  // ---------------------------------------------------------------- US1 + US2：写类工具

  @Test
  @DisplayName("write_file：DB 不含正文与假 token，含目标路径与 paramsHash，可按 runId / toolCallId 查回")
  void writeFilePersistsMinimizedFormOnly() throws Exception {
    String raw =
        MAPPER.writeValueAsString(
            java.util.Map.of(
                "path", "/ws/notes.txt", "content", "line-1\napi_key=" + SECRET + "\nline-3\n"));

    record("write_file", "call-write", raw);

    ToolInvocation row = findBySession(SESSION);
    String stored = row.getInputJson();
    assertThat(stored).doesNotContain(SECRET).doesNotContain("line-1");
    JsonNode json = MAPPER.readTree(stored);
    assertThat(json.path("path").asText()).isEqualTo("/ws/notes.txt");
    assertThat(json.path("contentChars").asInt())
        .isEqualTo(("line-1\napi_key=" + SECRET + "\nline-3\n").length());
    assertThat(json.path("minimized").asBoolean()).isTrue();
    assertThat(json.path("paramsHash").asText())
        .isEqualTo(CompositeTargetVersionResolver.paramsHash("write_file", raw));

    // 对账：两条关联维度都能查到同一行
    assertThat(repository.findByRunIdOrderByIdAsc(RUN_ID)).hasSize(1);
    assertThat(repository.findByRunIdAndToolCallId(RUN_ID, "call-write")).hasSize(1);
  }

  @Test
  @DisplayName("edit_file：DB 不含 oldString / newString，含 path 与替换后文本长度")
  void editFilePersistsMinimizedFormOnly() throws Exception {
    String raw =
        MAPPER.writeValueAsString(
            java.util.Map.of(
                "path", "/ws/app.properties",
                "oldString", "token = " + SECRET,
                "newString", "token = rotated"));

    record("edit_file", "call-edit", raw);

    String stored = findBySession(SESSION).getInputJson();
    assertThat(stored)
        .doesNotContain(SECRET)
        .doesNotContain("oldString")
        .doesNotContain("token = rotated");
    JsonNode json = MAPPER.readTree(stored);
    assertThat(json.path("path").asText()).isEqualTo("/ws/app.properties");
    assertThat(json.path("newStringChars").asInt()).isEqualTo("token = rotated".length());
    assertThat(json.path("operation").asText()).isEqualTo("replace");
  }

  @Test
  @DisplayName("multi_edit：多条 edits 的正文全部消失，只留 editCount")
  void multiEditPersistsOnlyCount() throws Exception {
    String raw =
        """
        {"path":"/ws/x.txt","edits":[
          {"oldString":"secret-line-a","newString":"a2"},
          {"oldString":"secret-line-b","newString":"b2"}
        ]}
        """;

    record("multi_edit", "call-multi", raw);

    String stored = findBySession(SESSION).getInputJson();
    assertThat(stored).doesNotContain("secret-line-a").doesNotContain("secret-line-b");
    assertThat(MAPPER.readTree(stored).path("editCount").asInt()).isEqualTo(2);
  }

  // ---------------------------------------------------------------- FR-015：回退审计与 null 不受影响

  @Test
  @DisplayName("file_change_rollback：自造的 {runId, changeId} 原样保留（推进回退对账）")
  void rollbackAuditKeepsItsKeys() {
    record("file_change_rollback", "call-rollback", "{\"runId\":\"r-025\",\"changeId\":\"chg_1\"}");

    JsonNode json = json(findBySession(SESSION).getInputJson());
    assertThat(json.path("runId").asText()).isEqualTo("r-025");
    assertThat(json.path("changeId").asText()).isEqualTo("chg_1");
  }

  @Test
  @DisplayName("inputJson 为 null 的审计行仍为 null（不补 {}、不造摘要）")
  void nullInputStaysNull() {
    auditor.record(
        SESSION,
        RUN_ID,
        "call-none",
        "some_denied_tool",
        null,
        null,
        false,
        "拒绝执行",
        ToolExecutionMode.DENIED,
        1L);

    assertThat(findBySession(SESSION).getInputJson()).isNull();
  }

  // ---------------------------------------------------------------- 历史行：形状不被改写、读取侧识别为未最小化

  @Test
  @DisplayName("历史原始行：读取侧 inputMinimized=false 且 inputSummary=null（新增字段不引出旧明文）")
  void legacyRowsAreNotExposedThroughNewFields() {
    ToolInvocation legacy = new ToolInvocation();
    legacy.setSessionId(SESSION);
    legacy.setRunId("run-legacy");
    legacy.setToolCallId("call-legacy");
    legacy.setExecutionMode(ToolExecutionMode.REAL.name());
    legacy.setToolName("write_file");
    // 历史行：原文形态，含假 token
    legacy.setInputJson("{\"path\":\"/old.txt\",\"content\":\"" + SECRET + "\"}");
    legacy.setSuccess(true);
    legacy.setDurationMs(1L);
    repository.save(legacy);

    JpaRunAuditReader reader =
        new JpaRunAuditReader(llmCalls, repository, new SensitiveDataSanitizer(List.of()));
    var record = reader.readByRunId("run-legacy").toolInvocations().get(0);

    assertThat(record.inputMinimized()).isFalse();
    assertThat(record.inputSummary()).isNull();
    // 库里那条历史行本身没有被改写（不迁移、不回填）
    assertThat(findBySession(SESSION).getInputJson()).contains(SECRET);
  }

  @Test
  @DisplayName("历史行伪造 minimized:true：读取侧仍判 false，不把原始入参当摘要回显（fail-closed）")
  void forgedMinimizedMarkerOnLegacyRowIsNotTrusted() {
    ToolInvocation forged = new ToolInvocation();
    forged.setSessionId(SESSION);
    forged.setRunId("run-forged");
    forged.setToolCallId("call-forged");
    forged.setExecutionMode(ToolExecutionMode.REAL.name());
    forged.setToolName("write_file");
    // 历史行是模型原始入参——模型完全可以自己写出这个键。只认单键就会把 content 当摘要回显出去。
    forged.setInputJson(
        "{\"minimized\":true,\"path\":\"/old.txt\",\"content\":\"" + SECRET + "\"}");
    forged.setSuccess(true);
    forged.setDurationMs(1L);
    repository.save(forged);

    JpaRunAuditReader reader =
        new JpaRunAuditReader(llmCalls, repository, new SensitiveDataSanitizer(List.of()));
    var record = reader.readByRunId("run-forged").toolInvocations().get(0);

    assertThat(record.inputMinimized()).isFalse();
    assertThat(record.inputSummary()).isNull();
  }

  // ---------------------------------------------------------------- 辅助

  private void record(String toolName, String toolCallId, String rawArguments) {
    auditor.record(
        new ToolInvocationAuditEntry(
            SESSION,
            RUN_ID,
            toolCallId,
            ToolExecutionMode.REAL,
            toolName,
            rawArguments,
            "ok",
            true,
            null,
            3L));
  }

  private ToolInvocation findBySession(String sessionId) {
    List<ToolInvocation> rows = new ArrayList<>(repository.findAll());
    rows.sort(Comparator.comparing(ToolInvocation::getId));
    return rows.stream()
        .filter(row -> sessionId.equals(row.getSessionId()))
        .findFirst()
        .orElseThrow();
  }

  private static JsonNode json(String value) {
    try {
      return MAPPER.readTree(value);
    } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
      throw new AssertionError("落库内容必须是合法 JSON：" + value, e);
    }
  }
}
