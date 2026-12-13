package com.sableos.tool.builtin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sableos.core.context.ContextLoader;
import com.sableos.core.profile.Profile;
import com.sableos.core.profile.ProfileContext;
import com.sableos.core.skill.SkillNotBoundException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 050：{@code SkillTools.load_skill_resource} 的输出形态与 Agent 上下文绑定。
 *
 * <p>三层断言：
 *
 * <ol>
 *   <li><b>来源行</b>：首行形如 {@code [skill=… path=… type=… bytes=…]}，便于模型引用与审计核对，且<b>不含真实绝对路径</b>；
 *   <li><b>空文件</b>：渲染「（空文件）」而不是空串（空串会被上层当成「没有结果」）；
 *   <li><b>无 Agent 上下文</b>：明确报错，而不是拿 null 名字去查绑定（那会抛一个难以理解的 NPE）。
 * </ol>
 *
 * <p>路径校验本身由 {@code ContextLoaderSkillResourceTest} 覆盖；这里只钉工具层的渲染与上下文边界。
 */
class SkillToolsTest {

  private static final String SKILL = "debug-guide";

  @TempDir Path root;

  private Path agentsDir;
  private Path skillDir;

  @BeforeEach
  void setUp() throws IOException {
    agentsDir = root.resolve("agents");
    Path agentDir = Files.createDirectories(agentsDir.resolve("ops"));
    Files.writeString(agentDir.resolve("AGENT.md"), "你是运维助手。", StandardCharsets.UTF_8);

    skillDir = Files.createDirectories(root.resolve("skills").resolve(SKILL));
    Files.writeString(
        skillDir.resolve("SKILL.md"),
        "---\nname: debug-guide\ndescription: 排障参考\n---\n正文",
        StandardCharsets.UTF_8);
    Files.createDirectories(skillDir.resolve("references"));
    Files.writeString(
        skillDir.resolve("references").resolve("debugging.md"), "# 排障清单\n", StandardCharsets.UTF_8);
    Files.writeString(skillDir.resolve("empty.md"), "", StandardCharsets.UTF_8);

    Path link = agentDir.resolve("skills").resolve(SKILL);
    Files.createDirectories(link.getParent());
    Files.createSymbolicLink(link, skillDir);
  }

  @AfterEach
  void clearContext() {
    ProfileContext.clear();
  }

  private SkillTools tools() {
    return new SkillTools(new ContextLoader(agentsDir, root, root.resolve("skills")));
  }

  private static Profile profile(String name) {
    return new Profile(
        name,
        null,
        null,
        new Profile.ProviderRef("mock", "model", null),
        List.of("load_skill_resource"),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        new Profile.Settings(4, 4));
  }

  @Test
  @DisplayName("首行带来源（skill / path / type / bytes），内容紧随其后，不含真实绝对目录")
  void renderedOutputCarriesSourceAndNeverAbsolutePath() {
    ProfileContext.set(profile("ops"));

    String output = tools().loadSkillResource(SKILL, "references/debugging.md");

    assertThat(output)
        .startsWith("[skill=debug-guide path=references/debugging.md")
        .contains("type=text/markdown")
        .contains("bytes=")
        .contains("# 排障清单");
    assertThat(output).as("不回显主机文件系统布局").doesNotContain(root.toString());
  }

  @Test
  @DisplayName("空文件渲染「（空文件）」，不返回空串")
  void emptyFileIsRenderedExplicitly() {
    ProfileContext.set(profile("ops"));

    String output = tools().loadSkillResource(SKILL, "empty.md");

    assertThat(output).contains("bytes=0").contains("（空文件）");
  }

  @Test
  @DisplayName("非 Markdown 资源标 text/plain")
  void nonMarkdownIsPlainText() throws IOException {
    ProfileContext.set(profile("ops"));

    assertThat(tools().loadSkillResource(SKILL, "SKILL.md")).contains("type=text/markdown");
    Files.writeString(skillDir.resolve("notes.txt"), "x", StandardCharsets.UTF_8);
    assertThat(tools().loadSkillResource(SKILL, "notes.txt")).contains("type=text/plain");
  }

  @Test
  @DisplayName("无 Agent 上下文：明确报错，不发散成 NPE")
  void missingProfileContextFailsClearly() {
    assertThatThrownBy(() -> tools().loadSkillResource(SKILL, "references/debugging.md"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("当前无 Agent 上下文");
  }

  @Test
  @DisplayName("未绑定该 Skill：工具层原样抛出 SkillNotBoundException（由 ToolExecutor 收成失败结果并落审计）")
  void unboundSkillPropagatesTypedException() {
    ProfileContext.set(profile("stranger"));

    assertThatThrownBy(() -> tools().loadSkillResource(SKILL, "references/debugging.md"))
        .isInstanceOf(SkillNotBoundException.class);
  }

  @Test
  @DisplayName("load_skill_body 行为不变（028 回归）：正文剥离 frontmatter 并带 description")
  void skillBodyBehaviourUnchanged() {
    ProfileContext.set(profile("ops"));

    String body = tools().loadSkillBody(SKILL);

    assertThat(body).startsWith("排障参考").contains("正文").doesNotContain("description:");
  }
}
