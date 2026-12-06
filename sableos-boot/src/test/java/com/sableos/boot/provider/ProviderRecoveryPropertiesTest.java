package com.sableos.boot.provider;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sableos.core.recovery.RecoveryPolicy;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 032：恢复策略重叠窗口配置校验。 */
class ProviderRecoveryPropertiesTest {

  @Test
  @DisplayName("min-overlap-chars 大于 max-overlap-chars 时配置校验失败")
  void rejectsInvertedOverlapRange() {
    ProviderRecoveryProperties properties = new ProviderRecoveryProperties();
    properties.getOutputTruncated().setMaxOverlapChars(16);
    properties.getOutputTruncated().setMinOverlapChars(17);

    assertThatThrownBy(properties::validate)
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("min-overlap-chars");
  }

  @Test
  @DisplayName("RecoveryPolicy 构造器拒绝倒置的重叠窗口")
  void corePolicyRejectsInvertedOverlapRange() {
    assertThatThrownBy(() -> new RecoveryPolicy.OutputTruncatedPolicy(true, 16, 17))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
