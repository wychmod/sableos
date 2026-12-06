package com.sableos.provider;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.provider.FinishReason;
import com.sableos.core.provider.ToolCallRequest;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 032：残缺工具调用必须在进入 ToolExecutor 前被识别并拒绝。 */
class ToolCallCompletenessValidatorTest {

  private final ToolCallCompletenessValidator validator = new ToolCallCompletenessValidator();

  @Test
  @DisplayName("完整 JSON 对象参数视为完整")
  void completeObjectIsValid() {
    ToolCallRequest call =
        new ToolCallRequest("c-1", "write_file", "{\"path\":\"x\",\"content\":\"y\"}");

    assertThat(validator.isComplete(call, FinishReason.TOOL_CALLS)).isTrue();
    assertThat(validator.allComplete(List.of(call), FinishReason.TOOL_CALLS)).isTrue();
  }

  @Test
  @DisplayName("非对象 JSON、截断 JSON、尾随垃圾均视为残缺")
  void invalidArgumentsAreRejected() {
    assertThat(
            validator.isComplete(
                new ToolCallRequest("c-1", "write_file", "[1,2]"), FinishReason.TOOL_CALLS))
        .isFalse();
    assertThat(
            validator.isComplete(
                new ToolCallRequest("c-1", "write_file", "{\"path\":\"x\""),
                FinishReason.TOOL_CALLS))
        .isFalse();
    assertThat(
            validator.isComplete(
                new ToolCallRequest("c-1", "write_file", "{\"path\":\"x\"} trailing"),
                FinishReason.TOOL_CALLS))
        .isFalse();
  }

  @Test
  @DisplayName("空参数仅在完整 TOOL_CALLS 且名称合法时允许")
  void blankArgumentsOnlyAllowedForToolCalls() {
    ToolCallRequest blank = new ToolCallRequest("c-1", "list_files", "");

    assertThat(validator.isComplete(blank, FinishReason.TOOL_CALLS)).isTrue();
    assertThat(validator.isComplete(blank, FinishReason.STOP)).isFalse();
  }

  @Test
  @DisplayName("名称为空一律视为残缺")
  void blankNameIsRejected() {
    assertThat(
            validator.isComplete(
                new ToolCallRequest("c-1", "  ", "{\"path\":\"x\"}"), FinishReason.TOOL_CALLS))
        .isFalse();
  }

  @Test
  @DisplayName("FinishReason.LENGTH 下任何工具调用均视为残缺")
  void lengthAlwaysIncomplete() {
    ToolCallRequest valid = new ToolCallRequest("c-1", "write_file", "{\"path\":\"x\"}");

    assertThat(validator.isComplete(valid, FinishReason.LENGTH)).isFalse();
  }

  @Test
  @DisplayName("normalize 只把合法无参工具的空串归一为 {}，不合法条目保持原样")
  void normalizeOnlyRewritesAllowedBlankArguments() {
    ToolCallRequest blank = new ToolCallRequest("c-1", "list_files", " ");
    ToolCallRequest stopBlank = new ToolCallRequest("c-2", "list_files", "");
    ToolCallRequest valid = new ToolCallRequest("c-3", "write_file", "{\"path\":\"x\"}");

    List<ToolCallRequest> normalized =
        validator.normalize(List.of(blank, valid), FinishReason.TOOL_CALLS);
    List<ToolCallRequest> notNormalized =
        validator.normalize(List.of(stopBlank), FinishReason.STOP);

    assertThat(normalized.get(0).argumentsJson()).isEqualTo("{}");
    assertThat(normalized.get(1)).isSameAs(valid);
    assertThat(notNormalized.get(0)).isSameAs(stopBlank);
  }
}
