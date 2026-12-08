package com.sableos.core.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sableos.core.profile.Profile;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 035 US3：{@code AGENT.md} frontmatter {@code repeated_failure} 段的解析、默认关闭与阈值校验。 */
class AgentLoaderRepeatedFailureTest {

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
  @DisplayName("缺少 repeated_failure 段时默认关闭，阈值取默认值")
  void missingSection_defaultsDisabledWithDefaultThreshold() {
    Profile profile = loader().parse(agentMarkdown(""), "alpha");

    assertThat(profile.repeatedFailure().enabled()).isFalse();
    assertThat(profile.repeatedFailure().threshold())
        .isEqualTo(Profile.RepeatedFailureConfig.DEFAULT_THRESHOLD);
  }

  @Test
  @DisplayName("完整 repeated_failure 段被逐字段解析")
  void fullSection_parsed() {
    Profile profile =
        loader()
            .parse(agentMarkdown("repeated_failure:\n  enabled: true\n  threshold: 4\n"), "alpha");

    assertThat(profile.repeatedFailure().enabled()).isTrue();
    assertThat(profile.repeatedFailure().threshold()).isEqualTo(4);
  }

  @Test
  @DisplayName("只写 enabled 时阈值回落默认值")
  void enabledWithoutThreshold_usesDefault() {
    Profile profile =
        loader().parse(agentMarkdown("repeated_failure:\n  enabled: true\n"), "alpha");

    assertThat(profile.repeatedFailure().enabled()).isTrue();
    assertThat(profile.repeatedFailure().threshold())
        .isEqualTo(Profile.RepeatedFailureConfig.DEFAULT_THRESHOLD);
  }

  @Test
  @DisplayName("threshold 小于下界直接报错并点名字段")
  void thresholdBelowMinimum_rejected() {
    assertThatThrownBy(
            () ->
                loader()
                    .parse(
                        agentMarkdown("repeated_failure:\n  enabled: true\n  threshold: 1\n"),
                        "alpha"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("repeated_failure.threshold");
  }

  @Test
  @DisplayName("既有 10 / 11 / 12 / 13 参 Profile 构造仍可用，重复失败默认关闭")
  void legacyProfileConstructors_stillCompileAndDefaultOff() {
    Profile tenArg =
        new Profile(
            "alpha",
            "desc",
            null,
            new Profile.ProviderRef("mock", "mock-chat", null),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            new Profile.Settings(null, null));
    Profile elevenArg =
        new Profile(
            "alpha",
            "desc",
            null,
            new Profile.ProviderRef("mock", "mock-chat", null),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            new Profile.Settings(null, null),
            Profile.ToolDiscoveryConfig.DISABLED);
    Profile twelveArg =
        new Profile(
            "alpha",
            "desc",
            null,
            new Profile.ProviderRef("mock", "mock-chat", null),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            new Profile.Settings(null, null),
            Profile.ToolDiscoveryConfig.DISABLED,
            Profile.DelegationConfig.DISABLED);
    Profile thirteenArg =
        new Profile(
            "alpha",
            "desc",
            null,
            new Profile.ProviderRef("mock", "mock-chat", null),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            new Profile.Settings(null, null),
            Profile.ToolDiscoveryConfig.DISABLED,
            Profile.DelegationConfig.DISABLED,
            null);

    for (Profile profile : List.of(tenArg, elevenArg, twelveArg, thirteenArg)) {
      assertThat(profile.repeatedFailure()).isEqualTo(Profile.RepeatedFailureConfig.DISABLED);
    }
  }
}
