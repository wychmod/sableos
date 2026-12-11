package com.sableos.boot.tool;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.tool.ToolPreExecutionGuard;
import com.sableos.tool.sandbox.ShellArgumentPolicyProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

/**
 * 043 配置绑定：{@code sableos.tools.shell.arguments.*} 的层级形态能被 Spring Boot 真正绑到 {@link
 * ShellArgumentPolicyProperties}，并且装配层拿到的守卫会按它裁决。
 *
 * <p>为什么单独一条：record 的构造器校验与「YAML 键能不能绑上」是两件事——前者由 {@code ShellArgumentPolicyPropertiesTest}
 * 覆盖，后者只有起一次容器才能验。键名拼错（例如写成 {@code subCommands}）在纯单测里永远不会暴露，却会让生产部署「配了却不生效」。
 */
class ShellArgumentBindingTest {

  private final ApplicationContextRunner runner =
      new ApplicationContextRunner()
          .withUserConfiguration(BindingConfiguration.class)
          .withPropertyValues(
              "sableos.tools.shell.arguments.executables.git.global-options[0]=-C",
              "sableos.tools.shell.arguments.executables.git.value-options[0]=-C",
              "sableos.tools.shell.arguments.executables.git.denied-options[0]=--upload-pack=",
              "sableos.tools.shell.arguments.executables.git.sub-commands.status.options[0]=--short",
              "sableos.tools.shell.arguments.executables.git.sub-commands.diff.allow-positionals=true");

  @Test
  @DisplayName("层级键绑到 record：子命令 / 选项 / 危险选项 / 位置参数开关都对得上")
  void hierarchicalKeys_bindToRecord() {
    runner.run(
        context -> {
          assertThat(context).hasNotFailed();
          ShellArgumentPolicyProperties properties =
              context.getBean(ShellArgumentPolicyProperties.class);
          assertThat(properties.executables()).containsKey("git");
          ShellArgumentPolicyProperties.Executable git = properties.executables().get("git");
          assertThat(git.globalOptions()).containsExactly("-C");
          assertThat(git.valueOptions()).containsExactly("-C");
          assertThat(git.deniedOptions()).containsExactly("--upload-pack=");
          assertThat(git.subCommands()).containsKeys("status", "diff");
          // 包装类型：配了才是 true，没配保持 null（折成规则时才回落 false，见 ShellArgumentPolicy）。
          assertThat(git.subCommands().get("diff").allowPositionals()).isTrue();
          assertThat(git.subCommands().get("status").allowPositionals()).isNull();
          assertThat(
                  properties.toPolicy().check("git", java.util.List.of("status", "file")).allowed())
              .as("未配 allow-positionals 时按 false 处理")
              .isFalse();
        });
  }

  @Test
  @DisplayName("装配出的守卫按绑定结果裁决：获准放行、未获准拒绝")
  void guardUsesBoundPolicy() {
    runner.run(
        context -> {
          ToolPreExecutionGuard guard = context.getBean(ToolPreExecutionGuard.class);

          assertThat(
                  guard
                      .check(
                          "shell",
                          "{\"executable\":\"git\",\"arguments\":[\"status\",\"--short\"]}")
                      .allowed())
              .isTrue();
          assertThat(
                  guard
                      .check("shell", "{\"executable\":\"git\",\"arguments\":[\"push\"]}")
                      .allowed())
              .isFalse();
        });
  }

  @Test
  @DisplayName("未配置该项时绑定为空、不收紧任何调用")
  void absentConfiguration_doesNotTighten() {
    new ApplicationContextRunner()
        .withUserConfiguration(BindingConfiguration.class)
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              assertThat(context.getBean(ShellArgumentPolicyProperties.class).executables())
                  .isEmpty();
              assertThat(
                      context
                          .getBean(ToolPreExecutionGuard.class)
                          .check("shell", "{\"executable\":\"git\",\"arguments\":[\"push\"]}")
                          .allowed())
                  .isTrue();
            });
  }

  /** 只装配属性记录与守卫，不起整个应用上下文。 */
  @Configuration
  @EnableConfigurationProperties(ShellArgumentPolicyProperties.class)
  static class BindingConfiguration {

    @org.springframework.context.annotation.Bean
    ToolPreExecutionGuard shellArgumentGuard(ShellArgumentPolicyProperties properties) {
      return new com.sableos.tool.sandbox.ShellArgumentGuard(properties.toPolicy());
    }
  }
}
