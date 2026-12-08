package com.sableos.core.tool;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.sableos.core.profile.Profile;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 035 US3：{@link ToolExecutor#isReadOnlyTool(String)} 的判定口径。
 *
 * <p>重复失败提前收尾只对只读工具生效，这条判定就是它的唯一依据；必须对「未注册 / 属性缺席 / 写工具」三种情况都保守返回
 * false，否则写工具会被提前收尾，等于放大了「失败也不重试」的风险。
 */
class ToolExecutorReadOnlyLookupTest {

  private static ToolExecutor executor(Widget tool) {
    ToolCatalog catalog =
        new ToolCatalog() {
          @Override
          public List<SableTool> toolsFor(Profile profile) {
            return List.of(tool);
          }

          @Override
          public SableTool find(String name) {
            return tool.getName().equals(name) ? tool : null;
          }
        };
    return new ToolExecutor(catalog, new NoopAuditor());
  }

  @Test
  @DisplayName("读工具与写工具按各自声明的属性判定")
  void readOnlyAndWriteToolsAreDistinguished() {
    assertThat(
            executor(new Widget("grep", ToolExecutionAttributes.READ_ONLY_PARALLEL))
                .isReadOnlyTool("grep"))
        .isTrue();
    assertThat(
            executor(new Widget("write_file", ToolExecutionAttributes.WRITE_SERIAL))
                .isReadOnlyTool("write_file"))
        .isFalse();
  }

  @Test
  @DisplayName("未注册的工具一律不算只读")
  void unknownToolIsNotReadOnly() {
    ToolExecutor executor = executor(new Widget("grep", ToolExecutionAttributes.READ_ONLY_SERIAL));

    assertThat(executor.isReadOnlyTool("write_file")).isFalse();
  }

  @Test
  @DisplayName("工具名 null 不算只读，不抛异常")
  void nullToolNameIsNotReadOnly() {
    ToolExecutor executor = executor(new Widget("grep", ToolExecutionAttributes.READ_ONLY_SERIAL));

    assertThat(executor.isReadOnlyTool(null)).isFalse();
  }

  private record Widget(String name, ToolExecutionAttributes attributes) implements SableTool {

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
      return "{}";
    }

    @Override
    public ToolExecutionAttributes executionAttributes() {
      return attributes;
    }

    @Override
    public ToolResult execute(JsonNode input) {
      return ToolResult.success("stub");
    }
  }

  private static final class NoopAuditor implements ToolInvocationAuditor {

    @Override
    public void record(
        String sessionId,
        String toolName,
        String inputJson,
        String resultJson,
        boolean success,
        String errorMessage,
        long durationMs) {
      // 本类只验只读判定，审计不参与断言。
    }
  }
}
