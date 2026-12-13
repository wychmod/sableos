package com.sableos.boot;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.cli.SableOsRuntime;
import com.sableos.core.profile.Profile;
import com.sableos.core.profile.ProfileContext;
import com.sableos.core.profile.ProfileRegistry;
import com.sableos.core.run.RunContext;
import com.sableos.core.run.RunMode;
import com.sableos.core.tool.ToolExecutor;
import com.sableos.core.trace.TraceContext;
import com.sableos.storage.ToolInvocation;
import com.sableos.storage.ToolInvocationRepository;
import com.sableos.tool.ToolRegistry;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * 050：整机装配下的「按 Skill 绑定读取包内参考资料」验收。
 *
 * <p>用真实 {@link ToolRegistry}（生产 {@code ToolConfiguration} 装配）+ 真实 {@link ToolExecutor}（021 授权 +
 * 048 审计最小化 + 真 SQLite）证明三件事：
 *
 * <ol>
 *   <li>已绑定 Agent 走工具读到包内文档，返回内容带来源行；<b>未绑定 Agent 请求同一文档被拒</b>；
 *   <li>包外路径（{@code ..} / 绝对路径）在工具层同样被拒，且拒绝<b>零文件读取</b>（目标本就不存在）；
 *   <li>每一次工具调用都落 {@code tool_invocations}，参数按 048 白名单最小化后仍保留 {@code skillName} 与 {@code
 *       path}（审计可对账「读了哪个 Skill 的哪个资源」）。
 * </ol>
 *
 * <p>不打 {@code @Tag("integration")}：不需要外部 key，随默认构建执行。
 */
@SpringBootTest(classes = SableOsRuntime.class)
class SkillResourceReadIT {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final Path WORKSPACE = tempDir("sableos-050-ws-");
  private static final String SKILL = "debug-guide";
  private static final String RESOURCE = "references/debugging.md";
  private static final String BODY = "# 排障清单\n1. 先看日志\n2. 再看指标\n";

