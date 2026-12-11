package com.sableos.tool.sandbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 043 配置绑定（FR-011 / FR-012）：合法配置折成不可变策略，非法配置在构造 / 折换期快速失败。
 *
 * <p>这里直接构造 record 而不是起 Spring 上下文：绑定语义由 Boot 的宽松绑定承担，本类只钉「记录 → 策略」这一层与 fail-fast 口径；真实属性文件路径由
 * {@code ToolConfiguration} 的 {@code @EnableConfigurationProperties} 覆盖。
 */
class ShellArgumentPolicyPropertiesTest {

  @Test
  @DisplayName("零配置_策略为空且不过滤任何调用")
  void emptyConfiguration_isNotTightening() {
    ShellArgumentPolicyProperties properties = new ShellArgumentPolicyProperties(null);

    assertThat(properties.executables()).isEmpty();
    ShellArgumentPolicy policy = properties.toPolicy();
    assertThat(policy.isEmpty()).isTrue();
    assertThat(policy.check("git", List.of("push", "origin", "main")).allowed()).isTrue();
  }

  @Test
  @DisplayName("合法配置_折成与手写等价的策略")
  void validConfiguration_foldsToPolicy() {
    ShellArgumentPolicy policy = properties().toPolicy();

    assertThat(policy.isEmpty()).isFalse();
    assertThat(policy.check("git", List.of("status", "--short")).allowed()).isTrue();
    assertThat(policy.check("git", List.of("push")).allowed()).isFalse();
  }

  @Test
  @DisplayName("allow-positionals 缺省为 false（包装类型，零配置不会被绑成放行）")
  void allowPositionals_defaultsToFalse() {
    ShellArgumentPolicy policy = properties().toPolicy();

    assertThat(policy.check("git", List.of("status", "file")).allowed()).isFalse();
  }

  @Test
  @DisplayName("空子命令名_折换期失败")
  void blankSubCommandName_failsFast() {
    Map<String, ShellArgumentPolicyProperties.SubCommand> subCommands = new LinkedHashMap<>();
    subCommands.put("  ", new ShellArgumentPolicyProperties.SubCommand(List.of(), false));
    ShellArgumentPolicyProperties properties =
        new ShellArgumentPolicyProperties(
            Map.of(
                "git",
                new ShellArgumentPolicyProperties.Executable(
                    List.of(), List.of(), List.of(), subCommands)));

    assertThatThrownBy(properties::toPolicy).isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  @DisplayName("子命令名以 - 开头_折换期失败（永远抢不到首 token 位置）")
  void dashPrefixedSubCommand_failsFast() {
    ShellArgumentPolicyProperties properties =
        new ShellArgumentPolicyProperties(
            Map.of(
                "git",
                new ShellArgumentPolicyProperties.Executable(
                    List.of(),
                    List.of(),
                    List.of(),
                    Map.of(
                        "--flag",
                        new ShellArgumentPolicyProperties.SubCommand(List.of(), false)))));

    assertThatThrownBy(properties::toPolicy)
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("- 开头");
  }

  @Test
  @DisplayName("选项条目含空白_折换期失败")
  void whitespaceOption_failsFast() {
    ShellArgumentPolicyProperties properties =
        new ShellArgumentPolicyProperties(
            Map.of(
                "git",
                new ShellArgumentPolicyProperties.Executable(
                    List.of(),
                    List.of(),
                    List.of(),
                    Map.of(
                        "status",
                        new ShellArgumentPolicyProperties.SubCommand(List.of("--a --b"), false)))));

    assertThatThrownBy(properties::toPolicy)
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("空白");
  }

  @Test
  @DisplayName("没有 global-options 的 value-options_折换期失败")
  void valueOptionOutsideGlobals_failsFast() {
    ShellArgumentPolicyProperties properties =
        new ShellArgumentPolicyProperties(
            Map.of(
                "git",
                new ShellArgumentPolicyProperties.Executable(
                    List.of(),
                    List.of("-C"),
                    List.of(),
                    Map.of(
                        "status",
                        new ShellArgumentPolicyProperties.SubCommand(List.of(), false)))));

    assertThatThrownBy(properties::toPolicy)
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("value-options");
  }

  private static ShellArgumentPolicyProperties properties() {
    return new ShellArgumentPolicyProperties(
        Map.of(
            "git",
            new ShellArgumentPolicyProperties.Executable(
                List.of("-C"),
                List.of("-C"),
                List.of("-c", "--exec-path", "--upload-pack="),
                Map.of(
                    "status",
                    new ShellArgumentPolicyProperties.SubCommand(
                        List.of("--short", "--porcelain"), false),
                    "diff",
                    new ShellArgumentPolicyProperties.SubCommand(
                        List.of("--stat", "--max-count="), true)))));
  }
}
