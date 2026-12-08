package com.sableos.core.react;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.interaction.CompositeTargetVersionResolver;
import com.sableos.core.provider.ToolCallRequest;
import com.sableos.core.security.SensitiveDataSanitizer;
import com.sableos.core.tool.ToolResult;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 035 US3：重复失败计数本身的判据（等价参数 / 同类失败 / 连续性与清零）。 */
class RepeatedFailureStateTest {

  private static final ToolCallRequest GREP_A =
      new ToolCallRequest("c-1", "grep", "{\"pattern\":\"TODO\",\"path\":\"src\"}");

  private static ToolResult failure(String message) {
    return ToolResult.failure(message, false);
  }

  private static RepeatedFailureState state() {
    return new RepeatedFailureState(new SensitiveDataSanitizer(List.of()));
  }

  @Test
  @DisplayName("同一工具 + 等价参数 + 同类失败连续达到阈值即返回停止决定")
  void consecutiveEquivalentFailuresReachThreshold() {
    RepeatedFailureState state = state();
    ToolResult sameFailure = failure("路径不存在: src/old");

    assertThat(state.observe(GREP_A, sameFailure, true, 3)).isNull();
    assertThat(state.observe(call("c-2"), sameFailure, true, 3)).isNull();
    RepeatedFailureState.StopDecision stop = state.observe(call("c-3"), sameFailure, true, 3);

    assertThat(stop).isNotNull();
    assertThat(stop.toolCallId()).isEqualTo("c-3");
    assertThat(stop.toolName()).isEqualTo("grep");
    assertThat(stop.consecutiveCount()).isEqualTo(3);
    assertThat(stop.failureSummary()).contains("路径不存在");
    assertThat(stop.detail()).contains("toolCallId=c-3").contains("consecutive=3");
  }

  @Test
  @DisplayName("参数变化从零重新计数，不会因前面的失败提前停止")
  void changedArgumentsRestartCount() {
    RepeatedFailureState state = state();
    ToolResult sameFailure = failure("路径不存在: src/old");

    state.observe(GREP_A, sameFailure, true, 2);
    ToolCallRequest changed =
        new ToolCallRequest("c-2", "grep", "{\"pattern\":\"FIXME\",\"path\":\"src\"}");

    assertThat(state.observe(changed, sameFailure, true, 2)).isNull();
    assertThat(state.consecutiveCount()).isEqualTo(1);
    // 换条件后同一个新条件连续两次才停——说明阈值实际从新条件重新开始。
    assertThat(
            state.observe(
                call("c-3", "{\"pattern\":\"FIXME\",\"path\":\"src\"}"), sameFailure, true, 2))
        .isNotNull();
  }

  @Test
  @DisplayName("键序不同的等价参数视为同一参数指纹（复用 022 paramsHash 口径）")
  void argumentKeyOrderDoesNotResetCount() {
    RepeatedFailureState state = state();
    ToolResult sameFailure = failure("路径不存在");

    state.observe(
        new ToolCallRequest("c-1", "grep", "{\"pattern\":\"TODO\",\"path\":\"src\"}"),
        sameFailure,
        true,
        2);

    assertThat(
            state.observe(
                new ToolCallRequest("c-2", "grep", "{\"path\":\"src\",\"pattern\":\"TODO\"}"),
                sameFailure,
                true,
                2))
        .isNotNull();
  }

  @Test
  @DisplayName("参数指纹与 022 审批绑定同一算法")
  void fingerprintMatchesApprovalParamsHash() {
    String args = "{\"b\":2,\"a\":1}";
    assertThat(CompositeTargetVersionResolver.paramsHash("grep", args))
        .isEqualTo(
            CompositeTargetVersionResolver.sha256(
                "grep|" + CompositeTargetVersionResolver.canonicalJson(args)));
  }