  static {
    try {
      Path skillsRoot = Files.createDirectories(WORKSPACE.resolve("skills").resolve(SKILL));
      Files.writeString(
          skillsRoot.resolve("SKILL.md"),
          "---\nname: debug-guide\ndescription: 排障参考\n---\n\n# 主说明\n参考 references/debugging.md。",
          StandardCharsets.UTF_8);
      Files.createDirectories(skillsRoot.resolve("references"));
      Files.writeString(
          skillsRoot.resolve("references").resolve("debugging.md"), BODY, StandardCharsets.UTF_8);

      // bound-agent：通过受控相对软链接绑定 debug-guide
      Path boundDir = Files.createDirectories(WORKSPACE.resolve("agents").resolve("bound-agent"));
      writeAgentDefinition(boundDir, "bound-agent");
      Path boundSkills = Files.createDirectories(boundDir.resolve("skills"));
      Files.createSymbolicLink(boundSkills.resolve(SKILL), skillsRoot);

      // other-agent：目录存在但不绑定该 Skill
      Path otherDir = Files.createDirectories(WORKSPACE.resolve("agents").resolve("other-agent"));
      writeAgentDefinition(otherDir, "other-agent");
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  @DynamicPropertySource
  static void properties(DynamicPropertyRegistry registry) {
    registry.add("workspace.root", WORKSPACE::toString);
    registry.add("sableos.providers[0].name", () -> "mock");
    registry.add("sableos.providers[0].type", () -> "mock");
  }

  @Autowired private ToolExecutor toolExecutor;
  @Autowired private ToolRegistry toolRegistry;
  @Autowired private ProfileRegistry profileRegistry;
  @Autowired private ToolInvocationRepository toolInvocations;

  @Test
  @DisplayName("已绑定 Agent 读到包内文档：结果带来源行，且不是绝对路径")
  void boundAgent_readsResourceThroughTool() throws Exception {
    String arguments = MAPPER.writeValueAsString(args(SKILL, RESOURCE));
    String result = executeAs("bound-agent", "bound-agent", "c-050-read", arguments);

    assertThat(result).contains("[skill=debug-guide").contains("path=" + RESOURCE);
    assertThat(result).contains("1. 先看日志");
    assertThat(result).as("不回显真实绝对目录").doesNotContain(WORKSPACE.toString());
  }

  @Test
  @DisplayName("未绑定 Agent 请求同一文档：拒绝，消息点名 Skill，且结果不含正文")
  void unboundAgent_isRejected() throws Exception {
    String arguments = MAPPER.writeValueAsString(args(SKILL, RESOURCE));
    String result = executeAs("other-agent", "other-agent", "c-050-unbound", arguments);

    assertThat(result).contains("未绑定该 Skill").contains(SKILL);
    assertThat(result).doesNotContain("1. 先看日志");
  }

  @Test
  @DisplayName("包外路径：已绑定 Agent 用 .. 也被拒，且零读取（目标根本不存在）")
  void traversalIsRejectedOnBoundAgent() throws Exception {
    String arguments = MAPPER.writeValueAsString(args(SKILL, "../../AGENT.md"));
    String result = executeAs("bound-agent", "bound-agent", "c-050-traversal", arguments);

    assertThat(result).contains("Skill 包内资源读取被拒").contains("PATH_TRAVERSAL");
    assertThat(result).doesNotContain("你是");
  }

  @Test
  @DisplayName("绝对路径：已绑定 Agent 也被拒")
  void absolutePathIsRejectedOnBoundAgent() throws Exception {
    String arguments =
        MAPPER.writeValueAsString(
            args(SKILL, WORKSPACE.resolve("skills").resolve(SKILL).resolve("SKILL.md").toString()));
    String result = executeAs("bound-agent", "bound-agent", "c-050-absolute", arguments);

    assertThat(result).contains("Skill 包内资源读取被拒").contains("PATH_ABSOLUTE");
  }

  @Test
  @DisplayName("审计：每次调用落 tool_invocations，最小化后仍保留 skillName 与 path，operation=load-skill-resource")
  void invocationIsAuditedWithPathKept() throws Exception {
    String arguments = MAPPER.writeValueAsString(args(SKILL, RESOURCE));
    executeAs("bound-agent", "bound-agent", "c-050-audit", arguments);

    ToolInvocation row = latestOf("run-050-integration", "c-050-audit");
    assertThat(row.getToolName()).isEqualTo("load_skill_resource");
    assertThat(row.isSuccess()).isTrue();

    JsonNode minimized = MAPPER.readTree(row.getInputJson());
    assertThat(minimized.path("minimized").asBoolean()).isTrue();
    assertThat(minimized.path("operation").asText()).isEqualTo("load-skill-resource");
    assertThat(minimized.path("skillName").asText()).isEqualTo(SKILL);
    assertThat(minimized.path("path").asText()).isEqualTo(RESOURCE);
    assertThat(minimized.path("paramsHash").asText()).isNotBlank();
  }

  @Test
  @DisplayName("拒绝路径同样落审计（DENIED 或失败结果），且不含资源正文")
  void rejectionIsAlsoAudited() throws Exception {
    String arguments = MAPPER.writeValueAsString(args(SKILL, "../../AGENT.md"));
    executeAs("bound-agent", "bound-agent", "c-050-audit-reject", arguments);

    ToolInvocation row = latestOf("run-050-integration", "c-050-audit-reject");
    assertThat(row.isSuccess()).isFalse();
    assertThat(row.getResultJson() == null ? "" : row.getResultJson()).doesNotContain("你是");
  }

  // ---------------------------------------------------------------- 内部：真实执行

  /**
   * 用真实 {@link ToolExecutor} 执行一次工具调用，返回失败信息或成功内容。
   *
   * <p>Agent 上下文必须按 Profile 名显式设置：工具从 {@link ProfileContext} 取当前 Agent 名，这是生产 {@code ReActLoop}
   * 的同一条路径（30 节 per-agent 上下文）。
   */
  private String executeAs(
      String agentName, String sessionIdTail, String toolCallId, String arguments) {
    Profile profile = registerIfAbsent(agentName);
    Profile previous = ProfileContext.replace(profile);
    try (RunContext.Scope run =
            RunContext.open(runContext("run-050-integration", "sess-" + sessionIdTail));
        TraceContext.Scope trace = TraceContext.openRoot(TraceContext.CHANNEL_WEB)) {
      var result =
          toolExecutor.execute(
              "sess-" + sessionIdTail,
              new com.sableos.core.provider.ToolCallRequest(
                  toolCallId, "load_skill_resource", arguments));
      return result.success()
          ? String.valueOf(result.content())
          : String.valueOf(result.errorMessage());
    } finally {
      // 与生产同口径：执行完恢复进入前的 Agent 上下文，避免线程复用串台。
      ProfileContext.restore(previous);
    }
  }

  private Profile registerIfAbsent(String agentName) {
    Profile existing = profileRegistry.get(agentName);
    if (existing != null) {
      return existing;
    }
    Profile profile =
        new Profile(
            agentName,
            null,
            null,
            new Profile.ProviderRef("mock", "mock-model", null),
            List.of("load_skill_resource", "load_skill_body"),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            new Profile.Settings(4, 4));
    profileRegistry.register(profile);
    return profile;
  }

  private static RunContext runContext(String runId, String sessionId) {
    return new RunContext(runId, null, sessionId, "web", RunMode.NORMAL, null, null, null);
  }

  private ToolInvocation latestOf(String runId, String toolCallId) {
    List<ToolInvocation> rows = toolInvocations.findByRunIdAndToolCallId(runId, toolCallId);
    assertThat(rows).as("按 runId=%s toolCallId=%s 应查到审计行", runId, toolCallId).isNotEmpty();
    return rows.get(rows.size() - 1);
  }

  private static java.util.Map<String, String> args(String skillName, String path) {
    return java.util.Map.of("skillName", skillName, "path", path);
  }

  // ---------------------------------------------------------------- 夹具

  private static void writeAgentDefinition(Path agentDir, String name) {
    try {
      Files.writeString(
          agentDir.resolve("AGENT.md"),
          """
          ---
          name: %s
          description: 050
          provider:
            name: mock
            model: mock-model
          tools:
            - load_skill_body
            - load_skill_resource
          settings:
            max_iterations: 4
          ---
          你是 %s。
          """
              .formatted(name, name),
          StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static Path tempDir(String prefix) {
    try {
      Path path = Files.createTempDirectory(prefix);
      path.toFile().deleteOnExit();
      return path;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
