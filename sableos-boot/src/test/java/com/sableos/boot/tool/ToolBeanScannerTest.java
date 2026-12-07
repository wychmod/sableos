package com.sableos.boot.tool;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.sableos.core.tool.SableTool;
import com.sableos.core.tool.SideEffectClass;
import com.sableos.core.tool.ToolAttributes;
import com.sableos.core.tool.ToolResult;
import com.sableos.tool.ToolRegistry;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 业务 {@code @Tool} Bean 自动发现（{@code sableos.tools.bean-scan.*}）的契约测试。
 *
 * <p>用 {@link ApplicationContextRunner} 起真实容器：扫描是<b>装配层</b>行为，只有走一次 {@link ToolBeanScanner} 的
 * {@code SmartInitializingSingleton} 回调，才能证明「Bean 真被扫到并登记进同一 {@code ToolRegistry}」， 而不是只测一段纯函数。
 */
class ToolBeanScannerTest {

  /** 测试业务 Bean 所在包——{@code base-packages} 用它命中；嵌套类与测试类同包。 */
  private static final String BUSINESS_PACKAGE = "com.sableos.boot.tool";

  private static final String ENABLED = "sableos.tools.bean-scan.enabled=true";

  private static final String SCAN_PACKAGE =
      "sableos.tools.bean-scan.base-packages=" + BUSINESS_PACKAGE;

  private final ApplicationContextRunner runner =
      new ApplicationContextRunner().withUserConfiguration(ScannerConfig.class);

