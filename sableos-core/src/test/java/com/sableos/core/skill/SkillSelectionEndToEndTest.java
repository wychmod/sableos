package com.sableos.core.skill;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.core.agent.AgentService;
import com.sableos.core.context.ContextLoader;
import com.sableos.core.profile.Profile;
import com.sableos.core.profile.ProfileRegistry;
import com.sableos.core.prompt.PromptBuilder;
import com.sableos.core.provider.ProviderRequest;
import com.sableos.core.provider.ProviderResponse;
import com.sableos.core.provider.ProviderService;
import com.sableos.core.provider.ToolCallRequest;
import com.sableos.core.react.ReActLoop;
import com.sableos.core.run.CancellationToken;
import com.sableos.core.run.RunContext;
import com.sableos.core.run.RunMode;
import com.sableos.core.session.Session;
import com.sableos.core.session.SessionStore;
import com.sableos.core.tool.SableTool;
import com.sableos.core.tool.ToolCatalog;
import com.sableos.core.tool.ToolExecutor;
import com.sableos.core.tool.ToolResult;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 051 端到端（无 key）：真实 `ContextLoader` + `PromptBuilder` + `ReActLoop` + 脚本化 Provider。
 *
 * <p>证明三件事：已绑定 Skill 被点名时，模型实际收到的请求正文含阅读要求；模型按该要求调用 `load_skill_body` 能读到正文；下一轮不点名时提示恢复原样（SC-001 /
 * SC-003）。
 */
class SkillSelectionEndToEndTest {

  private static final String AGENT = "daily-reconcile";
  private static final String SKILL = "report-format";
  private static final String DESCRIPTION = "对账差异报告的分级规则";
  private static final String BODY = "P0 立即升级，P1 当班处理。";

  @TempDir Path root;

  private Path agentsDir;
  private Path skillsRoot;
  private Path agentDir;
  private ContextLoader loader;
  private SkillTool skillTool;

  @BeforeEach
  void setUp() throws IOException {
    agentsDir = root.resolve("agents");
    skillsRoot = root.resolve("skills");
    agentDir = Files.createDirectories(agentsDir.resolve(AGENT));
    Files.createDirectories(skillsRoot);
    Files.writeString(
        agentDir.resolve("AGENT.md"),
        "---\nname: " + AGENT + "\n---\n\n你是日报助手。\n",
        StandardCharsets.UTF_8);

    Path dir = Files.createDirectories(skillsRoot.resolve(SKILL));
    Files.writeString(
        dir.resolve("SKILL.md"),
        "---\nname: " + SKILL + "\ndescription: " + DESCRIPTION + "\n---\n\n" + BODY + "\n",
        StandardCharsets.UTF_8);
    Path link = agentDir.resolve("skills").resolve(SKILL);
    Files.createDirectories(link.getParent());
    try {
      Files.createSymbolicLink(link, dir);
    } catch (UnsupportedOperationException | IOException e) {
      assumeTrue(false, "当前文件系统不支持创建符号链接");
    }

    loader = new ContextLoader(agentsDir, root, skillsRoot);
    skillTool = new SkillTool(loader);
  }

  private static Profile profile() {
    return new Profile(
        AGENT,
        "日报 Agent",
        new Profile.Identity(AGENT, "你是日报助手。"),
        new Profile.ProviderRef("mock", "mock-model", null),
        List.of("load_skill_body"),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        new Profile.Settings(4, 20));
  }

  /** 与 028 的 SkillTools 同语义的极简替身：名字、入参、绑定强校验都一致。 */
  private static final class SkillTool implements SableTool {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private final ContextLoader loader;

    private SkillTool(ContextLoader loader) {
      this.loader = loader;
    }

    @Override
    public String getName() {
      return "load_skill_body";
    }

    @Override
    public String getDescription() {
      return "按名称读取当前 Agent 已绑定 Skill 的完整说明正文";
    }

    @Override
    public String getInputSchema() {
      return "{\"type\":\"object\",\"properties\":{\"skillName\":{\"type\":\"string\"}},"
          + "\"required\":[\"skillName\"]}";
    }

    @Override
    public ToolResult execute(JsonNode input) {
      try {
        BoundSkillContent content =
            loader.readBoundSkillBody(AGENT, input.path("skillName").asText());
        String rendered = content.description() == null ? "" : content.description() + "\n\n";
        return ToolResult.success((rendered + content.bodyMarkdown()).strip());
      } catch (SkillNotBoundException unbound) {
        return ToolResult.failure(unbound.getMessage(), false);
      }
    }
  }

  private static final class ToolCatalogImpl implements ToolCatalog {

    private final SableTool tool;

    private ToolCatalogImpl(SableTool tool) {
      this.tool = tool;
    }

    @Override
    public List<SableTool> toolsFor(Profile profile) {
      return List.of(tool);
    }

    @Override
    public SableTool find(String name) {
      return tool.getName().equals(name) ? tool : null;
    }
  }

