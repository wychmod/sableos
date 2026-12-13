package com.sableos.core.security;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.core.interaction.CompositeTargetVersionResolver;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 048：入库前参数最小化的白名单口径。
 *
 * <p>本类只钉「规则本体」：哪些字段留、哪些隐藏、指纹怎么算、未知工具与非法入参如何保守处理。落库与查询投影的 端到端断言在 storage 与 boot 的用例里。
 */
class ToolAuditArgumentMinimizerTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final String SECRET = "sk-test-SECRET-123";

  private final ToolAuditArgumentMinimizer minimizer = new ToolAuditArgumentMinimizer();

  // ---------------------------------------------------------------- 文件类：正文与替换文本必须消失

  @Test
  @DisplayName("write_file：隐藏 content，保留 path 与 contentChars，指纹按原文算")
  void writeFileHidesContent() throws Exception {
    String content = "line-1\napi_key=" + SECRET + "\nline-3\n";
    String raw =
        MAPPER.writeValueAsString(java.util.Map.of("path", "/ws/notes.txt", "content", content));

    JsonNode out = json(minimizer.minimize("write_file", raw));

    assertThat(out.path("toolName").asText()).isEqualTo("write_file");
    assertThat(out.path("operation").asText()).isEqualTo("write");
    assertThat(out.path("path").asText()).isEqualTo("/ws/notes.txt");
    assertThat(out.path("contentChars").asInt()).isEqualTo(content.length());
    assertThat(out.path("redactedKeys")).isEmpty();
    assertThat(out.path("minimized").asBoolean()).isTrue();
    assertThat(out.has("content")).isFalse();
    assertThat(out.toString()).doesNotContain(SECRET).doesNotContain("line-1");
    assertThat(out.path("paramsHash").asText())
        .isEqualTo(CompositeTargetVersionResolver.paramsHash("write_file", raw));
  }

  @Test
  @DisplayName("edit_file：隐藏 oldString / newString，保留 path 与替换后文本长度")
  void editFileHidesBothStrings() throws Exception {
    String raw =
        MAPPER.writeValueAsString(
            java.util.Map.of(
                "path", "/ws/a.md",
                "oldString", "token = " + SECRET,
                "newString", "token = [REDACTED]"));

    JsonNode out = json(minimizer.minimize("edit_file", raw));

    assertThat(out.path("operation").asText()).isEqualTo("replace");
    assertThat(out.path("path").asText()).isEqualTo("/ws/a.md");
    assertThat(out.path("newStringChars").asInt()).isEqualTo("token = [REDACTED]".length());
    assertThat(out.has("oldString")).isFalse();
    assertThat(out.has("newString")).isFalse();
    assertThat(out.toString()).doesNotContain(SECRET);
  }

  @Test
  @DisplayName("multi_edit：隐藏每一条 edits 的正文，留 editCount 与每条 replaceAll 标志（049 / N-5）")
  void multiEditKeepsCountAndReplaceAllFlags() throws Exception {
    String raw =
        """
        {"path":"/ws/x.txt","edits":[
          {"oldString":"a","newString":"b","replaceAll":false},
          {"oldString":"c","newString":"d","replaceAll":true},
          {"oldString":"e","newString":"f"}
        ]}
        """;

    JsonNode out = json(minimizer.minimize("multi_edit", raw));

    assertThat(out.path("operation").asText()).isEqualTo("multi-replace");
    assertThat(out.path("path").asText()).isEqualTo("/ws/x.txt");
    assertThat(out.path("editCount").asInt()).isEqualTo(3);
    // 048 Clarification 承诺「条数 + 每条 replaceAll」：缺失标志按工具侧口径折成 false。
    assertThat(out.path("replaceAllFlags")).hasSize(3);
    assertThat(out.path("replaceAllFlags").get(0).asBoolean()).isFalse();
    assertThat(out.path("replaceAllFlags").get(1).asBoolean()).isTrue();
    assertThat(out.path("replaceAllFlags").get(2).asBoolean()).isFalse();
    assertThat(out.has("edits")).isFalse();
    // 替换正文一个字符都不该出现
    assertThat(out.toString())
        .doesNotContain("\"a\"")
        .doesNotContain("\"b\"")
        .doesNotContain("\"c\"")
        .doesNotContain("\"e\"");
  }

  @Test
  @DisplayName("multi_edit：replaceAll 给非布尔值时折成 false，不透传原值（049 / N-5）")
  void multiEditNonBooleanReplaceAllFoldsToFalse() throws Exception {
    String raw =
        """
        {"path":"/ws/y.txt","edits":[
          {"oldString":"SECRET_A","newString":"SECRET_B","replaceAll":"yes-SECRET_A"},
          {"oldString":"SECRET_C","newString":"SECRET_D","replaceAll":true}
        ]}
        """;

    JsonNode out = json(minimizer.minimize("multi_edit", raw));

    assertThat(out.path("replaceAllFlags").get(0).asBoolean()).isFalse();
    assertThat(out.path("replaceAllFlags").get(1).asBoolean()).isTrue();
    // 非布尔取值的原文不得借标志字段回流进审计。
    assertThat(out.toString()).doesNotContain("yes-SECRET_A");
  }

  // ---------------------------------------------------------------- 凭据键：值绝不出现

  @Test
  @DisplayName("凭据类键即便在保留字段里也只进 redactedKeys，不入库任何值（含长度）")
  void credentialKeysNeverPersistValues() throws Exception {
    String raw =
        MAPPER.writeValueAsString(
            java.util.Map.of(
                "path",
                "/ws/b.txt",
                "content",
                "x",
                "authorization",
                "Bearer " + SECRET,
                "apiKey",
                SECRET,
                "password",
                SECRET));

    JsonNode out = json(minimizer.minimize("write_file", raw));

    assertThat(out.toString()).doesNotContain(SECRET).doesNotContain("Bearer");
    assertThat(out.path("redactedKeys").toString())
        .contains("authorization")
        .contains("apiKey")
        .contains("password");
  }

  @Test
  @DisplayName("保留字段里的字符串值仍经脱敏：token 被塞进 path 也会被擦")
  void retainedFieldValueIsSanitized() throws Exception {
    String raw =
        MAPPER.writeValueAsString(
            java.util.Map.of("path", "/ws/" + SECRET + ".txt", "content", "x"));

    JsonNode out = json(minimizer.minimize("write_file", raw));

    assertThat(out.path("path").asText()).isEqualTo("/ws/[REDACTED].txt");
    assertThat(out.toString()).doesNotContain(SECRET);
  }

  // ---------------------------------------------------------------- 未知工具：保守默认

  @Test
  @DisplayName("未登记工具只留 toolName / paramsHash / argumentKeys，零值")
  void unknownToolKeepsKeysOnly() throws Exception {
    String raw =
        MAPPER.writeValueAsString(
            java.util.Map.of("blob", SECRET, "count", 3, "nested", java.util.Map.of("k", "v")));

    JsonNode out = json(minimizer.minimize("mcp__filesystem__write_file", raw));

    assertThat(out.path("toolName").asText()).isEqualTo("mcp__filesystem__write_file");
    assertThat(out.path("operation").asText()).isEqualTo("unknown");
    assertThat(out.path("argumentKeys").toString())
        .contains("blob")
        .contains("count")
        .contains("nested");
    assertThat(out.has("blob")).isFalse();
    assertThat(out.has("count")).isFalse();
    assertThat(out.toString()).doesNotContain(SECRET).doesNotContain("\"v\"");
  }

  @Test
  @DisplayName("键名本身也会过脱敏：拿秘密当键名不会漏进 argumentKeys")
  void unknownToolSanitizesKeyNames() throws Exception {
    String raw = "{\"" + SECRET + "\":\"value\"}";

    JsonNode out = json(minimizer.minimize("mcp__weird__tool", raw));

    assertThat(out.toString()).doesNotContain(SECRET);
  }

  // ---------------------------------------------------------------- 边界：null / 空 / 非法 / 非对象

  @Test
  @DisplayName("null 入参返回 null（不补 {}、不造假摘要）")
  void nullArgumentsStayNull() {
    assertThat(minimizer.minimize("write_file", null)).isNull();
  }

  @Test
  @DisplayName("非法 JSON 不落原文，只留 unparsed 与原文指纹")
  void malformedJsonKeepsFingerprintOnly() {
    String raw = "{not-json " + SECRET;

    JsonNode out = json(minimizer.minimize("write_file", raw));

    assertThat(out.path("operation").asText()).isEqualTo("unparsed");
    assertThat(out.toString()).doesNotContain(SECRET);
    assertThat(out.path("paramsHash").asText())
        .isEqualTo(CompositeTargetVersionResolver.paramsHash("write_file", raw));
  }

  @Test
  @DisplayName("非对象 JSON（数组 / 标量）同样按 unparsed 处理")
  void nonObjectJsonIsUnparsed() {
    assertThat(json(minimizer.minimize("write_file", "[\"a\",\"b\"]")).path("operation").asText())
        .isEqualTo("unparsed");
    assertThat(json(minimizer.minimize("write_file", "\"plain\"")).path("operation").asText())
        .isEqualTo("unparsed");
  }

  @Test
  @DisplayName("空白入参按空对象处理，仍是合法的最小化形态")
  void blankArgumentsTreatedAsEmptyObject() {
    JsonNode out = json(minimizer.minimize("write_file", "  "));

    assertThat(out.path("operation").asText()).isEqualTo("write");
    assertThat(out.path("minimized").asBoolean()).isTrue();
    assertThat(out.path("paramsHash").asText())
        .isEqualTo(CompositeTargetVersionResolver.paramsHash("write_file", ""));
  }

  // ---------------------------------------------------------------- 目标与摘要：对账字段必须在

  @Test
  @DisplayName("shell：argv 是操作摘要，逐项脱敏保留；条数另记")
  void shellKeepsSanitizedArgvSummary() throws Exception {
    String raw =
        MAPPER.writeValueAsString(
            java.util.Map.of(
                "executable",
                "git",
                "arguments",
                List.of("log", "--pretty=format:%H", "--token=" + SECRET)));

    JsonNode out = json(minimizer.minimize("shell", raw));

    assertThat(out.path("executable").asText()).isEqualTo("git");
    assertThat(out.path("argumentCount").asInt()).isEqualTo(3);
    assertThat(out.path("arguments").isArray()).isTrue();
    assertThat(out.path("arguments").get(0).asText()).isEqualTo("log");
    assertThat(out.toString()).doesNotContain(SECRET);
  }

  @Test
  @DisplayName("http_post：URL 去掉 query（token 常在 query 里），body 只留长度")
  void httpPostStripsQueryAndHidesBody() throws Exception {
    String raw =
        MAPPER.writeValueAsString(
            java.util.Map.of(
                "url", "https://api.example.com/hooks?token=" + SECRET, "body", "{\"x\":1}"));

    JsonNode out = json(minimizer.minimize("http_post", raw));

    assertThat(out.path("url").asText()).isEqualTo("https://api.example.com/hooks");
    assertThat(out.path("bodyChars").asInt()).isEqualTo(7);
    assertThat(out.has("body")).isFalse();
    assertThat(out.toString()).doesNotContain(SECRET);
  }

  @Test
  @DisplayName("notify：隐藏 content、保留渠道名")
  void notifyHidesContent() throws Exception {
    String raw =
        MAPPER.writeValueAsString(java.util.Map.of("channel", "ops", "content", "部署失败 " + SECRET));

    JsonNode out = json(minimizer.minimize("notify", raw));

    assertThat(out.path("channel").asText()).isEqualTo("ops");
    assertThat(out.has("content")).isFalse();
    assertThat(out.toString()).doesNotContain(SECRET);
  }

  @Test
  @DisplayName("file_change_rollback：自造的 {runId, changeId} 原样保留（回退对账的唯一键）")
  void rollbackAuditKeepsItsTwoKeys() {
    JsonNode out =
        json(
            minimizer.minimize(
                "file_change_rollback", "{\"runId\":\"r-1\",\"changeId\":\"chg_1\"}"));

    assertThat(out.path("runId").asText()).isEqualTo("r-1");
    assertThat(out.path("changeId").asText()).isEqualTo("chg_1");
    assertThat(out.path("operation").asText()).isEqualTo("rollback");
  }

  // ---------------------------------------------------------------- 完整性：新增内置工具必须登记

  @Test
  @DisplayName("已登记工具集覆盖全部内置工具名（新增工具漏登记会在这里失败）")
  void allBuiltinToolsHaveExplicitRules() {
    assertThat(ToolAuditArgumentMinimizer.registeredToolNames())
        .contains(
            "write_file",
            "edit_file",
            "multi_edit",
            "read_file",
            "list_dir",
            "grep",
            "glob",
            "shell",
            "http_get",
            "http_post",
            "notify",
            "ask_user",
            "todo_write",
            "read_todos",
            "web_search",
            "web_fetch",
            "save_memory",
            "recall_memory",
            "load_skill_body",
            "load_skill_resource",
            "read_tool_result",
            "discover_tools",
            "delegate_task",
            "query_work_order",
            "team_task_list",
            "team_task_create",
            "team_task_claim",
            "team_task_update",
            "file_change_rollback");
  }

  @Test
  @DisplayName("isMinimized 只认「三键齐全」的最小化形态；伪造型、历史原文与空值都判 false")
  void isMinimizedOnlyAcceptsNewShape() {
    // 真实输出：本类自己产出的形状必须被认出来。
    String real =
        new ToolAuditArgumentMinimizer()
            .minimize("write_file", "{\"path\":\"/ws/a.txt\",\"content\":\"hi\"}");
    assertThat(ToolAuditArgumentMinimizer.isMinimized(real)).isTrue();
    // 非法 JSON 的占位形状同样是「三键齐全」，也要被认出来。
    assertThat(ToolAuditArgumentMinimizer.isMinimized(minimizer.minimize("write_file", "{oops")))
        .isTrue();

    // fail-closed：历史行若恰好由模型伪造出单键 {"minimized":true}，不能当成已最小化——否则读取侧会把
    // 原始入参（这里就是 "bj"）当作摘要回显出去。
    assertThat(ToolAuditArgumentMinimizer.isMinimized("{\"minimized\":true}")).isFalse();
    assertThat(ToolAuditArgumentMinimizer.isMinimized("{\"minimized\":true,\"city\":\"bj\"}"))
        .isFalse();
    assertThat(ToolAuditArgumentMinimizer.isMinimized("{\"city\":\"bj\"}")).isFalse();
    assertThat(ToolAuditArgumentMinimizer.isMinimized("{}")).isFalse();
    assertThat(ToolAuditArgumentMinimizer.isMinimized("not-json")).isFalse();
    assertThat(ToolAuditArgumentMinimizer.isMinimized("[1,2]")).isFalse();
    assertThat(ToolAuditArgumentMinimizer.isMinimized(null)).isFalse();
    assertThat(ToolAuditArgumentMinimizer.isMinimized("  ")).isFalse();
  }

  @Test
  @DisplayName("hasExplicitRule 区分「登记过」与「走保守默认」")
  void hasExplicitRuleDistinguishesRegisteredTools() {
    assertThat(ToolAuditArgumentMinimizer.hasExplicitRule("write_file")).isTrue();
    assertThat(ToolAuditArgumentMinimizer.hasExplicitRule("mcp__x__y")).isFalse();
    assertThat(ToolAuditArgumentMinimizer.hasExplicitRule(null)).isFalse();
  }

  private static JsonNode json(String value) {
    try {
      return MAPPER.readTree(value);
    } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
      throw new AssertionError("最小化输出必须是合法 JSON：" + value, e);
    }
  }
}