  @Test
  @DisplayName("默认关闭：容器里有 @Tool Bean 也不登记")
  void disabledByDefaultDoesNotRegister() {
    runner
        .withPropertyValues(SCAN_PACKAGE)
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              ToolRegistry registry = context.getBean(ToolRegistry.class);
              assertThat(registry.find("sample_echo")).isNull();
              assertThat(registry.find("sample_write")).isNull();
              // 只有 ScannerConfig 预置的两个「内置」工具
              assertThat(registry.all()).hasSize(2);
            });
  }

  @Test
  @DisplayName("开启但 base-packages 为空：不扫任何包")
  void enabledWithoutBasePackagesScansNothing() {
    runner
        .withPropertyValues(ENABLED)
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              assertThat(context.getBean(ToolRegistry.class).all()).hasSize(2);
            });
  }

  @Test
  @DisplayName("开启且命中 base-packages：登记成功，属性与内置工具同一条解析路径")
  void enabledAndMatchedRegistersWithAttributes() {
    runner
        .withPropertyValues(ENABLED, SCAN_PACKAGE)
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              ToolRegistry registry = context.getBean(ToolRegistry.class);
              assertThat(registry.find("sample_echo")).isNotNull();
              // 021：@ToolAttributes 由 registerAnnotated 反射解析，扫描不另写分类逻辑
              assertThat(registry.find("sample_echo").executionAttributes().readOnly()).isTrue();
              assertThat(registry.find("sample_echo").executionAttributes().isParallelReadOnly())
                  .isTrue();
              // 未声明属性的方法保持保守默认，扫描不会替业务方「猜」分类
              assertThat(registry.find("sample_write").executionAttributes().sideEffectClass())
                  .isEqualTo(SideEffectClass.UNKNOWN);
            });
  }

  @Test
  @DisplayName("未命中的包不扫：Bean 存在但包前缀不匹配则保持零登记")
  void unmatchedPackageIsNotScanned() {
    runner
        .withPropertyValues(ENABLED, "sableos.tools.bean-scan.base-packages=com.example.tools")
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              assertThat(context.getBean(ToolRegistry.class).all()).hasSize(2);
            });
  }

  @Test
  @DisplayName("工具总数 = 既有注册数 + 扫描数，既有工具不受影响")
  void totalCountAddsScannedOnTopOfExisting() {
    runner
        .withPropertyValues(ENABLED, SCAN_PACKAGE)
        .run(
            context -> {
              ToolRegistry registry = context.getBean(ToolRegistry.class);
              List<String> names = registry.all().stream().map(SableTool::getName).toList();
              // 2 个既有「内置」工具 + 2 个扫描结果；既有工具仍在，且数量恰为两者之和
              assertThat(names)
                  .containsExactlyInAnyOrder(
                      "builtin_read", "builtin_write", "sample_echo", "sample_write");
            });
  }

  @Test
  @DisplayName("既有工具 Bean 按实例身份排除：命中包前缀也不会被重复登记")
  void excludedExistingToolBeanIsNotRegisteredAgain() {
    runner
        .withPropertyValues(ENABLED, SCAN_PACKAGE)
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              ToolRegistry registry = context.getBean(ToolRegistry.class);
              // MemoryToolsProbe 与本测试同包且带 @Tool，但它在排除名单里
              assertThat(registry.find("save_memory")).isNull();
              assertThat(context.getBean(MemoryToolsProbe.class)).isNotNull();
            });
  }

  @Test
  @DisplayName("与既有工具同名：拒绝启动，错误信息含工具名")
  void conflictWithExistingToolFailsStartupWithName() {
    runner
        .withPropertyValues(ENABLED, SCAN_PACKAGE)
        .withBean("conflictingTools", ConflictingTools.class, ConflictingTools::new)
        .run(
            context -> {
              assertThat(context).hasFailed();
              assertThat(refusalOf(context.getStartupFailure()))
                  .hasMessageContaining("builtin_read")
                  .hasMessageContaining("ConflictingTools");
            });
  }

  @Test
  @DisplayName("两个业务 Bean 撞名：同样拒绝启动，且点名两个来源")
  void conflictBetweenTwoScannedBeansFailsStartup() {
    runner
        .withPropertyValues(ENABLED, SCAN_PACKAGE)
        .withBean("duplicateToolsA", DuplicateToolsA.class, DuplicateToolsA::new)
        .withBean("duplicateToolsB", DuplicateToolsB.class, DuplicateToolsB::new)
        .run(
            context -> {
              assertThat(context).hasFailed();
              assertThat(refusalOf(context.getStartupFailure()))
                  .hasMessageContaining("conflict_a")
                  .hasMessageContaining("已存在来源")
                  .hasMessageContaining("新来源");
            });
  }

  /** 取出启动失败链里那条 {@link IllegalStateException}：Spring 可能再包一层刷新异常。 */
  private static IllegalStateException refusalOf(Throwable failure) {
    for (Throwable current = failure; current != null; current = current.getCause()) {
      if (current instanceof IllegalStateException illegal) {
        return illegal;
      }
    }
    throw new AssertionError("启动失败链里没有 IllegalStateException", failure);
  }

  private static SableTool stubTool(String name) {
    return new SableTool() {
      @Override
      public String getName() {
        return name;
      }

      @Override
      public String getDescription() {
        return name;
      }

      @Override
      public String getInputSchema() {
        return "{\"type\":\"object\"}";
      }

      @Override
      public ToolResult execute(JsonNode input) {
        return ToolResult.success("");
      }
    };
  }

  /** 最小装配：一个注册表 + 扫描器 + 两个预置工具，模拟 ToolConfiguration 的既有注册结果。 */
  @Configuration
  @EnableConfigurationProperties(ToolBeanScanProperties.class)
  static class ScannerConfig {

    @Bean
    ToolRegistry toolRegistry() {
      ToolRegistry registry = new ToolRegistry();
      registry.register(stubTool("builtin_read"));
      registry.register(stubTool("builtin_write"));
      return registry;
    }

    @Bean
    ToolBeanScanner toolBeanScanner(
        org.springframework.beans.factory.ListableBeanFactory beanFactory,
        ToolRegistry toolRegistry,
        ToolBeanScanProperties properties,
        MemoryToolsProbe memoryToolsProbe) {
      return new ToolBeanScanner(
          beanFactory,
          toolRegistry,
          properties.isEnabled(),
          properties.getBasePackages(),
          List.of(memoryToolsProbe));
    }

    @Bean
    MemoryToolsProbe memoryToolsProbe() {
      return new MemoryToolsProbe();
    }

    @Bean
    SampleTools sampleTools() {
      return new SampleTools();
    }
  }

  /** 占位：模拟装配层已注册、需要按实例身份排除的既有工具 Bean。 */
  static class MemoryToolsProbe {

    @Tool(name = "save_memory", description = "模拟既有记忆工具 Bean")
    @ToolAttributes(sideEffectClass = SideEffectClass.WRITE)
    public String save(@ToolParam(description = "x") String x) {
      return x;
    }
  }

  /** 测试用业务 Bean：一个只读可并行、一个未声明属性。 */
  static class SampleTools {

    @Tool(name = "sample_echo", description = "回显")
    @ToolAttributes(
        readOnly = true,
        parallelizable = true,
        sideEffectClass = SideEffectClass.READ_ONLY)
    public String echo(@ToolParam(description = "x") String x) {
      return x;
    }

    @Tool(name = "sample_write", description = "写")
    public String write(@ToolParam(description = "x") String x) {
      return x;
    }
  }

  /** 与 ScannerConfig 预置的 {@code builtin_read} 撞名的业务 Bean（模拟与内置工具冲突）。 */
  static class ConflictingTools {

    @Tool(name = "builtin_read", description = "撞名")
    public String read(@ToolParam(description = "x") String x) {
      return x;
    }
  }

  /** 与 {@link DuplicateToolsB} 撞名的业务 Bean。 */
  static class DuplicateToolsA {

    @Tool(name = "conflict_a", description = "a")
    public String first(@ToolParam(description = "x") String x) {
      return x;
    }
  }

  /** 与 {@link DuplicateToolsA} 撞名的业务 Bean。 */
  static class DuplicateToolsB {

    @Tool(name = "conflict_a", description = "b")
    public String second(@ToolParam(description = "x") String x) {
      return x;
    }
  }
}
