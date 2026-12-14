package com.sableos.boot.react;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sableos.boot.prompt.ContextBudgetProperties;
import com.sableos.core.context.ContextLoader;
import com.sableos.core.context.ContextRuleFileTooLargeException;
import com.sableos.core.profile.Profile;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

/**
 * 046 装配层验收：{@code sableos.context.rules.max-file-bytes} 与 {@code
 * sableos.context.bootstrap.defaults} 经 {@link ContextBudgetProperties} 绑定后，真的进入生产 {@link
 * ContextLoader}（{@code ReactConfiguration} 的同一条 装配路径）。
 *
 * <p>两段行为分别钉住：① 配置键能被 kebab 形式绑定（record + {@code @DefaultValue} 在 Boot 升级时会静默失效）； ② 绑定结果传给 {@code
 * ContextLoader} 后上限与默认清单确实生效。只测 ① 会漏掉「键读了但没接线」。
 */
class ContextRuleFilesConfigurationTest {

  @TempDir Path workspace;

  private final ApplicationContextRunner runner =
      new ApplicationContextRunner().withUserConfiguration(PropsConfig.class);

  private static Profile profile(String name, List<String> bootstrap) {
    return new Profile(
        name, null, null, null, List.of(), List.of(), List.of(), List.of(), bootstrap, null);
  }

  private void writeWorkspaceFile(String relative, String content) {
    try {
      Path file = workspace.resolve(relative);
      Path parent = file.getParent();
      if (parent != null) {
        Files.createDirectories(parent);
      }
      Files.writeString(file, content, StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** 直接调用生产的 {@code ReactConfiguration.contextLoader} 工厂方法（无需起整套容器）， 证明两个键真的进了装配，而不只是「绑定成功但没人读」。 */
  private ContextLoader productionLoader(ContextBudgetProperties properties) {
    return new ReactConfiguration()
        .contextLoader(
            workspace.toAbsolutePath().toString(),
            properties,
            new com.sableos.boot.skill.SkillResourceProperties(
                new com.sableos.boot.skill.SkillResourceProperties.Resource(null)));
  }

  @Test
  @DisplayName("未配置：默认上限 1 MiB、默认清单为空")
  void defaultsAreApplied() {
    runner.run(
        context -> {
          assertThat(context).hasNotFailed();
          ContextBudgetProperties properties = context.getBean(ContextBudgetProperties.class);
          assertThat(properties.maxRuleFileBytes())
              .isEqualTo(ContextBudgetProperties.RuleFiles.DEFAULT_MAX_FILE_BYTES);
          assertThat(properties.bootstrapDefaults()).isEmpty();
        });
  }

  @Test
  @DisplayName("kebab 键覆盖：max-file-bytes 与 bootstrap.defaults 都绑定成功")
  void kebabOverridesBind() {
    runner
        .withPropertyValues(
            "sableos.context.rules.max-file-bytes=32",
            "sableos.context.bootstrap.defaults[0]=AGENTS.md",
            "sableos.context.bootstrap.defaults[1]=docs/shared.md")
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              ContextBudgetProperties properties = context.getBean(ContextBudgetProperties.class);
              assertThat(properties.maxRuleFileBytes()).isEqualTo(32);
              assertThat(properties.bootstrapDefaults())
                  .containsExactly("AGENTS.md", "docs/shared.md");
            });
  }

  @Test
  @DisplayName("装配后的加载器按配置上限判定：超限文件在加载器上失败并点名相对路径")
  void loaderHonorsConfiguredLimit() {
    writeWorkspaceFile("AGENTS.md", "规".repeat(20));
    runner
        .withPropertyValues(
            "sableos.context.rules.max-file-bytes=16",
            "sableos.context.bootstrap.defaults[0]=AGENTS.md")
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              ContextLoader loader =
                  productionLoader(context.getBean(ContextBudgetProperties.class));
              assertThat(loader.maxRuleFileBytes()).isEqualTo(16);
              assertThatThrownBy(() -> loader.systemPrompt(profile("any", List.of())))
                  .isInstanceOf(ContextRuleFileTooLargeException.class)
                  .hasMessageContaining("AGENTS.md")
                  .hasMessageContaining("16 bytes");
            });
  }

  @Test
  @DisplayName("装配后的加载器加载默认清单：未在 Agent 里配置也能看到共享规则")
  void loaderInjectsWorkspaceDefaults() {
    writeWorkspaceFile("AGENTS.md", "共享约定正文。");
    writeWorkspaceFile("agents/new-agent/AGENT.md", "新建 Agent 正文。");
    runner
        .withPropertyValues("sableos.context.bootstrap.defaults[0]=AGENTS.md")
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              ContextLoader loader =
                  productionLoader(context.getBean(ContextBudgetProperties.class));
              assertThat(loader.systemPrompt(profile("new-agent", List.of())))
                  .contains("共享约定正文。")
                  .contains("新建 Agent 正文。");
            });
  }

  @Test
  @DisplayName("非正上限：配置绑定期即失败，不静默回落")
  void nonPositiveLimitFailsBinding() {
    runner
        .withPropertyValues("sableos.context.rules.max-file-bytes=0")
        .run(context -> assertThat(context).hasFailed());
  }

  @Configuration
  @EnableConfigurationProperties(ContextBudgetProperties.class)
  static class PropsConfig {}
}
