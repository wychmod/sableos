package com.sableos.tool;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.sableos.core.tool.SideEffectClass;
import com.sableos.core.tool.ToolAuthorizationService;
import com.sableos.core.tool.ToolExecutionAttributes;
import com.sableos.core.tool.ToolResult;
import com.sableos.tool.builtin.DiscoveryTools;
import com.sableos.tool.builtin.FileTools;
import com.sableos.tool.builtin.HttpTools;
import com.sableos.tool.builtin.InMemoryTodoStore;
import com.sableos.tool.builtin.InteractionTools;
import com.sableos.tool.builtin.ShellTools;
import com.sableos.tool.builtin.TodoTools;
import com.sableos.tool.builtin.WebFetchTools;
import com.sableos.tool.builtin.WebSearchTools;
import com.sableos.tool.interaction.UserInteraction;
import com.sableos.tool.sandbox.Sandbox;
import com.sableos.tool.web.SearchProvider;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.web.client.RestClient;

/**
 * 021：内置工具执行属性全量契约——只读且经验证无共享状态竞争的工具才可并行，其余一律串行屏障。
 *
 * <p>用真实注册表（{@code registerAnnotated}）验证 {@code @ToolAttributes} 能被正确解析；MCP / 自定义 {@code SableTool}
 * 未声明时保持 {@code DEFAULT_UNKNOWN}。
 */
class ToolAttributesClassificationTest {

  @Test
  @DisplayName("注册表反射解析 @ToolAttributes：只读可并行 / 写串行 / 未标注保守未知")
  void registryReadsAttributes() {
    ToolRegistry registry = new ToolRegistry();
    registry.registerAnnotated(new AnnotatedSample());

    assertThat(registry.find("read_only_parallel").executionAttributes().isParallelReadOnly())
        .isTrue();
    assertThat(registry.find("write_serial").executionAttributes().sideEffectClass())
        .isEqualTo(SideEffectClass.WRITE);
    assertThat(registry.find("unannotated").executionAttributes())
        .isEqualTo(ToolExecutionAttributes.DEFAULT_UNKNOWN);
  }

  @Test
  @DisplayName("全部内置工具逐一分类：只读的五个文件读取 / recall / 三个网络读取可并行，其余全部串行")
  void builtinToolsClassified() {
    Sandbox sandbox = mock(Sandbox.class);
    RestClient restClient = mock(RestClient.class);
    ToolRegistry registry = new ToolRegistry();
    registry.registerAnnotated(new FileTools(sandbox));
    registry.registerAnnotated(new ShellTools(sandbox));
    registry.registerAnnotated(new HttpTools(sandbox, restClient));
    registry.registerAnnotated(new InteractionTools(mock(UserInteraction.class)));
    registry.registerAnnotated(new WebSearchTools(mock(SearchProvider.class)));
    registry.registerAnnotated(new WebFetchTools(sandbox, restClient));
    registry.registerAnnotated(new TodoTools(new InMemoryTodoStore()));
    registry.registerAnnotated(
        new com.sableos.tool.builtin.ToolResultRefTools(
            mock(com.sableos.core.prompt.ToolResultRefStore.class)));
    registry.registerAnnotated(
        new DiscoveryTools(
            mock(ToolAuthorizationService.class),
            new com.sableos.core.tool.SessionToolDiscoveryState()));
    // 028 / 050：Skill 正文与包内资源都是只读、可并行（路径由 ContextLoader 强校验，无共享可变状态）。
    registry.registerAnnotated(
        new com.sableos.tool.builtin.SkillTools(
            mock(com.sableos.core.context.ContextLoader.class)));
    // save_memory / recall_memory 的注解在 sableos-memory 模块，由该模块的 MemoryToolsAttributesTest 覆盖
    // （sableos-tool 不依赖 sableos-memory，模块方向不可反转）。

    Map<String, Boolean> expectedParallel =
        Map.ofEntries(
            Map.entry("read_file", true),
            Map.entry("list_dir", true),
            Map.entry("grep", true),
            Map.entry("glob", true),
            Map.entry("web_fetch", true),
            Map.entry("web_search", true),
            Map.entry("http_get", true),
            Map.entry("read_tool_result", true),
            // 028 / 050：只读 Skill 正文与包内资源（路径全部由 ContextLoader 强校验）
            Map.entry("load_skill_body", true),
            Map.entry("load_skill_resource", true),
            Map.entry("write_file", false),
            Map.entry("edit_file", false),
            Map.entry("multi_edit", false),
            Map.entry("shell", false),
            Map.entry("http_post", false),
            Map.entry("todo_write", false),
            // 036 US2：只读但保守串行（与 todo_write 同属会话清单路径，不进入并行批次）
            Map.entry("read_todos", false),
            Map.entry("ask_user", false),
            Map.entry("discover_tools", false));

    assertThat(registry.all()).hasSizeGreaterThanOrEqualTo(expectedParallel.size());
    for (Map.Entry<String, Boolean> entry : expectedParallel.entrySet()) {
      var tool = registry.find(entry.getKey());
      assertThat(tool).as("工具 %s 已注册", entry.getKey()).isNotNull();
      assertThat(tool.executionAttributes().isParallelReadOnly())
          .as("工具 %s 的并行分类", entry.getKey())
          .isEqualTo(entry.getValue());
      assertThat(tool.executionAttributes().sideEffectClass())
          .as("工具 %s 的副作用类别非 UNKNOWN（防漏配）", entry.getKey())
          .isNotEqualTo(SideEffectClass.UNKNOWN);
    }
  }

