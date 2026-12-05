package com.sableos.core.skill;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** TC-028-01 / TC-028-02 的绑定扫描部分：有效相对软链、断链与非法条目区分。 */
class SkillBindingScannerTest {

  private static final String SKILL_MD = "---\nname: report-format\ndescription: 差异报告格式\n---\n正文\n";

  @TempDir Path workspace;

  private Path agentsDir;
  private Path skillsRoot;
  private SkillBindingScanner scanner;

  @BeforeEach
  void setUp() throws IOException {
    agentsDir = workspace.resolve("agents");
    skillsRoot = workspace.resolve("skills");
    Files.createDirectories(agentsDir);
    Files.createDirectories(skillsRoot.resolve("report-format"));
    Files.writeString(
        skillsRoot.resolve("report-format").resolve("SKILL.md"), SKILL_MD, StandardCharsets.UTF_8);
    scanner = new SkillBindingScanner(agentsDir, skillsRoot);
  }

  @Test
  @DisplayName("有效相对软链计入 boundAgents")
  void validSymlinkCounts() throws IOException {
    createAgentLink("agent-a", "report-format");

    SkillBindingImpact impact = scanner.scan("report-format", "1.0.0");

    assertThat(impact.boundAgents()).containsExactly("agent-a");
    assertThat(impact.hasBrokenLinks()).isFalse();
    assertThat(impact.brokenLinkAgents()).isEmpty();
  }

  @Test
  @DisplayName("指向已删目标的软链计入断链")
  void brokenSymlinkCounts() throws IOException {
    createAgentLink("agent-b", "missing-skill");

    SkillBindingImpact impact = scanner.scan("missing-skill", null);

    assertThat(impact.boundAgents()).isEmpty();
    assertThat(impact.hasBrokenLinks()).isTrue();
    assertThat(impact.brokenLinkAgents()).containsExactly("agent-b");
  }

  @Test
  @DisplayName("同名普通目录不是有效绑定")
  void plainDirectoryIsNotBinding() throws IOException {
    Path plain = agentsDir.resolve("agent-c").resolve("skills").resolve("report-format");
    Files.createDirectories(plain);

    SkillBindingImpact impact = scanner.scan("report-format", "1.0.0");

    assertThat(impact.boundAgents()).isEmpty();
    assertThat(impact.brokenLinkAgents()).isEmpty();
  }

  @Test
  @DisplayName("多个 Agent 绑定按字典序返回")
  void multipleAgentsSorted() throws IOException {
    createAgentLink("agent-z", "report-format");
    createAgentLink("agent-a", "report-format");

    SkillBindingImpact impact = scanner.scan("report-format", "1.0.0");

    assertThat(impact.boundAgents()).containsExactly("agent-a", "agent-z");
  }

  private void createAgentLink(String agentName, String skillName) throws IOException {
    Path skillsDir = agentsDir.resolve(agentName).resolve("skills");
    Files.createDirectories(skillsDir);
    Path link = skillsDir.resolve(skillName);
    // 相对软链：../../../skills/<skillName>
    Path relative = link.getParent().relativize(skillsRoot.resolve(skillName));
    try {
      Files.createSymbolicLink(link, relative);
    } catch (UnsupportedOperationException | IOException e) {
      // 某些文件系统 / Windows 非管理员环境不支持建软链：跳过该用例。
      org.junit.jupiter.api.Assumptions.assumeTrue(false, "当前文件系统不支持创建符号链接");
    }
  }
}
