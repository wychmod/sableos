package com.sableos.tool;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.core.tool.SableTool;
import com.sableos.core.tool.ToolResult;
import com.sableos.tool.builtin.FileTools;
import com.sableos.tool.builtin.HttpTools;
import com.sableos.tool.builtin.InMemoryTodoStore;
import com.sableos.tool.builtin.InteractionTools;
import com.sableos.tool.builtin.NotifyTools;
import com.sableos.tool.builtin.ShellTools;
import com.sableos.tool.builtin.TodoTools;
import com.sableos.tool.builtin.WebFetchTools;
import com.sableos.tool.builtin.WebSearchTools;
import com.sableos.tool.interaction.UnsupportedUserInteraction;
import com.sableos.tool.sandbox.PermissiveSandbox;
import com.sableos.tool.sandbox.Sandbox;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.web.client.RestClient;

/**
 * 契约三件套参数化遍历（课件"验收 harness"回归点）：装配同构地注册全部工具后，逐个断言 name/description/inputSchema 全非空——新工具一经注册自动纳入本遍历，
 * 漏填契约即刻挂。
 *
 * <p>037 US2 起从「只验非空」推进到「验到行为」（FR-002 ~ FR-005）：
 *
 * <ul>
 *   <li>每个工具从<b>运行时注册的 schema</b> 取 {@code required}，与源码里的 {@code @ToolParam(required = false)}
 *       交叉核对；
 *   <li>{@code read_file} 的可选参数默认值走真实执行验证（缺省第 1 行 / 缺省最多 2000 行 / 超上限夹到 2000）；
 *   <li>缺必填参数、参数类型错误返回可定位的失败结果，而不是空结果或裸 NPE；
 *   <li>「搜索无命中」与「搜索执行失败」两种语义严格分离。
 * </ul>
 *
 * <p>断言口径以现有 {@code FileToolsTest} 已钉住的行为为准（默认值、上限、失败文案都从那里来），不凭实现推断。
 */
class SableToolContractTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  /**
   * 「可选参数」的权威清单：工具名 → 声明为 {@code required = false} 的参数。
   *
   * <p>这是与源码交叉核对的基线——新增可选参数必须同时改这里，否则本测试会把 schema 漂移当成契约缺陷报出来； 反过来，把某个参数从可选改成必填也会在这里失败。
   */
  private static final Map<String, List<String>> OPTIONAL_PARAMETERS = optionalParameters();

  private static Map<String, List<String>> optionalParameters() {
    Map<String, List<String>> declared = new java.util.LinkedHashMap<>();
    // 025 起的七个文件工具：除 read_file 的两个分页参数外全部必填
    declared.put("read_file", List.of("offset", "limit"));
    declared.put("write_file", List.of());
    declared.put("list_dir", List.of());
    declared.put("edit_file", List.of());
    declared.put("multi_edit", List.of());
    declared.put("grep", List.of());
    declared.put("glob", List.of());
    declared.put("shell", List.of());
    declared.put("http_get", List.of());
    declared.put("http_post", List.of());
    declared.put("ask_user", List.of("options", "allowNote"));
    declared.put("web_search", List.of());
    declared.put("web_fetch", List.of("maxChars"));
    declared.put("todo_write", List.of());
    // 050：skillName 与 path 都是必填，没有可选参数
    declared.put("load_skill_body", List.of());
    declared.put("load_skill_resource", List.of());
    return Map.copyOf(declared);
  }

  /** 按运行时装配同构构造注册表：内置五（注解管道）+ NotifyTools（空渠道表，直接实现），返回全部已注册工具。 */
  static Stream<Arguments> allRegisteredTools() {
    return registry().all().stream().map(tool -> Arguments.of(tool.getName(), tool));
  }

  /** 与生产装配同构的测试注册表（文件工具用放行沙箱，不触盘的操作不依赖工作区）。 */
  static ToolRegistry registry() {
    Sandbox sandbox = new PermissiveSandbox();
    RestClient restClient = RestClient.create();
    ToolRegistry registry = new ToolRegistry();
    registry.registerAnnotated(new FileTools(sandbox));
    registry.registerAnnotated(new ShellTools(sandbox));
    registry.registerAnnotated(new HttpTools(sandbox, restClient));
    registry.registerAnnotated(new InteractionTools(new UnsupportedUserInteraction()));
    registry.registerAnnotated(new WebSearchTools(query -> List.of()));
    registry.registerAnnotated(new WebFetchTools(sandbox, restClient));
    registry.registerAnnotated(new TodoTools(new InMemoryTodoStore()));
    // 028 / 050：Skill 工具只依赖 ContextLoader，契约三件套（name / description / schema）同样必须完整。
    // 本方法不执行工具方法，故用 mock 的加载器即可（真正的路径校验由 ContextLoader 自己的用例覆盖）。
    registry.registerAnnotated(
        new com.sableos.tool.builtin.SkillTools(
            org.mockito.Mockito.mock(com.sableos.core.context.ContextLoader.class)));
    registry.register(new NotifyTools(sandbox, (target, content) -> {}, Map.of()));
    return registry;
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("allRegisteredTools")
  @org.junit.jupiter.api.DisplayName("每个工具的契约三件套都不能缺")
  void everyTool_hasContractTriple(String name, SableTool tool) {
    assertThat(tool.getName()).isNotBlank();
    assertThat(tool.getDescription()).isNotBlank();
    assertThat(tool.getInputSchema()).isNotBlank();
  }

  // ---------- FR-002：required 与声明交叉核对 ----------

  @ParameterizedTest(name = "{0}")
  @MethodSource("allRegisteredTools")
  @DisplayName("每个工具的 required 与声明一致：必填非空、可选不进 required、且都出现在 properties")
  void everyTool_declaresRequiredAndOptionalParametersConsistently(String name, SableTool tool)
      throws IOException {
    JsonNode schema = MAPPER.readTree(tool.getInputSchema());
    JsonNode properties = schema.get("properties");
    JsonNode required = schema.get("required");

    assertThat(properties).as("%s 的 schema 必须有 properties", name).isNotNull();
    assertThat(required).as("%s 的 schema 必须有 required 数组", name).isNotNull();
    assertThat(required.isArray()).as("%s 的 required 必须是数组", name).isTrue();

    List<String> requiredNames = strings(required);
    List<String> optionalNames = optionalOf(name);

    for (String optionalName : optionalNames) {
      assertThat(requiredNames)
          .as("%s 的 %s 声明为可选，不得出现在 required 里", name, optionalName)
          .doesNotContain(optionalName);
    }
    for (String optional : optionalNames) {
      assertThat(properties.has(optional))
          .as("%s 声明为可选的 %s 必须出现在 properties 里", name, optional)
          .isTrue();
    }
    for (String requiredName : requiredNames) {
      assertThat(properties.has(requiredName))
          .as("%s 的必填参数 %s 必须出现在 properties 里", name, requiredName)
          .isTrue();
    }
  }

  @Test
  @DisplayName("文件工具的必填参数逐个点名（read_file 只要 path，写类工具要全参）")
  void fileTools_requiredParametersArePinned() throws IOException {
    ToolRegistry registry = registry();

    assertThat(requiredOf(registry, "read_file")).containsExactly("path");
    assertThat(requiredOf(registry, "write_file")).containsExactly("path", "content");
    assertThat(requiredOf(registry, "edit_file")).containsExactly("path", "oldString", "newString");
    assertThat(requiredOf(registry, "multi_edit")).containsExactly("path", "edits");
    assertThat(requiredOf(registry, "grep")).containsExactly("pattern", "path");
    assertThat(requiredOf(registry, "glob")).containsExactly("pattern", "path");
    assertThat(requiredOf(registry, "list_dir")).containsExactly("path");
  }

  // ---------- FR-003：可选参数默认值走真实执行 ----------

  @Test
  @DisplayName("read_file 省略 offset 从第 1 行开始，省略 limit 最多 2000 行，超上限夹到 2000")
  void readFile_optionalDefaultsMatchDeclaredBehaviour(@TempDir Path dir) throws IOException {
    Path file = dir.resolve("lines.txt");
    StringBuilder body = new StringBuilder();
    for (int i = 1; i <= 2005; i++) {
      body.append("line-").append(i).append('\n');
    }
    Files.writeString(file, body.toString());

    // 缺省：offset=1、limit=2000，且告知还有后续
    ToolResult defaults =
        registry().find("read_file").execute(MAPPER.readTree("{\"path\":\"" + json(file) + "\"}"));
    assertThat(defaults.success()).isTrue();
    // 注意：注解管道会把 String 返回值再 JSON 序列化一次，content 首尾带引号——断言用 contains 而非 startsWith。
    assertThat(defaults.content()).contains(String.format("%6d\tline-1", 1));
    assertThat(defaults.content()).contains(String.format("%6d\tline-2000", 2000));
    assertThat(defaults.content()).doesNotContain("line-2001");
    assertThat(defaults.content()).contains("offset=2001").contains("共 2005 行");

    // 显式超过上限：夹到 2000，并在提示里说明上限
    ToolResult clamped =
        registry()
            .find("read_file")
            .execute(
                MAPPER.readTree("{\"path\":\"" + json(file) + "\",\"offset\":1,\"limit\":999999}"));
    assertThat(clamped.success()).isTrue();
    assertThat(clamped.content()).doesNotContain("line-2001");
    assertThat(clamped.content()).contains("上限 2000");

    // 只给 offset：limit 仍按缺省 2000 生效
    ToolResult fromLine =
        registry()
            .find("read_file")
            .execute(MAPPER.readTree("{\"path\":\"" + json(file) + "\",\"offset\":3}"));
    assertThat(fromLine.success()).isTrue();
    assertThat(fromLine.content()).contains(String.format("%6d\tline-3", 3));
    assertThat(fromLine.content()).doesNotContain(String.format("%6d\tline-1", 1));
    assertThat(fromLine.content()).doesNotContain(String.format("%6d\tline-2", 2));
  }

  // ---------- FR-004：缺参与类型错误的反馈可定位 ----------

  @Test
  @DisplayName("缺必填参数返回「缺少必填参数：<名字>」的失败结果，不再是裸 NPE")
  void missingRequiredArgument_namesTheParameter() throws IOException {
    ToolRegistry registry = registry();

    for (String[] probe :
        new String[][] {
          {"write_file", "{}", "path"},
          {"write_file", "{\"path\":\"/tmp/a.txt\"}", "content"},
          {"read_file", "{}", "path"},
          {"edit_file", "{\"path\":\"/tmp/a.txt\",\"oldString\":\"x\"}", "newString"},
          {"multi_edit", "{\"path\":\"/tmp/a.txt\"}", "edits"},
          {"grep", "{\"pattern\":\"needle\"}", "path"},
          {"glob", "{\"path\":\"/tmp\"}", "pattern"},
          {"list_dir", "{}", "path"},
        }) {
      ToolResult result = registry.find(probe[0]).execute(MAPPER.readTree(probe[1]));

      assertThat(result.success()).as("%s 缺参必须失败", probe[0]).isFalse();
      assertThat(result.errorMessage())
          .as("%s 的失败原因必须点名缺的参数", probe[0])
          .contains("缺少必填参数")
          .contains(probe[2]);
    }
  }

  @Test
  @DisplayName("参数类型错误返回点名参数的失败结果，而不是被静默强转")
  void wrongArgumentType_namesTheParameter(@TempDir Path dir) throws IOException {
    // 注意：这类失败是「值存在但类型不对」，由契约校验直接返回失败结果；
    // 与「正则非法 / 路径不存在」不同——后者是工具内部抛异常、由 ToolExecutor 收成失败。
    // 两者的共同点是不能变成「（无匹配）」或裸 NPE。
    Path file = dir.resolve("a.txt");
    Files.writeString(file, "hello\n");
    ToolRegistry registry = registry();

    // 整数参数给小数：Jackson 强转会丢掉小数部分（Rounding necessary → 裸异常），这里必须先拦
    ToolResult decimalOffset =
        registry
            .find("read_file")
            .execute(MAPPER.readTree("{\"path\":\"" + json(file) + "\",\"offset\":1.5}"));
    assertThat(decimalOffset.success()).isFalse();
    assertThat(decimalOffset.errorMessage()).contains("offset").contains("整数");

    // 整数参数给非数字文本
    ToolResult textLimit =
        registry
            .find("read_file")
            .execute(MAPPER.readTree("{\"path\":\"" + json(file) + "\",\"limit\":\"many\"}"));
    assertThat(textLimit.success()).isFalse();
    assertThat(textLimit.errorMessage()).contains("limit").contains("整数");

    // 数组参数给字符串
    ToolResult stringEdits =
        registry
            .find("multi_edit")
            .execute(MAPPER.readTree("{\"path\":\"" + json(file) + "\",\"edits\":\"x\"}"));
    assertThat(stringEdits.success()).isFalse();
    assertThat(stringEdits.errorMessage()).contains("edits").contains("数组");
  }

  @Test
  @DisplayName("按 schema 声明的数字字符串仍可用：\"10\" 等价 10，不被类型校验误伤")
  void numericStringArgumentsStillAccepted(@TempDir Path dir) throws IOException {
    Path file = dir.resolve("b.txt");
    Files.writeString(file, "one\ntwo\nthree\n");

    ToolResult result =
        registry()
            .find("read_file")
            .execute(
                MAPPER.readTree(
                    "{\"path\":\"" + json(file) + "\",\"offset\":\"2\",\"limit\":\"1\"}"));

    assertThat(result.success()).isTrue();
    assertThat(result.content())
        .contains("two")
        .doesNotContain("\tone\n")
        .doesNotContain("\tone\"");
  }

  // ---------- FR-005：无命中 vs 执行失败 ----------

  @Test
  @DisplayName("搜索工具区分「无命中」与「执行失败」：占位文案 vs 可定位失败")
  void searchDistinguishesNoMatchFromFailure(@TempDir Path dir) throws IOException {
    Files.writeString(dir.resolve("a.txt"), "nothing to see");
    ToolRegistry registry = registry();

    ToolResult noMatch =
        registry
            .find("grep")
            .execute(MAPPER.readTree("{\"pattern\":\"zzz\",\"path\":\"" + json(dir) + "\"}"));
    assertThat(noMatch.success()).isTrue();
    assertThat(noMatch.content()).contains("（无匹配）").doesNotContain("异常");

    ToolResult noGlobMatch =
        registry
            .find("glob")
            .execute(MAPPER.readTree("{\"pattern\":\"**/*.rs\",\"path\":\"" + json(dir) + "\"}"));
    assertThat(noGlobMatch.success()).isTrue();
    assertThat(noGlobMatch.content()).contains("（无匹配）").doesNotContain("异常");

    // 正则非法 / 路径不存在：抛可定位的异常（ToolExecutor 收成「工具执行异常：<原因>」），
    // 绝不回落成「（无匹配）」——否则模型会以为"确实没有"，而不是"表达式写错了"。
    assertThatThrownBy(
            () ->
                registry
                    .find("grep")
                    .execute(MAPPER.readTree("{\"pattern\":\"[\",\"path\":\"" + json(dir) + "\"}")))
        .hasMessageContaining("正则表达式不合法")
        .hasMessageContaining("[");

    assertThatThrownBy(
            () ->
                registry
                    .find("grep")
                    .execute(
                        MAPPER.readTree(
                            "{\"pattern\":\"x\",\"path\":\"" + json(dir.resolve("nope")) + "\"}")))
        .hasMessageContaining("路径不存在");

    assertThatThrownBy(
            () ->
                registry
                    .find("glob")
                    .execute(MAPPER.readTree("{\"pattern\":\"[\",\"path\":\"" + json(dir) + "\"}")))
        .hasMessageContaining("glob 通配符不合法");
  }

  // ---------- 内部 ----------

  private static List<String> optionalOf(String toolName) {
    return OPTIONAL_PARAMETERS.getOrDefault(toolName, List.of());
  }

  private static List<String> requiredOf(ToolRegistry registry, String toolName)
      throws IOException {
    return strings(MAPPER.readTree(registry.find(toolName).getInputSchema()).get("required"));
  }

  private static List<String> strings(JsonNode array) {
    List<String> values = new ArrayList<>();
    if (array != null && array.isArray()) {
      Iterator<JsonNode> it = array.elements();
      while (it.hasNext()) {
        values.add(it.next().asText());
      }
    }
    return values;
  }

  /** JSON 字符串字面量转义：路径里的反斜杠必须先转，否则 Windows 上 schema 解析就挂了。 */
  private static String json(Path path) {
    return path.toString().replace("\\", "\\\\");
  }
}
