package com.sableos.boot.react;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sableos.boot.prompt.ContextBudgetProperties;
import com.sableos.boot.skill.SkillResourceProperties;
import com.sableos.core.context.ContextLoader;
import com.sableos.core.skill.SkillResourceTooLargeException;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

/**
 * 050 装配层验收：{@code sableos.skills.resource.max-bytes} 经 {@link SkillResourceProperties} 绑定后， 真的进入生产
 * {@link ContextLoader}（{@code ReactConfiguration} 的同一条装配路径）。
 *
 * <p>两段行为分别钉住：① 配置键能被 kebab 形式绑定（record + {@code @DefaultValue} 在 Boot 升级时会静默失效）； ② 绑定结果传给 {@code
 * ContextLoader} 后上限确实生效。只测 ① 会漏掉「键读了但没接线」。
 */
class SkillResourceConfigurationTest {

  private static final String SKILL = "debug-guide";

  @TempDir Path workspace;

  private final ApplicationContextRunner runner =
      new ApplicationContextRunner().withUserConfiguration(PropsConfig.class);

  private void writeResource(String relative, byte[] content) {
    try {
      Path file = workspace.resolve(relative);
      Files.createDirectories(file.getParent());
      Files.write(file, content);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private void bindSkill() {
    try {
      Path skillDir = workspace.resolve("skills").resolve(SKILL);
      Files.createDirectories(skillDir.resolve("references"));
      Files.writeString(
          skillDir.resolve("SKILL.md"), "---\nname: debug-guide\n---\n正文", StandardCharsets.UTF_8);
      Files.writeString(
          skillDir.resolve("references").resolve("debugging.md"),
          "0123456789",
          StandardCharsets.UTF_8);
      Path agentDir = Files.createDirectories(workspace.resolve("agents").resolve("ops"));
      Files.writeString(agentDir.resolve("AGENT.md"), "你是运维助手。", StandardCharsets.UTF_8);
      Path link = agentDir.resolve("skills").resolve(SKILL);
      Files.createDirectories(link.getParent());
      Files.createSymbolicLink(link, skillDir);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private ContextLoader productionLoader(
      ContextBudgetProperties properties, SkillResourceProperties skillProperties) {
    return new ReactConfiguration()
        .contextLoader(workspace.toAbsolutePath().toString(), properties, skillProperties);
  }

  @Test
  @DisplayName("未配置：默认上限 256 KiB")
  void defaultLimitIsApplied() {
    runner.run(
        context -> {
          assertThat(context).hasNotFailed();
          SkillResourceProperties properties = context.getBean(SkillResourceProperties.class);
          assertThat(properties.maxResourceBytes())
              .isEqualTo(SkillResourceProperties.Resource.DEFAULT_MAX_BYTES)
              .isEqualTo(256 * 1024);
        });
  }

  @Test
  @DisplayName("kebab 键覆盖：sableos.skills.resource.max-bytes 绑定成功")
  void kebabOverrideBinds() {
    runner
        .withPropertyValues("sableos.skills.resource.max-bytes=8")
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              assertThat(context.getBean(SkillResourceProperties.class).maxResourceBytes())
                  .isEqualTo(8);
            });
  }

  @Test
  @DisplayName("键真的接线：装配后的加载器按配置上限拒绝超限资源")
  void loaderHonorsConfiguredLimit() {
    bindSkill();
    runner
        .withPropertyValues("sableos.skills.resource.max-bytes=8")
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              ContextLoader loader =
                  productionLoader(
                      context.getBean(ContextBudgetProperties.class),
                      context.getBean(SkillResourceProperties.class));
              assertThat(loader.maxSkillResourceBytes()).isEqualTo(8);
              assertThatThrownBy(
                      () -> loader.readBoundSkillResource("ops", SKILL, "references/debugging.md"))
                  .isInstanceOf(SkillResourceTooLargeException.class)
                  .hasMessageContaining("references/debugging.md")
                  .hasMessageContaining("8 bytes");
            });
  }

  @Test
  @DisplayName("非正上限：配置绑定期即失败，不静默回落")
  void nonPositiveLimitFailsBinding() {
    runner
        .withPropertyValues("sableos.skills.resource.max-bytes=0")
        .run(context -> assertThat(context).hasFailed());
    runner
        .withPropertyValues("sableos.skills.resource.max-bytes=-1")
        .run(context -> assertThat(context).hasFailed());
  }

  @Test
  @DisplayName("与 046 的规则文件上限互不影响：两者各自独立生效")
  void ruleFileLimitAndResourceLimitAreIndependent() {
    bindSkill();
    runner
        .withPropertyValues(
            "sableos.context.rules.max-file-bytes=1048576", "sableos.skills.resource.max-bytes=16")
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              ContextLoader loader =
                  productionLoader(
                      context.getBean(ContextBudgetProperties.class),
                      context.getBean(SkillResourceProperties.class));
              assertThat(loader.maxRuleFileBytes()).isEqualTo(1048576);
              assertThat(loader.maxSkillResourceBytes()).isEqualTo(16);
              // 10 字节资源在 16 的上限下可读，规则文件上限远大于它、互不相干。
              assertThat(
                      loader
                          .readBoundSkillResource("ops", SKILL, "references/debugging.md")
                          .bytes())
                  .isEqualTo(10);
            });
  }

  @Configuration
  @EnableConfigurationProperties({ContextBudgetProperties.class, SkillResourceProperties.class})
  static class PropsConfig {}
}
