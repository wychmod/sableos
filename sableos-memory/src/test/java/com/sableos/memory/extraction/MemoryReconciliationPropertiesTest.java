package com.sableos.memory.extraction;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 027 阻断回归：零配置部署下启动对账与探针必须默认开启（record 原始 boolean 会绑定为 false）。 */
class MemoryReconciliationPropertiesTest {

  @Test
  @DisplayName("两个开关未配置时默认开启")
  void defaultsToEnabledWhenUnbound() {
    MemoryReconciliationProperties properties = new MemoryReconciliationProperties(null, null);

    assertThat(properties.startupEnabled()).isTrue();
    assertThat(properties.probeAllowed()).isTrue();
  }

  @Test
  @DisplayName("显式 false 才关闭")
  void explicitFalseDisables() {
    MemoryReconciliationProperties properties =
        new MemoryReconciliationProperties(Boolean.FALSE, Boolean.FALSE);

    assertThat(properties.startupEnabled()).isFalse();
    assertThat(properties.probeAllowed()).isFalse();
  }

  @Test
  @DisplayName("defaults() 与零参绑定口径一致")
  void defaultsFactoryMatches() {
    assertThat(MemoryReconciliationProperties.defaults().startupEnabled()).isTrue();
    assertThat(MemoryReconciliationProperties.defaults().probeAllowed()).isTrue();
  }
}
