package com.sableos.persona;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sableos.core.agent.AgentLoader;
import com.sableos.core.profile.Profile;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 062 TC-062-04：copy-in 只生成独立内容，并严格校验显式 provider。 */
class PersonaInstantiatorTest {

  @TempDir Path root;

  @Test
  @DisplayName("预览生成合法 AGENT.md、来源注释与未注册工具告警")
  void previewBuildsIndependentMarkdownWithWarnings() {
    Persona persona =
        new Persona(
            "team-reviewer",
            "团队审查员",
            "engineering",
            "按团队规范执行只读审查",
            List.of("review"),
            1,
            List.of("read_file", "ghost_tool"),
            java.util.Map.of("max_iterations", 9, "temperature", 0.15),
            "# 角色职责\n\n只读审查。",
            PersonaSource.CUSTOM,
            false);
    PersonaInstantiator instantiator = new PersonaInstantiator(Set.of("read_file"));

    PersonaInstantiation result =
        instantiator.build(
            persona,
            new PersonaInstantiateRequest(
                "review-agent",
                new PersonaProviderSelection("mock", "mock-model"),
                null,
                "覆盖描述",
                true),
            new AgentLoader(root.resolve("agents"), Set.of("mock"), Set.of("read_file")));

    assertThat(result.previewOnly()).isTrue();
    assertThat(result.created()).isFalse();
    assertThat(result.agentMarkdown())
        .contains("name: review-agent")
        .contains("description: 覆盖描述")
        .contains("model: mock-model")
        .contains("max_iterations: 9")
        .contains("temperature: 0.15")
        .contains("# 角色职责")
        .contains("<!-- instantiated-from: CUSTOM:team-reviewer -->")
        .doesNotContain("persona_id")
        .doesNotContain("persona:");
    assertThat(result.warnings()).containsExactly("tool not registered: ghost_tool");
    assertThat(root.resolve("agents")).doesNotExist();
  }

  @Test
  @DisplayName("缺少 provider 或 model 时拒绝实例化")
  void requiresExplicitProviderAndModel() {
    Persona preset = new PersonaPresetCatalog().find("general-assistant").orElseThrow();
    PersonaInstantiator instantiator = new PersonaInstantiator(Set.of());
    AgentLoader loader = new AgentLoader(root.resolve("agents"), Set.of("mock"), Set.of());

    assertThatThrownBy(
            () ->
                instantiator.build(
                    preset,
                    new PersonaInstantiateRequest("agent-no-provider", null, null, null, true),
                    loader))
        .isInstanceOf(PersonaException.class)
        .extracting(error -> ((PersonaException) error).code())
        .isEqualTo(PersonaErrorCode.PROVIDER_REQUIRED);

    assertThatThrownBy(
            () ->
                instantiator.build(
                    preset,
                    new PersonaInstantiateRequest(
                        "agent-no-model",
                        new PersonaProviderSelection("mock", " "),
                        null,
                        null,
                        true),
                    loader))
        .isInstanceOf(PersonaException.class)
        .extracting(error -> ((PersonaException) error).code())
        .isEqualTo(PersonaErrorCode.PROVIDER_REQUIRED);
  }

  @Test
  @DisplayName("非法 Agent 名在渲染前被拒绝")
  void rejectsUnsafeAgentName() {
    Persona preset = new PersonaPresetCatalog().find("general-assistant").orElseThrow();
    PersonaInstantiator instantiator = new PersonaInstantiator(Set.of());

    assertThatThrownBy(
            () ->
                instantiator.build(
                    preset,
                    new PersonaInstantiateRequest(
                        "../escape",
                        new PersonaProviderSelection("mock", "mock-model"),
                        null,
                        null,
                        true),
                    new AgentLoader(root.resolve("agents"), Set.of("mock"), Set.of())))
        .isInstanceOf(PersonaException.class)
        .extracting(error -> ((PersonaException) error).code())
        .isEqualTo(PersonaErrorCode.INVALID_AGENT_NAME);
  }

  @Test
  @DisplayName("调用方覆写工具列表时替换推荐项，不移除正文")
  void toolOverrideReplacesRecommendations() {
    Persona preset = new PersonaPresetCatalog().find("software-engineer").orElseThrow();
    PersonaInstantiator instantiator = new PersonaInstantiator(Set.of("read_file", "shell"));

    PersonaInstantiation result =
        instantiator.build(
            preset,
            new PersonaInstantiateRequest(
                "override-agent",
                new PersonaProviderSelection("mock", "mock-model"),
                List.of("shell", "shell", "unknown_tool"),
                null,
                true),
            new AgentLoader(root.resolve("agents"), Set.of("mock"), Set.of("read_file", "shell")));

    Profile profile =
        new AgentLoader(root.resolve("agents"), Set.of("mock"), Set.of())
            .parse(result.agentMarkdown(), "override-agent");
    assertThat(profile.tools()).containsExactly("shell", "unknown_tool");
    assertThat(result.warnings()).containsExactly("tool not registered: unknown_tool");
  }

  @Test
  @DisplayName("配置目录提供默认模型时，省略 model 可解析；未知 provider 与无默认模型均拒绝")
  void resolvesConfiguredDefaultModelAndRejectsIndeterminateProviders() {
    Persona preset = new PersonaPresetCatalog().find("general-assistant").orElseThrow();
    PersonaInstantiator instantiator =
        new PersonaInstantiator(Set.of(), java.util.Map.of("mock", "mock-default", "bare", ""));
    AgentLoader loader = new AgentLoader(root.resolve("agents"), Set.of("mock", "bare"), Set.of());

    PersonaInstantiation resolved =
        instantiator.build(
            preset,
            new PersonaInstantiateRequest(
                "default-model-agent", new PersonaProviderSelection("mock", " "), null, null, true),
            loader);
    assertThat(resolved.agentMarkdown()).contains("model: mock-default");

    assertThatThrownBy(
            () ->
                instantiator.build(
                    preset,
                    new PersonaInstantiateRequest(
                        "unknown-provider-agent",
                        new PersonaProviderSelection("ghost", "ghost-model"),
                        null,
                        null,
                        true),
                    loader))
        .isInstanceOf(PersonaException.class)
        .extracting(error -> ((PersonaException) error).code())
        .isEqualTo(PersonaErrorCode.PROVIDER_REQUIRED);

    assertThatThrownBy(
            () ->
                instantiator.build(
                    preset,
                    new PersonaInstantiateRequest(
                        "no-default-agent",
                        new PersonaProviderSelection("bare", ""),
                        null,
                        null,
                        true),
                    loader))
        .isInstanceOf(PersonaException.class)
        .extracting(error -> ((PersonaException) error).code())
        .isEqualTo(PersonaErrorCode.PROVIDER_REQUIRED);
  }
}
