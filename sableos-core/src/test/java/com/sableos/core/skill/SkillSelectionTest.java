package com.sableos.core.skill;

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

/**
 * 051：`--skill` 的语法校验与绑定校验。
 *
 * <p>绑定用例建真实相对软链，与 028 / 031 的夹具形态一致；文件系统不支持软链时 `assumeTrue` 跳过（同 `SkillBindingScannerTest`
 * 口径），不把环境限制伪装成断言失败。
 */
class SkillSelectionTest {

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
        "---\nname: " + skillName + "\ndescription: " + description + "\n---\n\n正文\n",
        StandardCharsets.UTF_8);
    Path link = agentDir.resolve("skills").resolve(skillName);
    Files.createDirectories(link.getParent());
    try {
      Files.createSymbolicLink(link, dir);
    } catch (UnsupportedOperationException | IOException e) {
      assumeTrue(false, "当前文件系统不支持创建符号链接");
    }
  }

  // ---------- 语法 ----------

  @Test
  @DisplayName("空输入与 null 视为未点名")
  void normalize_emptyMeansNoSelection() {
    assertThat(SkillSelection.normalize(null).skills()).isEmpty();
    assertThat(SkillSelection.normalize(List.of()).failed()).isFalse();
  }

  @Test
  @DisplayName("去重保序、首尾空白被裁掉")
  void normalize_dedupesAndTrims() {
    SkillSelection.Result result =
        SkillSelection.normalize(List.of(" report-format ", "b", "report-format"));

    assertThat(result.failed()).isFalse();
    assertThat(result.skills()).containsExactly("report-format", "b");
    assertThat(result.error()).isNull();
  }

  @Test
  @DisplayName("空 token（逗号前后漏写）直接拒绝，不静默丢弃")
  void normalize_rejectsEmptyToken() {
    SkillSelection.Result result = SkillSelection.normalize(List.of("a", "  "));

    assertThat(result.failed()).isTrue();
    assertThat(result.error()).contains("不能为空");
    assertThat(result.errorCode()).isEqualTo("INVALID_ARGUMENT");
  }

  @Test
  @DisplayName("非法名字（路径穿越 / 超长）被拒")
  void normalize_rejectsIllegalName() {
    assertThat(SkillSelection.normalize(List.of("../escape")).failed()).isTrue();
    assertThat(SkillSelection.normalize(List.of("a/b")).failed()).isTrue();
    assertThat(SkillSelection.normalize(List.of("x".repeat(65))).failed()).isTrue();
  }

  @Test
  @DisplayName("超过上限 8 个被拒，恰好 8 个通过")
  void normalize_enforcesLimit() {
    List<String> eight = List.of("s1", "s2", "s3", "s4", "s5", "s6", "s7", "s8");
    assertThat(SkillSelection.normalize(eight).failed()).isFalse();

    List<String> nine = List.of("s1", "s2", "s3", "s4", "s5", "s6", "s7", "s8", "s9");
    SkillSelection.Result result = SkillSelection.normalize(nine);
    assertThat(result.failed()).isTrue();
    assertThat(result.error()).contains("最多点名 8 个");
  }

  // ---------- 绑定 ----------

  @Test
  @DisplayName("已绑定名字通过校验，绑定清单可列出")
  void checkBindings_acceptsBoundName() throws IOException {
    bind("report-format", "分级规则");

    ContextLoader loader = loader();
    assertThat(loader.boundSkillNames("daily-reconcile")).containsExactly("report-format");

    SkillSelection.Result result =
        SkillSelection.checkBindings(loader, "daily-reconcile", List.of("report-format"));
    assertThat(result.failed()).isFalse();
    assertThat(result.skills()).containsExactly("report-format");
  }

  @Test
  @DisplayName("未绑定名字被拒，消息点名 Skill 与 Agent 并列出已绑定集合")
  void checkBindings_rejectsUnboundName() throws IOException {
    bind("report-format", "分级规则");

    SkillSelection.Result result =
        SkillSelection.checkBindings(loader(), "daily-reconcile", List.of("unknown-skill"));

    assertThat(result.failed()).isTrue();
    assertThat(result.errorCode()).isEqualTo("SKILL_NOT_BOUND");
    assertThat(result.error())
        .contains("unknown-skill")
        .contains("daily-reconcile")
        .contains("已绑定的 Skill 有：")
        .contains("report-format");
  }

  @Test
  @DisplayName("一个 Agent 完全没绑定时，错误消息给出「（无）」")
  void checkBindings_listsEmptySetExplicitly() {
    SkillSelection.Result result =
        SkillSelection.checkBindings(loader(), "daily-reconcile", List.of("report-format"));

    assertThat(result.failed()).isTrue();
    assertThat(result.error()).contains("已绑定的 Skill 有：（无）");
  }

  @Test
  @DisplayName("多个名字里只有一个未绑定：全部拒绝并只点名未绑定的那个")
  void checkBindings_reportsOnlyUnboundOnes() throws IOException {
    bind("report-format", "分级规则");

    SkillSelection.Result result =
        SkillSelection.checkBindings(
            loader(), "daily-reconcile", List.of("report-format", "missing-one"));

    assertThat(result.failed()).isTrue();
    assertThat(result.error()).contains("missing-one").doesNotContain("Skill 未绑定：report-format");
  }

  @Test
  @DisplayName("断链不算已绑定")
  void checkBindings_brokenLinkIsNotBound() throws IOException {
    bind("report-format", "分级规则");
    Path link = agentDir.resolve("skills").resolve("report-format");
    Files.delete(link);
    Files.createSymbolicLink(link, skillsRoot.resolve("does-not-exist"));

    assertThat(loader().boundSkillNames("daily-reconcile")).isEmpty();
    assertThat(
            SkillSelection.checkBindings(loader(), "daily-reconcile", List.of("report-format"))
                .failed())
        .isTrue();
  }

  @Test
  @DisplayName("skills/ 下的普通目录不是绑定（不因存在目录就放行）")
  void checkBindings_plainDirectoryIsNotBound() throws IOException {
    Files.createDirectories(agentDir.resolve("skills").resolve("report-format"));

    assertThat(loader().boundSkillNames("daily-reconcile")).isEmpty();
    assertThat(
            SkillSelection.checkBindings(loader(), "daily-reconcile", List.of("report-format"))
                .failed())
        .isTrue();
  }

  @Test
  @DisplayName("无 ContextLoader 时 fail-closed：点名即拒绝，不静默放行")
  void checkBindings_requiresLoader() {
    SkillSelection.Result result =
        SkillSelection.checkBindings(null, "daily-reconcile", List.of("report-format"));

    assertThat(result.failed()).isTrue();
    assertThat(result.errorCode()).isEqualTo("INVALID_ARGUMENT");
    assertThat(result.error()).contains("无法校验 Skill 绑定");
  }

  @Test
  @DisplayName("未点名时不要求 loader（既有路径零变化）")
  void checkBindings_withoutSelectionNeedsNoLoader() {
    SkillSelection.Result result = SkillSelection.checkBindings(null, "daily-reconcile", List.of());

    assertThat(result.failed()).isFalse();
    assertThat(result.skills()).isEmpty();
  }

  @Test
  @DisplayName("错误清单超过 20 个时以「等 N 个」收尾")
  void renderBound_truncatesLongList() {
    List<String> many =
        java.util.stream.IntStream.rangeClosed(1, 25).mapToObj(i -> "s" + i).toList();

    String rendered = SkillSelection.renderBound(many);

    assertThat(rendered).startsWith("s1").contains("等 25 个").doesNotContain("s21");
  }
}
