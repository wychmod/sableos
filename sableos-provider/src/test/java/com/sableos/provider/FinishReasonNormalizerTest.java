package com.sableos.provider;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.provider.FinishReason;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 020 TC-020-03：跨协议 finish_reason 归一化。 */
class FinishReasonNormalizerTest {

  @Test
  @DisplayName("大小写不敏感地映射各协议方言")
  void mapsDialects() {
    assertThat(FinishReasonNormalizer.normalize("stop", false)).isEqualTo(FinishReason.STOP);
    assertThat(FinishReasonNormalizer.normalize("end_turn", false)).isEqualTo(FinishReason.STOP);
    assertThat(FinishReasonNormalizer.normalize("TOOL_CALLS", false))
        .isEqualTo(FinishReason.TOOL_CALLS);
    assertThat(FinishReasonNormalizer.normalize("tool_use", false))
        .isEqualTo(FinishReason.TOOL_CALLS);
    assertThat(FinishReasonNormalizer.normalize("max_tokens", false))
        .isEqualTo(FinishReason.LENGTH);
    assertThat(FinishReasonNormalizer.normalize("safety", false))
        .isEqualTo(FinishReason.CONTENT_FILTER);
    assertThat(FinishReasonNormalizer.normalize("failed", false)).isEqualTo(FinishReason.ERROR);
  }

  @Test
  @DisplayName("缺失 / 空白 / 未知值按是否有工具调用兜底")
  void unknownFallsBackByToolCalls() {
    assertThat(FinishReasonNormalizer.normalize(null, false)).isEqualTo(FinishReason.UNKNOWN);
    assertThat(FinishReasonNormalizer.normalize(" ", false)).isEqualTo(FinishReason.UNKNOWN);
    assertThat(FinishReasonNormalizer.normalize("null", true)).isEqualTo(FinishReason.TOOL_CALLS);
    assertThat(FinishReasonNormalizer.normalize("something-new", true))
        .isEqualTo(FinishReason.TOOL_CALLS);
  }
}