  @Test
  @DisplayName("MCP / 自定义 SableTool 未覆写时默认 UNKNOWN 串行；notify 覆写为 EXTERNAL_NOTIFY")
  void customToolDefaultsToUnknown() {
    ToolRegistry registry = new ToolRegistry();
    registry.register(
        new com.sableos.core.tool.SableTool() {
          @Override
          public String getName() {
            return "mcp_like";
          }

          @Override
          public String getDescription() {
            return "外部来源";
          }

          @Override
          public String getInputSchema() {
            return "{\"type\":\"object\"}";
          }

          @Override
          public ToolResult execute(com.fasterxml.jackson.databind.JsonNode input) {
            throw new AssertionError("契约测试不执行");
          }
        });
    registry.register(new NotifyStub());

    assertThat(registry.find("mcp_like").executionAttributes().isParallelReadOnly()).isFalse();
    assertThat(registry.find("mcp_like").executionAttributes())
        .isEqualTo(ToolExecutionAttributes.DEFAULT_UNKNOWN);
    assertThat(registry.find("notify_stub").executionAttributes())
        .isEqualTo(ToolExecutionAttributes.EXTERNAL_NOTIFY_SERIAL);
  }

  /** 构造器不变量：写工具不能被误标为可并行。 */
  @Test
  @DisplayName("ToolExecutionAttributes 构造不变量：写操作标可并行直接拒绝")
  void attributesInvariants() {
    org.assertj.core.api.Assertions.assertThatThrownBy(
            () -> new ToolExecutionAttributes(false, true, SideEffectClass.WRITE))
        .isInstanceOf(IllegalArgumentException.class);
    org.assertj.core.api.Assertions.assertThatThrownBy(
            () -> new ToolExecutionAttributes(true, false, SideEffectClass.WRITE))
        .isInstanceOf(IllegalArgumentException.class);
  }

  private static class AnnotatedSample {

    @Tool(name = "read_only_parallel", description = "只读")
    @com.sableos.core.tool.ToolAttributes(
        readOnly = true,
        parallelizable = true,
        sideEffectClass = SideEffectClass.READ_ONLY)
    public String read(@ToolParam(description = "x") String x) {
      return x;
    }

    @Tool(name = "write_serial", description = "写")
    @com.sableos.core.tool.ToolAttributes(sideEffectClass = SideEffectClass.WRITE)
    public String write(@ToolParam(description = "x") String x) {
      return x;
    }

    @Tool(name = "unannotated", description = "未标注")
    public String plain(@ToolParam(description = "x") String x) {
      return x;
    }
  }

  private static final class NotifyStub implements com.sableos.core.tool.SableTool {

    @Override
    public String getName() {
      return "notify_stub";
    }

    @Override
    public String getDescription() {
      return "外发";
    }

    @Override
    public String getInputSchema() {
      return "{\"type\":\"object\"}";
    }

    @Override
    public ToolExecutionAttributes executionAttributes() {
      return ToolExecutionAttributes.EXTERNAL_NOTIFY_SERIAL;
    }

    @Override
    public ToolResult execute(com.fasterxml.jackson.databind.JsonNode input) {
      throw new AssertionError("契约测试不执行");
    }
  }
}
