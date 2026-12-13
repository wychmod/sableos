package com.sableos.core.prompt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.sableos.core.context.ContextLoader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 051：本轮点名 Skill 的系统指令附加段。 */
class SkillFocusPromptTest {

  @TempDir Path root;

  private Path agentsDir;
  private Path skillsRoot;
  private Path agentDir;

  @BeforeEach
  void setUp() throws IOException {
    agentsDir = root.resolve("agents");
    skillsRoot = root.resolve("skills");
    agentDir = Files.createDirectories(agentsDir.resolve("daily-reconcile"));
    Files.createDirectories(skillsRoot);
    Files.writeString(
        agentDir.resolve("AGENT.md"),
        "---\nname: daily-reconcile\n---\n\n你是日报助手。\n",
        StandardCharsets.UTF_8);
  }

  private ContextLoader loader() {
    return new ContextLoader(agentsDir, root, skillsRoot);
  }

  private void bind(String skillName, String description) throws IOException {
    Path dir = Files.createDirectories(skillsRoot.resolve(skillName));
    Files.writeString(
        dir.resolve("SKILL.md"),
        "---\nname: " + skillName + "\ndescription: " + description + "\n---\n\n正文内容\n",
        StandardCharsets.UTF_8);
    Path link = agentDir.resolve("skills").resolve(skillName);
    Files.createDirectories(link.getParent());
    try {
      Files.createSymbolicLink(link, dir);
    } catch (UnsupportedOperationException | IOException e) {
      assumeTrue(false, "当前文件系统不支持创建符号链接");
    }
  }

  @Test
  @DisplayName("未点名时返回 null（提示逐字节不变的前置条件）")
  void render_returnsNullWhenNothingSelected() {
    assertThat(SkillFocusPrompt.render(loader(), "daily-reconcile", null)).isNull();
    assertThat(SkillFocusPrompt.render(loader(), "daily-reconcile", List.of())).isNull();
  }

  @Test
  @DisplayName("已点名：段落含 Skill 名、load_skill_body 要求与描述")
  void render_containsNameInstructionAndDescription() throws IOException {
    bind("report-format", "对账差异报告的分级规则");

    String rendered =
        SkillFocusPrompt.render(loader(), "daily-reconcile", List.of("report-format"));

    assertThat(rendered)
        .contains("本轮点名的 Skill")
        .contains("load_skill_body")
        .contains("`report-format`")
        .contains("对账差异报告的分级规则")
        .doesNotStartWith("\n");
  }

  @Test
  @DisplayName("多个 Skill 各占一行，顺序与输入一致")
  void render_keepsInputOrder() throws IOException {
    bind("b-skill", "第二个");
    bind("a-skill", "第一个");

    String rendered =
        SkillFocusPrompt.render(loader(), "daily-reconcile", List.of("b-skill", "a-skill"));

    assertThat(rendered.indexOf("`b-skill`")).isLessThan(rendered.indexOf("`a-skill`"));
  }

  @Test
  @DisplayName("描述超长被截断到 200 字符，换行折叠成下划线")
  void render_truncatesAndFlattensDescription() throws IOException {
    String longDescription = "很长的描述" + "x".repeat(400);
    bind("long-skill", longDescription);

    String rendered = SkillFocusPrompt.render(loader(), "daily-reconcile", List.of("long-skill"));

    String line =
        rendered.lines().filter(value -> value.contains("`long-skill`")).findFirst().orElseThrow();
    // 前缀「- `long-skill`：」不计入 200 字符上限。
    int descriptionStart = line.indexOf('：') + 1;
    assertThat(line.substring(descriptionStart)).hasSize(SkillFocusPrompt.MAX_DESCRIPTION_CHARS);
    assertThat(line).doesNotContain("\n").doesNotContain("_");
  }

  @Test
  @DisplayName("描述里的凭据被脱敏（复用 SensitiveDataSanitizer）")
  void render_redactsCredentialsInDescription() throws IOException {
    bind("secret-skill", "调用示例：token=sk-abcdef0123456789");

    String rendered = SkillFocusPrompt.render(loader(), "daily-reconcile", List.of("secret-skill"));

    assertThat(rendered).contains("[REDACTED]").doesNotContain("sk-abcdef0123456789");
  }

  @Test
  @DisplayName("校验后被撤绑定：跳过该条并记 WARN，其余照常注入，绝不抛出")
  void render_skipsRevokedBindingWithoutFailing() throws IOException {
    bind("keep-skill", "保留");
    bind("gone-skill", "会被撤掉");
    Files.delete(agentDir.resolve("skills").resolve("gone-skill"));

    String rendered =
        SkillFocusPrompt.render(loader(), "daily-reconcile", List.of("keep-skill", "gone-skill"));

    assertThat(rendered).contains("`keep-skill`").doesNotContain("`gone-skill`");
  }

  @Test
  @DisplayName("非法名不注入（入口校验被绕过时的兜底）")
  void render_skipsIllegalName() {
    String rendered = SkillFocusPrompt.render(loader(), "daily-reconcile", List.of("../escape"));

    assertThat(rendered).isNull();
  }

  @Test
  @DisplayName("无 loader 时按名字渲染（描述缺席），不抛异常")
  void render_withoutLoaderStillNames() {
    String rendered = SkillFocusPrompt.render(null, "daily-reconcile", List.of("report-format"));

    assertThat(rendered).contains("`report-format`").contains("load_skill_body");
  }

  @Test
  @DisplayName("超过 8 个（绕过入口校验）时只渲染前 8 个")
  void render_capsAtEight() {
    List<String> nine = List.of("s1", "s2", "s3", "s4", "s5", "s6", "s7", "s8", "s9");

    String rendered = SkillFocusPrompt.render(null, "daily-reconcile", nine);

    assertThat(rendered).contains("`s8`").doesNotContain("`s9`");
  }
}
