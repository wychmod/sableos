package com.sableos.core.memory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 027：确定性关联键与规范化指纹的稳定性和纯函数性质。 */
class MemoryCorrelationIdsTest {

  @Test
  @DisplayName("同一候选 + Agent + scope 生成恒定 64 位小写 hex")
  void forCandidate_isDeterministic() {
    String first = MemoryCorrelationIds.forCandidate("mc_abc", "alpha", MemoryFactScope.CORE);
    String second = MemoryCorrelationIds.forCandidate("mc_abc", "alpha", MemoryFactScope.CORE);
    assertThat(first).isEqualTo(second).hasSize(64).matches("[0-9a-f]{64}");
  }

  @Test
  @DisplayName("scope 或 Agent 不同即产生不同关联键")
  void forCandidate_changesWithScopeAndProfile() {
    String core = MemoryCorrelationIds.forCandidate("mc_abc", "alpha", MemoryFactScope.CORE);
    String archival =
        MemoryCorrelationIds.forCandidate("mc_abc", "alpha", MemoryFactScope.ARCHIVAL);
    String otherProfile = MemoryCorrelationIds.forCandidate("mc_abc", "beta", MemoryFactScope.CORE);
    assertThat(core).isNotEqualTo(archival).isNotEqualTo(otherProfile);
  }

  @Test
  @DisplayName("空参数直接报错，绝不静默生成")
  void forCandidate_rejectsBlank() {
    assertThatThrownBy(() -> MemoryCorrelationIds.forCandidate("", "alpha", MemoryFactScope.CORE))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () -> MemoryCorrelationIds.forCandidate("mc_abc", null, MemoryFactScope.CORE))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> MemoryCorrelationIds.forCandidate("mc_abc", "alpha", null))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  @DisplayName("指纹按 NFKC + trim + 空白折叠 + 小写归一，等价写法同指纹")
  void factFingerprint_normalizesEquivalentContent() {
    String a =
        MemoryCorrelationIds.factFingerprint(
            "alpha", MemoryFactScope.CORE, "  统一使用  ReentrantLock  ");
    String b =
        MemoryCorrelationIds.factFingerprint("alpha", MemoryFactScope.CORE, "统一使用 reentrantlock");
    assertThat(a).isEqualTo(b).matches("[0-9a-f]{64}");
  }

  @Test
  @DisplayName("不同 scope / Agent / 内容产生不同指纹")
  void factFingerprint_distinguishesScopeProfileContent() {
    String base = MemoryCorrelationIds.factFingerprint("alpha", MemoryFactScope.CORE, "事实");
    assertThat(base)
        .isNotEqualTo(MemoryCorrelationIds.factFingerprint("alpha", MemoryFactScope.ARCHIVAL, "事实"))
        .isNotEqualTo(MemoryCorrelationIds.factFingerprint("beta", MemoryFactScope.CORE, "事实"))
        .isNotEqualTo(MemoryCorrelationIds.factFingerprint("alpha", MemoryFactScope.CORE, "另一条事实"));
  }

  @Test
  @DisplayName("规范化后为空内容也能稳定计算指纹")
  void normalize_handlesNullAndBlank() {
    assertThat(MemoryCorrelationIds.normalize(null)).isEmpty();
    assertThat(MemoryCorrelationIds.normalize("   ")).isEmpty();
    assertThat(MemoryCorrelationIds.normalize("A  B")).isEqualTo("a b");
  }
}
