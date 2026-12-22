package com.sableos.boot.tool;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.cli.SableOsRuntime;
import com.sableos.core.profile.Profile;
import com.sableos.core.tool.SableTool;
import com.sableos.core.tool.SideEffectClass;
import com.sableos.core.tool.ToolAttributes;
import com.sableos.core.tool.ToolCatalog;
import com.sableos.tool.ToolRegistry;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * 真实装配下的业务 {@code @Tool} Bean 扫描（{@code sableos.tools.bean-scan}）端到端验收。
 *
 * <p>用完整 {@link SableOsRuntime} 容器（真 Flyway、真内置工具、真 {@code ToolConfiguration}）证明：开启扫描并命中 {@code
 * base-packages} 时，业务 Bean 的工具真的出现在 {@link ToolRegistry} 里，且属性走同一条 {@code @ToolAttributes} 解析路径。
 *
 * <p><b>工具总数 = 内置数 + 扫描数</b>用完整内置清单来断言，而不是写一个魔法常量：内置工具增删时这条会立刻红， 而不是悄悄失去意义。
 *
 * <p>默认关闭（不登记）与同名冲突拒绝启动由 {@link ToolBeanScannerTest} 的容器级用例覆盖（那里能构造失败上下文； 完整容器起不来时没有内部状态可断言）。
 */
@SpringBootTest(classes = {SableOsRuntime.class, ToolBeanScanStartupTest.DemoConfiguration.class})
class ToolBeanScanStartupTest {

  /** 内置工具全量（{@code ToolConfiguration} 装配期注册，不含 MCP）：扫描必须一个不动。 */
  private static final List<String> BUILTIN_TOOLS =
      List.of(
          "read_file",
          "write_file",
          "edit_file",
          "multi_edit",
          "list_dir",
          "grep",
          "glob",
          "shell",
          "http_get",
          "http_post",
          "ask_user",
          "web_search",
          "web_fetch",
          "todo_write",
          "read_todos",
          "team_task_list",
          "team_task_create",
          "team_task_claim",
          "team_task_update",
          "read_tool_result",
          "discover_tools",
          "delegate_task",
          "query_work_order",
          "load_skill_body",
          "load_skill_resource",
          "notify",
          "save_memory",
          "recall_memory",
          "retrieve_knowledge");

  private static final String SCANNED_TOOL = "demo_lookup";

  private static final String DB_URL = "jdbc:sqlite:" + tempDbPath();
  private static final String WORKSPACE_DIR = tempWorkspacePath();

  @DynamicPropertySource
  static void overrideProperties(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", () -> DB_URL);
    registry.add("workspace.root", () -> WORKSPACE_DIR);
    registry.add("file.allowed_paths[0]", () -> WORKSPACE_DIR);
    registry.add("sableos.tools.bean-scan.enabled", () -> "true");
    registry.add(
        "sableos.tools.bean-scan.base-packages[0]", () -> DemoBusinessTools.class.getPackageName());
  }

  private static String tempDbPath() {
    try {
      Path path = Files.createTempFile("sableos-beanscan-", ".db");
      path.toFile().deleteOnExit();
      return path.toAbsolutePath().toString();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static String tempWorkspacePath() {
    try {
      Path path = Files.createTempDirectory("sableos-beanscan-ws-");
      path.toFile().deleteOnExit();
      return path.toAbsolutePath().toString();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  @Autowired private ToolRegistry toolRegistry;
  @Autowired private ToolCatalog toolCatalog;

  @Test
  @DisplayName("开启扫描 + 一个测试业务 Bean：工具列表里出现该工具，@ToolAttributes 原样生效")
  void scannedBusinessBeanAppearsInToolList() {
    // 「工具列表」= GET /api/v1/tools 背后的同一个 all() 快照
    assertThat(toolRegistry.all().stream().map(SableTool::getName)).contains(SCANNED_TOOL);

    SableTool scanned = toolCatalog.find(SCANNED_TOOL);
    assertThat(scanned).isNotNull();
    assertThat(scanned.getDescription()).isEqualTo("测试业务 Bean 提供的只读查询工具");
    // 021 只读声明经 registerAnnotated 反射解析，与内置工具同一条路径，没有第二套分类逻辑
    assertThat(scanned.executionAttributes().readOnly()).isTrue();
    assertThat(scanned.executionAttributes().isParallelReadOnly()).isTrue();
    assertThat(scanned.executionAttributes().sideEffectClass())
        .isEqualTo(SideEffectClass.READ_ONLY);
  }

  @Test
  @DisplayName("工具总数 = 内置数 + 扫描数，内置工具一个不少、也没有重复登记")
  void totalIsBuiltinPlusScanned() {
    List<String> names = toolRegistry.all().stream().map(SableTool::getName).toList();

    assertThat(names).containsAll(BUILTIN_TOOLS);
    // 恰好 = 内置 + 1 个扫描工具：memoryTools / skillTools 这类既有 Bean 没有被重复扫进来
    assertThat(names).hasSize(BUILTIN_TOOLS.size() + 1);
    assertThat(names.stream().filter(SCANNED_TOOL::equals).count()).isEqualTo(1);
  }

  @Test
  @DisplayName("扫描工具不改变既有可见顺序：按 Profile 声明顺序过滤时严格跟随声明")
  void scannedToolDoesNotDisturbVisibleOrder() {
    Profile profile =
        new Profile(
            "bean-scan-order",
            null,
            null,
            new Profile.ProviderRef("deepseek", "deepseek-chat", null),
            List.of("write_file", SCANNED_TOOL, "read_file"),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            new Profile.Settings(null, null));

    assertThat(toolCatalog.toolsFor(profile).stream().map(SableTool::getName))
        .containsExactly("write_file", SCANNED_TOOL, "read_file");
  }

  /** 测试业务 Bean：业务方写的普通 Bean，靠 {@code @Tool} + {@code @ToolAttributes} 被自动发现。 */
  @TestConfiguration
  static class DemoConfiguration {

    @Bean
    DemoBusinessTools demoBusinessTools() {
      return new DemoBusinessTools();
    }
  }

  /** 业务方视角的最小实现：一个只读工具。 */
  static class DemoBusinessTools {

    @Tool(name = SCANNED_TOOL, description = "测试业务 Bean 提供的只读查询工具")
    @ToolAttributes(
        readOnly = true,
        parallelizable = true,
        sideEffectClass = SideEffectClass.READ_ONLY)
    public String lookup(@ToolParam(required = true, description = "查询键") String key) {
      return "demo:" + key;
    }
  }
}