  /** 记录每次请求正文；第一轮按要求调用 load_skill_body，之后给最终答复。 */
  private static final class RecordingProvider implements ProviderService {

    private final List<String> prompts = new ArrayList<>();
    private final boolean callSkillFirst;
    private int calls;

    private RecordingProvider(boolean callSkillFirst) {
      this.callSkillFirst = callSkillFirst;
    }

    @Override
    public ProviderResponse chat(String sessionId, Profile profile, ProviderRequest request) {
      prompts.add(request.content() == null ? "" : request.content());
      calls++;
      if (callSkillFirst && calls == 1) {
        return new ProviderResponse(
            null,
            List.of(
                new ToolCallRequest(
                    "call-1", "load_skill_body", "{\"skillName\":\"" + SKILL + "\"}")),
            null);
      }
      return new ProviderResponse("完成", List.of(), null);
    }
  }

  /** 审计只写替身：本用例不验证审计内容。 */
  private static final class NoopToolAuditor
      implements com.sableos.core.tool.ToolInvocationAuditor {
    @Override
    public void record(
        String sessionId,
        String toolName,
        String inputJson,
        String resultJson,
        boolean success,
        String errorMessage,
        long durationMs) {
      // 不落任何地方。
    }
  }

  /** 只写实现：本用例不验证持久化。 */
  private static final class NoopSessionStore implements SessionStore {
    @Override
    public void save(Session session) {
      // 无持久化。
    }
  }

  private ReActLoop loop(ProviderService provider) {
    ToolCatalogImpl catalog = new ToolCatalogImpl(skillTool);
    PromptBuilder promptBuilder = new PromptBuilder(loader, catalog, null);
    ToolExecutor toolExecutor = new ToolExecutor(catalog, new NoopToolAuditor());
    return new ReActLoop(provider, promptBuilder, toolExecutor);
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

  private static Session session() {
    return new Session("s-1", AGENT, "cli", "u-1");
  }

  @Test
  @DisplayName("点名已绑定 Skill：模型收到的请求含阅读要求，且能真的读到正文")
  void selectedSkill_isReadByModel() {
    RecordingProvider provider = new RecordingProvider(true);
    ProfileRegistry registry = new ProfileRegistry();
    registry.register(profile());
    AgentService agentService = new AgentService(registry, loop(provider), new NoopSessionStore());
    Session session = session();

    String reply;
    RunContext context = runContext();
    context.selectedSkills(List.of(SKILL));
    try (RunContext.Scope ignored = RunContext.open(context)) {
      reply = agentService.process(session, "帮我看今天的对账差异");
    }

    assertThat(reply).isEqualTo("完成");
    assertThat(provider.prompts).hasSize(2);
    assertThat(provider.prompts.get(0))
        .contains("本轮点名的 Skill")
        .contains("load_skill_body")
        .contains(SKILL)
        .contains(DESCRIPTION);
    // 工具结果回填后，第二轮请求里能看到 Skill 正文（证明模型真的读到了）。
    assertThat(provider.prompts.get(1)).contains(BODY);
    // 注入段不进会话历史。
    assertThat(session.messages())
        .noneSatisfy(
            message ->
                assertThat(message.content() == null ? "" : message.content())
                    .contains("本轮点名的 Skill"));
  }

  @Test
  @DisplayName("同一个 Agent 的下一轮不点名：提示回到原样（不回显注入段）")
  void nextRunWithoutSelectionHasNoInjection() {
    RecordingProvider provider = new RecordingProvider(false);
    ProfileRegistry registry = new ProfileRegistry();
    registry.register(profile());
    AgentService agentService = new AgentService(registry, loop(provider), new NoopSessionStore());
    Session session = session();

    RunContext first = runContext();
    first.selectedSkills(List.of(SKILL));
    try (RunContext.Scope ignored = RunContext.open(first)) {
      agentService.process(session, "第一轮：按点名做");
    }

    RunContext second = runContext();
    try (RunContext.Scope ignored = RunContext.open(second)) {
      agentService.process(session, "第二轮：普通提问");
    }

    assertThat(provider.prompts).hasSize(2);
    assertThat(provider.prompts.get(0)).contains("本轮点名的 Skill");
    assertThat(provider.prompts.get(1)).doesNotContain("本轮点名的 Skill");
  }

  @Test
  @DisplayName("未点名时提示与 051 之前一致：不含注入段")
  void withoutSelectionPromptIsUnchanged() {
    RecordingProvider provider = new RecordingProvider(false);
    ProfileRegistry registry = new ProfileRegistry();
    registry.register(profile());
    AgentService agentService = new AgentService(registry, loop(provider), new NoopSessionStore());

    try (RunContext.Scope ignored = RunContext.open(runContext())) {
      agentService.process(session(), "普通提问");
    }

    assertThat(provider.prompts)
        .singleElement()
        .satisfies(prompt -> assertThat(prompt).doesNotContain("本轮点名的 Skill").contains("你是日报助手。"));
  }
}
