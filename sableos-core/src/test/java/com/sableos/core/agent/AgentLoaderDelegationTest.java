package com.sableos.core.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sableos.core.profile.Profile;
import java.nio.file.Path;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 023：AGENT.md frontmatter {@code delegation} 段解析与结构校验。 */
class AgentLoaderDelegationTest {

  private final AgentLoader loader = new AgentLoader(Path.of(".sableos/agents"), Set.of("mock"));

  @Test
  @DisplayName("未声明 delegation 段：派生为 DISABLED，既有 Agent 100% 向后兼容")
  void missingSectionDerivesDisabled() {
    Profile profile = loader.parse(base(""), "agent");
    assertThat(profile.delegation()).isEqualTo(Profile.DelegationConfig.DISABLED);
    assertThat(profile.delegation().enabled()).isFalse();
    assertThat(profile.delegation().delegatableTools()).isEmpty();
  }

  @Test
  @DisplayName("完整 delegation 段：开关、上限、交互、可委派池与跨 Agent 规则全部派生")
  void fullSectionDerived() {
    Profile profile =
        loader.parse(
            base(
                "delegation:\n"
                    + "  enabled: true\n"
                    + "  max_work_orders: 3\n"
                    + "  allow_interaction: true\n"
                    + "  delegatable_tools:\n"
                    + "    - read_file\n"
                    + "    - grep\n"
                    + "  allowed_targets:\n"
                    + "    - target: researcher\n"
                    + "      allowed_tools:\n"
                    + "        - grep\n"
                    + "      allowed_data_fields:\n"
                    + "        - topic\n"),
            "agent");

    assertThat(profile.delegation().enabled()).isTrue();
    assertThat(profile.delegation().maxWorkOrders()).isEqualTo(3);
    assertThat(profile.delegation().allowInteraction()).isTrue();
    assertThat(profile.delegation().delegatableTools())
        .containsExactlyInAnyOrder("read_file", "grep");
    Profile.DelegationTargetRule rule = profile.delegation().ruleFor("researcher");
    assertThat(rule).isNotNull();
    assertThat(rule.allowedTools()).containsExactly("grep");
    assertThat(rule.allowedDataFields()).containsExactly("topic");
    assertThat(profile.delegation().ruleFor("unknown")).isNull();
  }

  @Test
  @DisplayName("max_work_orders 非正：结构违规直接拒绝")
  void nonPositiveMaxWorkOrdersRejected() {
    assertThatThrownBy(() -> loader.parse(base("delegation:\n  max_work_orders: 0\n"), "agent"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("max_work_orders");
  }

  @Test
  @DisplayName("delegatable_tools 含 delegate_task：首版深度 1，禁止再委派")
  void delegatableToolsMustNotContainDelegateTask() {
    assertThatThrownBy(
            () ->
                loader.parse(
                    base("delegation:\n  delegatable_tools:\n    - delegate_task\n"), "agent"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("delegate_task");
  }

  @Test
  @DisplayName("allowed_targets 目标重复：拒绝")
  void duplicateTargetsRejected() {
    assertThatThrownBy(
            () ->
                loader.parse(
                    base(
                        "delegation:\n"
                            + "  allowed_targets:\n"
                            + "    - target: researcher\n"
                            + "    - target: researcher\n"),
                    "agent"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("目标重复");
  }

  @Test
  @DisplayName("allowed_targets 缺 target：拒绝")
  void targetNameRequired() {
    assertThatThrownBy(
            () ->
                loader.parse(
                    base("delegation:\n  allowed_targets:\n    - allowed_tools:\n        - grep\n"),
                    "agent"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("target");
  }

  private static String base(String extra) {
    return "---\n"
        + "name: agent\n"
        + "description: 测试\n"
        + "provider:\n"
        + "  name: mock\n"
        + "  model: mock-model\n"
        + "tools:\n"
        + "  - read_file\n"
        + "  - grep\n"
        + extra
        + "---\n\n正文\n";
  }
}