  @Test
  @DisplayName("更换工具即清零")
  void switchingToolResetsCount() {
    RepeatedFailureState state = state();
    ToolResult sameFailure = failure("路径不存在");

    state.observe(GREP_A, sameFailure, true, 2);

    ToolCallRequest glob =
        new ToolCallRequest("c-2", "glob", "{\"pattern\":\"TODO\",\"path\":\"src\"}");
    assertThat(state.observe(glob, sameFailure, true, 2)).isNull();
    assertThat(state.consecutiveCount()).isEqualTo(1);
  }

  @Test
  @DisplayName("中途一次成功清零，之后的失败重新从 1 开始")
  void successResetsCount() {
    RepeatedFailureState state = state();
    ToolResult sameFailure = failure("路径不存在");

    state.observe(GREP_A, sameFailure, true, 2);
    assertThat(state.observe(call("c-2"), ToolResult.success("ok"), true, 2)).isNull();
    assertThat(state.consecutiveCount()).isZero();
    assertThat(state.observe(call("c-3"), sameFailure, true, 2)).isNull();
    assertThat(state.consecutiveCount()).isEqualTo(1);
  }

  @Test
  @DisplayName("写工具不计数，并且打断连续语义")
  void writeToolNeverCountsAndResets() {
    RepeatedFailureState state = state();
    ToolResult sameFailure = failure("磁盘只读");

    state.observe(GREP_A, sameFailure, true, 2);
    assertThat(state.observe(call("c-2"), sameFailure, false, 2)).isNull();
    assertThat(state.consecutiveCount()).isZero();
  }

  @Test
  @DisplayName("不同类别的失败不累计：数字差异归一后仍属同一类，措辞差异则清零")
  void differentFailureCategoriesDoNotAccumulate() {
    RepeatedFailureState state = state();

    state.observe(GREP_A, failure("第 3 行解析失败"), true, 2);
    // 行号变化属于同一类失败，继续累计。
    assertThat(state.observe(call("c-2"), failure("第 9 行解析失败"), true, 2)).isNotNull();

    RepeatedFailureState other = state();
    other.observe(GREP_A, failure("第 3 行解析失败"), true, 2);
    assertThat(other.observe(call("c-2"), failure("权限不足"), true, 2)).isNull();
    assertThat(other.consecutiveCount()).isEqualTo(1);
  }

  @Test
  @DisplayName("失败摘要先脱敏再进终态，密钥不出现在明细里")
  void summaryIsSanitized() {
    RepeatedFailureState state =
        new RepeatedFailureState(new SensitiveDataSanitizer(List.of("sk-live-secret-value")));

    state.observe(GREP_A, failure("调用失败 api_key=sk-live-secret-value"), true, 1);
    RepeatedFailureState.StopDecision stop =
        state.observe(call("c-2"), failure("调用失败 api_key=sk-live-secret-value"), true, 1);

    assertThat(stop).isNotNull();
    assertThat(stop.failureSummary()).doesNotContain("sk-live-secret-value");
    assertThat(stop.detail()).doesNotContain("sk-live-secret-value");
  }

  @Test
  @DisplayName("空结果 / 空调用是中性观察，不改变计数也不删除既有进度")
  void nullInputsAreNeutral() {
    RepeatedFailureState state = state();
    state.observe(GREP_A, failure("boom"), true, 3);

    assertThat(state.observe(null, failure("boom"), true, 3)).isNull();
    assertThat(state.observe(GREP_A, null, true, 3)).isNull();
    assertThat(state.consecutiveCount()).isEqualTo(1);
  }

  /** 与 {@link #GREP_A} 同工具、同参数、仅调用 ID 不同的下一次调用。 */
  private static ToolCallRequest call(String id) {
    return new ToolCallRequest(id, "grep", "{\"pattern\":\"TODO\",\"path\":\"src\"}");
  }

  private static ToolCallRequest call(String id, String args) {
    return new ToolCallRequest(id, "grep", args);
  }
}
