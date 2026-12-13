package com.sableos.core.prompt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.sableos.core.context.ContextLoader;
import com.sableos.core.profile.Profile;
import com.sableos.core.run.CancellationToken;
import com.sableos.core.run.RunContext;
import com.sableos.core.run.RunMode;
import com.sableos.core.session.Session;
import com.sableos.core.tool.SableTool;
import com.sableos.core.tool.ToolCatalog;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 051：`--skill` 的注入点与「未点名时逐字节不变」。
 *
 * <p>两条组装路径（固定条数 `build` 与预算 `buildWithBudget`）都要覆盖：只改一条会让 CLI 与 `ReActLoop` 的回退路径行为不一致。
 */
class PromptBuilderSkillFocusTest {

  private static final String TIME_PATTERN = "当前时间：\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}";
  private static final String SKILL_NAME = "report-format";
  private static final String SKILL_DESCRIPTION = "对账差异报告的分级规则";

  private static final ToolCatalog EMPTY_CATALOG =
      new ToolCatalog() {
        @Override
        public List<SableTool> toolsFor(Profile profile) {
          return List.of();
        }

        @Override
        public SableTool find(String name) {
          return null;
        }
      };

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

  private PromptBuilder builder() {
    ContextLoader loader = new ContextLoader(agentsDir, root, skillsRoot);
    return new PromptBuilder(loader, EMPTY_CATALOG, null);
  }

  private static Profile profile() {
    return new Profile(
        "daily-reconcile",
        "日报 Agent",
        new Profile.Identity("daily-reconcile", "你是日报助手。"),
        new Profile.ProviderRef("mock", "small-window", null),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        new Profile.Settings(4, 20));
  }

  private static Session session() {
    Session session = new Session("s-1", "daily-reconcile", "cli", "u-1");
    session.appendUserMessage("帮我看今天的对账差异");
    return session;
  }

  private static RunContext runContext() {
    return new RunContext(
        "run-1",
        null,
        "s-1",
        "cli",
        RunMode.NORMAL,
        Instant.now().plusSeconds(60),
        new CancellationToken(),
        (type, payload) -> null);
  }

  private String frozen(String content) {
    return content.replaceAll(TIME_PATTERN, "<ts>");
  }

  // ---------- 未点名：逐字节不变 ----------

  @Test
  @DisplayName("没有运行上下文时，两条路径的内容都不含注入段")
  void withoutRunContext_noInjection() {
    PromptBuilder builder = builder();

    assertThat(builder.build(session(), profile()).content()).doesNotContain("本轮点名的 Skill");
    assertThat(builder.buildWithBudget(session(), profile()).request().content())
        .doesNotContain("本轮点名的 Skill");
  }

  @Test
  @DisplayName("运行上下文存在但未点名：与「没有运行上下文」逐字节一致")
  void runContextWithoutSelection_isByteIdentical() {
    PromptBuilder builder = builder();
    String baseline = frozen(builder.build(session(), profile()).content());

    RunContext context = runContext();
    try (RunContext.Scope ignored = RunContext.open(context)) {
      assertThat(frozen(builder.build(session(), profile()).content())).isEqualTo(baseline);
      assertThat(builder.buildWithBudget(session(), profile()).request().content())
          .doesNotContain("本轮点名的 Skill");
    }
  }

  // ---------- 已点名 ----------

  @Test
  @DisplayName("固定条数路径：注入段在系统指令之后、当前任务之前，含名字与动作要求")
  void build_injectsSkillFocusBeforeCurrentTask() throws IOException {
    bind(SKILL_NAME, SKILL_DESCRIPTION);
    RunContext context = runContext();
    context.selectedSkills(List.of(SKILL_NAME));

    String content;
    try (RunContext.Scope ignored = RunContext.open(context)) {
      content = builder().build(session(), profile()).content();
    }

    int systemIdx = content.indexOf("你是日报助手。");
    int focusIdx = content.indexOf("本轮点名的 Skill");
    int taskIdx = content.indexOf("当前任务从下方用户消息开始");
    assertThat(systemIdx).isNotNegative();
    assertThat(focusIdx).isGreaterThan(systemIdx);
    assertThat(taskIdx).isGreaterThan(focusIdx);
    assertThat(content)
        .contains("load_skill_body")
        .contains(SKILL_NAME)
        .contains(SKILL_DESCRIPTION);
  }

  @Test
  @DisplayName("预算路径：注入段同样出现，且计入系统指令必需段")
  void buildWithBudget_injectsSkillFocus() throws IOException {
    bind(SKILL_NAME, SKILL_DESCRIPTION);
    RunContext context = runContext();
    context.selectedSkills(List.of(SKILL_NAME));

    PromptBuildResult result;
    try (RunContext.Scope ignored = RunContext.open(context)) {
      result = builder().buildWithBudget(session(), profile());
    }

    assertThat(result.request().content()).contains("本轮点名的 Skill").contains(SKILL_NAME);
    // 结构化消息的 system 段也要带上（Provider 优先发结构化消息）。
    assertThat(result.request().messages().get(0).content()).contains("本轮点名的 Skill");
    int withFocus = result.breakdown().systemPromptTokens();
    assertThat(withFocus).isGreaterThan(0);
  }

  @Test
  @DisplayName("注入段不进会话历史（sessions.messages_json 原文不动）")
  void injection_doesNotTouchSessionHistory() throws IOException {
    bind(SKILL_NAME, SKILL_DESCRIPTION);
    RunContext context = runContext();
    context.selectedSkills(List.of(SKILL_NAME));
    Session session = session();
    int beforeCount = session.messages().size();
    String beforeFirst = session.messages().get(0).content();

    try (RunContext.Scope ignored = RunContext.open(context)) {
      builder().build(session, profile());
      builder().buildWithBudget(session, profile());
    }

    assertThat(session.messages()).hasSize(beforeCount);
    assertThat(session.messages().get(0).content()).isEqualTo(beforeFirst);
    assertThat(session.messages())
        .noneSatisfy(
            message ->
                assertThat(message.content() == null ? "" : message.content())
                    .contains("本轮点名的 Skill"));
  }

  @Test
  @DisplayName("窗口过小时注入段随系统指令一起触发预算快速失败（不静默丢弃）")
  void oversizedFocus_failsFastInsteadOfBeingDropped() throws IOException {
    bind(SKILL_NAME, SKILL_DESCRIPTION);
    RunContext context = runContext();
    context.selectedSkills(List.of(SKILL_NAME));

    ContextBudgetPolicy tiny =
        new ContextBudgetPolicy(
            300,
            200,
            0.8,
            1.0,
            1.0,
            64,
            0.4,
            400,
            200,
            java.time.Duration.ofMinutes(10),
            true,
            0.7,
            4,
            2,
            512,
            null);
    PromptBuilder builder = builder();
    try (RunContext.Scope ignored = RunContext.open(context)) {
      org.assertj.core.api.Assertions.assertThatThrownBy(
              () -> builder.buildWithBudget(session(), profile(), tiny))
          .isInstanceOf(BudgetExceededException.class);
    }
  }
}
