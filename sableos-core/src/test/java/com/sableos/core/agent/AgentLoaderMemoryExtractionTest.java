package com.sableos.core.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sableos.core.memory.MemoryExtractionConfig;
import com.sableos.core.memory.SensitiveExtractionPolicy;
import com.sableos.core.profile.Profile;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 027：AGENT.md frontmatter {@code memory_extraction} 解析与默认值。 */
class AgentLoaderMemoryExtractionTest {

  private static AgentLoader loader() {
    return new AgentLoader(java.nio.file.Path.of("."), Set.of("mock"));
  }

  private static String agentMarkdown(String extraFrontmatter) {
    return "---\n"
        + "name: alpha\n"
        + "provider:\n"
        + "  name: mock\n"
        + "  model: mock-chat\n"
        + extraFrontmatter
        + "---\n"
        + "你是测试 Agent。\n";
  }

  @Test
  @DisplayName("缺少 memory_extraction 段时默认关闭，既有行为不变")
  void missingSection_defaultsDisabled() {
    Profile profile = loader().parse(agentMarkdown(""), "alpha");
    MemoryExtractionConfig config = profile.memoryExtraction();
    assertThat(config.enabled()).isFalse();
    assertThat(config.maxCandidatesPerRun())
        .isEqualTo(MemoryExtractionConfig.DEFAULT_MAX_CANDIDATES);
    assertThat(config.sensitivePolicy()).isEqualTo(SensitiveExtractionPolicy.FLAG_FOR_REVIEW);
    assertThat(config.allowedChannels()).isEmpty();
  }

  @Test
  @DisplayName("完整 memory_extraction 段被逐字段解析")
  void fullSection_parsed() {
    String frontmatter =
        "memory_extraction:\n"
            + "  enabled: true\n"
            + "  provider: openai\n"
            + "  model: gpt-4o-mini\n"
            + "  allowed_channels: [web, cli]\n"
            + "  allowed_visibilities: [protected]\n"
            + "  default_ttl_days: 90\n"
            + "  max_candidates_per_run: 7\n"
            + "  sensitive_policy: SKIP\n";
    Profile profile = loader().parse(agentMarkdown(frontmatter), "alpha");
    MemoryExtractionConfig config = profile.memoryExtraction();
    assertThat(config.enabled()).isTrue();
    assertThat(config.providerName()).isEqualTo("openai");
    assertThat(config.model()).isEqualTo("gpt-4o-mini");
    assertThat(config.allowedChannels()).containsExactlyInAnyOrder("web", "cli");
    assertThat(config.allowedVisibilities()).containsExactly("protected");
    assertThat(config.defaultTtlDays()).isEqualTo(90);
    assertThat(config.maxCandidatesPerRun()).isEqualTo(7);
    assertThat(config.sensitivePolicy()).isEqualTo(SensitiveExtractionPolicy.SKIP);
  }

  @Test
  @DisplayName("max_candidates_per_run 超出硬上限直接报错")
  void maxCandidates_aboveHardLimit_rejected() {
    String frontmatter = "memory_extraction:\n  enabled: true\n  max_candidates_per_run: 99\n";
    assertThatThrownBy(() -> loader().parse(agentMarkdown(frontmatter), "alpha"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("max_candidates_per_run");
  }

  @Test
  @DisplayName("default_ttl_days 非正数报错")
  void defaultTtl_nonPositive_rejected() {
    String frontmatter = "memory_extraction:\n  enabled: true\n  default_ttl_days: 0\n";
    assertThatThrownBy(() -> loader().parse(agentMarkdown(frontmatter), "alpha"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("default_ttl_days");
  }

  @Test
  @DisplayName("非法 sensitive_policy 报错并点名取值")
  void invalidSensitivePolicy_rejected() {
    String frontmatter = "memory_extraction:\n  enabled: true\n  sensitive_policy: DROP\n";
    assertThatThrownBy(() -> loader().parse(agentMarkdown(frontmatter), "alpha"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("sensitive_policy");
  }

  @Test
  @DisplayName("既有 10 参 Profile 构造仍然可用，记忆提取默认关闭")
  void legacyTenArgProfile_compatible() {
    Profile profile =
        new Profile(
            "alpha",
            "desc",
            null,
            new Profile.ProviderRef("mock", "mock-chat", null),
            java.util.List.of(),
            java.util.List.of(),
            java.util.List.of(),
            java.util.List.of(),
            java.util.List.of(),
            new Profile.Settings(null, null));
    assertThat(profile.memoryExtraction().enabled()).isFalse();
  }
}
