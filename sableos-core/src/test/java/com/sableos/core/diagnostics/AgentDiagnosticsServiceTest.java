package com.sableos.core.diagnostics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.sableos.core.agent.AgentLoader;
import com.sableos.core.agent.AgentStore;
import com.sableos.core.context.ContextLoader;
import com.sableos.core.mcp.CredentialStatus;
import com.sableos.core.mcp.McpServerDefinition;
import com.sableos.core.mcp.McpServerRegistry;
import com.sableos.core.mcp.McpServerSource;
import com.sableos.core.mcp.McpServerStatus;
import com.sableos.core.mcp.McpStatusSnapshot;
import com.sableos.core.mcp.McpTransportType;
import com.sableos.core.profile.Profile;
import com.sableos.core.profile.ProfileRegistry;
import com.sableos.core.provider.ModelCapability;
import com.sableos.core.provider.ModelCapabilityRegistry;
import com.sableos.core.security.DefaultAccessAuthorizer;
import com.sableos.core.security.ForbiddenException;
import com.sableos.core.security.Principal;
import com.sableos.core.security.PrincipalType;
import com.sableos.core.security.SensitiveDataSanitizer;
import com.sableos.core.security.UnauthenticatedException;
import com.sableos.core.tool.EffectiveToolScope;
import com.sableos.core.tool.SableTool;
import com.sableos.core.tool.ToolAuthorizationDecision;
import com.sableos.core.tool.ToolAuthorizationService;
import com.sableos.core.tool.ToolCatalog;
import com.sableos.core.tool.ToolDenialReason;
import com.sableos.core.tool.ToolGrant;
import com.sableos.core.tool.ToolResult;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 031：诊断聚合的只读边界、配置对照、工具 / Skill / MCP 状态与并发换代。 */
class AgentDiagnosticsServiceTest {

  private static final Instant NOW = Instant.parse("2026-12-03T01:00:00Z");
  private static final Principal ADMIN =
      new Principal("admin-1", PrincipalType.ADMIN, Set.of("ADMIN"), Set.of());
  private static final String AGENT_A = "daily-a";
  private static final String AGENT_B = "daily-b";

  @TempDir Path workspace;

  private Path agentsDir;
  private Path skillsRoot;
  private AgentLoader loader;
  private ProfileRegistry registry;
  private AgentStore agentStore;
  private ContextLoader contextLoader;
  private ProviderDiagnosticsSource providerSource;
  private StubCapabilityRegistry capabilities;
  private StubToolCatalog catalog;
  private ToolAuthorizationService toolAuthorization;
  private StubMcpRegistry mcp;
  private SensitiveDataSanitizer sanitizer;
  private Clock clock;
  private AgentDiagnosticsService service;

  @BeforeEach
  void setUp() throws IOException {
    agentsDir = workspace.resolve("agents");
    skillsRoot = workspace.resolve("skills");
    Files.createDirectories(agentsDir);
    Files.createDirectories(skillsRoot);
    agentStore = new AgentStore(workspace);
    contextLoader = new ContextLoader(agentsDir, workspace, skillsRoot);
    loader = new AgentLoader(agentsDir, Set.of("fixture"), Set.of());
    providerSource =
        providerName ->
            switch (providerName) {
              case "fixture" ->
                  Optional.of(new ProviderMetadata("mock", true, CredentialStatus.NOT_REQUIRED));
              case "broken" ->
                  Optional.of(new ProviderMetadata("openai", false, CredentialStatus.MISSING));
              default -> Optional.empty();
            };
    capabilities = new StubCapabilityRegistry();
    catalog = new StubToolCatalog();
    toolAuthorization = new ToolAuthorizationService.ToolAuthorizationServiceImpl(catalog);
    mcp = new StubMcpRegistry();
    sanitizer = new SensitiveDataSanitizer(List.of("sk-test-secret-123456"));
    clock = Clock.fixed(NOW, ZoneOffset.UTC);

    writeAgent(AGENT_A, "report-a", List.of("list_metrics", "mcp_metric_tool"), List.of("metrics"));
    writeAgent(AGENT_B, "report-b", List.of("report_tool"), List.of());
    writePublicSkill("report-format", "report-format", "日报格式");
    bindSkill(AGENT_A, "report-format", "../../../skills/report-format");
    bindSkill(AGENT_A, "broken", "../../../skills/does-not-exist");
    registry = loader.loadAll();
    service = newService(registry);
  }

  @Test
  @DisplayName("两个 Agent 各自报告实际生效的模型、工具与 Skill 来源")
  void reportsTwoAgentsWithOwnEffectiveConfiguration() {
    AgentDiagnosticsReport a = inspect(ADMIN, AGENT_A);
    AgentDiagnosticsReport b = inspect(ADMIN, AGENT_B);

    assertThat(a.observedAt()).isEqualTo(NOW);
    assertThat(a.agentName()).isEqualTo(AGENT_A);
    assertThat(a.profile().name()).isEqualTo(AGENT_A);
    assertThat(a.profile().source()).isEqualTo("workspace:agents/daily-a/AGENT.md");
    assertThat(a.profile().bodySource()).isEqualTo("workspace:agents/daily-a/AGENT.md#body");
    assertThat(a.profile().definitionState()).isEqualTo(DefinitionState.MATCHES_REGISTERED);
    assertThat(a.profile().bodyAvailable()).isTrue();
    assertThat(a.profile().maxIterations()).isEqualTo(7);
    assertThat(a.profile().maxHistoryTurns()).isEqualTo(9);
    assertThat(a.provider().model()).isEqualTo("report-a");
    assertThat(a.provider().configState()).isEqualTo(ProviderConfigState.EFFECTIVE);
    assertThat(a.provider().capabilitySource())
        .isEqualTo(ModelCapability.CapabilitySource.CONSERVATIVE_FALLBACK);
    assertThat(a.provider().dependencyStatus()).isEqualTo(DependencyStatus.UNCHECKED);

    Map<String, ToolState> statesA = toolStates(a);
    assertThat(statesA).containsEntry("list_metrics", ToolState.EAGER);
    assertThat(statesA).containsEntry("mcp_metric_tool", ToolState.EAGER);

    Map<String, SkillView> skillsA =
        a.skills().stream().collect(java.util.stream.Collectors.toMap(SkillView::name, s -> s));
    assertThat(skillsA.get("report-format").state()).isEqualTo(SkillState.EFFECTIVE);
    assertThat(skillsA.get("report-format").source())
        .isEqualTo("workspace:agents/daily-a/skills/report-format");
    assertThat(skillsA.get("broken").state()).isEqualTo(SkillState.MISSING);
    assertThat(skillsA.get("broken").issueCode()).isEqualTo(ContextLoader.ISSUE_BROKEN_LINK);
    assertThat(skillsA.get("broken").summary()).isEqualTo("绑定目标缺失");

    assertThat(b.provider().model()).isEqualTo("report-b");
    assertThat(toolStates(b)).containsKey("report_tool");
    assertThat(a.tools()).isNotEqualTo(b.tools());
  }

  @Test
  @DisplayName("磁盘定义可解析但未重新登记 → PENDING_RELOAD；不可解析 → INVALID")
  void reportsPendingReloadAndInvalidDefinitions() throws IOException {
    Path agentDir = agentsDir.resolve(AGENT_A);
    Path definition = agentDir.resolve("AGENT.md");

    Files.writeString(
        definition, agentMarkdown(AGENT_A, "report-a-v2", List.of("list_metrics"), List.of()));
    AgentDiagnosticsReport pending = inspect(ADMIN, AGENT_A);
    assertThat(pending.profile().definitionState()).isEqualTo(DefinitionState.PENDING_RELOAD);
    assertThat(pending.provider().model()).isEqualTo("report-a");

    registry.register(loader.deriveProfile(agentDir));
    AgentDiagnosticsReport reloaded = inspect(ADMIN, AGENT_A);
    assertThat(reloaded.profile().definitionState()).isEqualTo(DefinitionState.MATCHES_REGISTERED);
    assertThat(reloaded.provider().model()).isEqualTo("report-a-v2");

    Files.writeString(definition, "---\nname: daily-a\nprovider: [\n---\n坏定义\n");
    AgentDiagnosticsReport invalid = inspect(ADMIN, AGENT_A);
    assertThat(invalid.profile().definitionState()).isEqualTo(DefinitionState.INVALID);
    assertThat(invalid.provider().model()).isEqualTo("report-a-v2");
  }

  @Test
  @DisplayName("工具状态区分常用、延迟、缺失、不可用与被拒")
  void reportsToolStates() throws IOException {
    Path agentDir =
        writeAgent(
            "tool-agent",
            "report-a",
            List.of("eager_tool", "missing_tool", "unavailable_tool"),
            List.of(),
            List.of("deferred_tool"));
    registry.register(loader.deriveProfile(agentDir));
    mcp.owners.put("eager_tool", "metrics");

    AgentDiagnosticsReport report = inspect(ADMIN, "tool-agent");
    Map<String, ToolState> states = toolStates(report);
    assertThat(states).containsEntry("eager_tool", ToolState.EAGER);
    assertThat(states).containsEntry("deferred_tool", ToolState.DEFERRED);
    assertThat(states).containsEntry("missing_tool", ToolState.MISSING);
    assertThat(states).containsEntry("unavailable_tool", ToolState.UNAVAILABLE);
    assertThat(report.tools())
        .filteredOn(view -> "eager_tool".equals(view.name()))
        .extracting(ToolView::ownerServer)
        .containsExactly("metrics");

    AgentDiagnosticsService denying =
        new AgentDiagnosticsService(
            new DefaultAccessAuthorizer(false),
            registry,
            agentStore,
            loader,
            contextLoader,
            providerSource,
            capabilities,
            catalog,
            new DenyingAuthorizationService(),
            mcp,
            sanitizer,
            clock);
    AgentDiagnosticsReport denied = denying.inspect(ADMIN, "tool-agent").orElseThrow();
    assertThat(toolStates(denied)).containsEntry("eager_tool", ToolState.DENIED);
  }

  @Test
  @DisplayName("MCP 状态映射四态、工具归属并集与 5 分钟 stale")
  void reportsMcpStatesAndStaleness() throws IOException {
    Path agentDir =
        writeAgent(
            "mcp-agent",
            "report-a",
            List.of("remote_tool"),
            List.of(
                "available",
                "unreachable",
                "unchecked",
                "disabled",
                "missing-config",
                "unknown-status"));
    registry.register(loader.deriveProfile(agentDir));
    mcp.owners.put("remote_tool", "remote-only");

    mcp.statuses.put(
        "available",
        snapshot(
            "available",
            McpTransportType.STDIO,
            true,
            McpServerStatus.AVAILABLE,
            2,
            NOW.minus(Duration.ofMinutes(1)),
            3));
    mcp.statuses.put(
        "unreachable",
        snapshot(
            "unreachable",
            McpTransportType.STREAMABLE_HTTP,
            true,
            McpServerStatus.UNREACHABLE,
            0,
            NOW.minus(Duration.ofMinutes(10)),
            4));
    mcp.statuses.put(
        "unchecked",
        snapshot(
            "unchecked",
            McpTransportType.STDIO,
            true,
            McpServerStatus.UNCHECKED,
            0,
            NOW.minus(Duration.ofMinutes(1)),
            5));
    mcp.statuses.put(
        "disabled",
        snapshot(
            "disabled",
            McpTransportType.STDIO,
            false,
            McpServerStatus.UNCHECKED,
            0,
            NOW.minus(Duration.ofMinutes(1)),
            6));
    mcp.statuses.put(
        "remote-only",
        snapshot(
            "remote-only",
            McpTransportType.STDIO,
            true,
            McpServerStatus.AVAILABLE,
            1,
            NOW.minus(Duration.ofMinutes(1)),
            7));
    mcp.definitions.put(
        "unknown-status", definition("unknown-status", McpTransportType.STDIO, true));
    mcp.definitions.put("disabled", definition("disabled", McpTransportType.STDIO, false));
    mcp.definitions.put("unrelated", definition("unrelated", McpTransportType.STDIO, true));

    AgentDiagnosticsReport report = inspect(ADMIN, "mcp-agent");
    Map<String, McpView> views =
        report.mcpServers().stream()
            .collect(java.util.stream.Collectors.toMap(McpView::name, v -> v));

    assertThat(views).doesNotContainKey("unrelated");
    assertThat(views).containsKey("remote-only");

    McpView available = views.get("available");
    assertThat(available.status()).isEqualTo(DependencyStatus.AVAILABLE);
    assertThat(available.loadedToolCount()).isEqualTo(2);
    assertThat(available.configVersion()).isEqualTo(3L);
    assertThat(available.lastCheckedAt()).isEqualTo(NOW.minus(Duration.ofMinutes(1)));
    assertThat(available.stale()).isFalse();
    assertThat(available.issueCode()).isNull();

    McpView unreachable = views.get("unreachable");
    assertThat(unreachable.status()).isEqualTo(DependencyStatus.UNREACHABLE);
    assertThat(unreachable.stale()).isTrue();
    assertThat(unreachable.loadedToolCount()).isZero();
    assertThat(unreachable.issueCode()).isEqualTo("MCP_UNREACHABLE");
    assertThat(unreachable.summary()).isEqualTo("MCP 服务不可达");

    assertThat(views.get("unchecked").status()).isEqualTo(DependencyStatus.UNCHECKED);
    assertThat(views.get("unchecked").stale()).isFalse();
    assertThat(views.get("unchecked").issueCode()).isNull();

    McpView disabled = views.get("disabled");
    assertThat(disabled.status()).isEqualTo(DependencyStatus.UNCONFIGURED);
    assertThat(disabled.issueCode()).isEqualTo("MCP_DISABLED");

    McpView missing = views.get("missing-config");
    assertThat(missing.status()).isEqualTo(DependencyStatus.UNCONFIGURED);
    assertThat(missing.issueCode()).isEqualTo("MCP_CONFIG_MISSING");
    assertThat(missing.loadedToolCount()).isNull();

    McpView unknown = views.get("unknown-status");
    assertThat(unknown.status()).isEqualTo(DependencyStatus.UNKNOWN);
    assertThat(unknown.issueCode()).isEqualTo("MCP_STATUS_UNAVAILABLE");
    assertThat(unknown.stale()).isNull();
    assertThat(unknown.configVersion()).isNull();

    assertThat(mcp.mutations).isZero();
  }

  @Test
  @DisplayName("诊断先授权后查找：匿名 401、非法名 400、越权 403 与目标是否存在无关")
  void enforcesObjectLevelAuthorizationBeforeTargetLookup() {
    assertThatThrownBy(() -> service.inspect(Principal.ANONYMOUS, AGENT_A))
        .isInstanceOf(UnauthenticatedException.class);
    assertThatThrownBy(() -> service.inspect(ADMIN, "bad name"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(service.inspect(ADMIN, "not-registered")).isEmpty();

    Principal scoped =
        new Principal("scoped", PrincipalType.ADMIN, Set.of("ADMIN"), Set.of(AGENT_B));
    assertThatThrownBy(() -> service.inspect(scoped, AGENT_A))
        .isInstanceOf(ForbiddenException.class);
    assertThatThrownBy(() -> service.inspect(scoped, "not-registered"))
        .isInstanceOf(ForbiddenException.class);
    assertThatThrownBy(
            () ->
                service.inspect(
                    new Principal(
                        "agent-admin-empty", PrincipalType.USER, Set.of("AGENT_ADMIN"), Set.of()),
                    AGENT_A))
        .isInstanceOf(ForbiddenException.class);

    Principal agentAdmin =
        new Principal("agent-admin", PrincipalType.USER, Set.of("AGENT_ADMIN"), Set.of(AGENT_A));
    assertThat(service.inspect(agentAdmin, AGENT_A)).isPresent();
  }

  @Test
  @DisplayName("Profile 引用连续变化时最多重读一次，持续变化抛 409 冲突")
  void rejectsWhenProfileKeepsChanging() {
    Profile first = manualProfile("flap", "m1");
    Profile second = manualProfile("flap", "m2");
    FlappingProfileRegistry flapping = new FlappingProfileRegistry(first, second);
    AgentDiagnosticsService unstable = newService(flapping);

    assertThatThrownBy(() -> unstable.inspect(ADMIN, "flap"))
        .isInstanceOf(DiagnosticsSnapshotConflictException.class);
    assertThat(flapping.calls).isGreaterThanOrEqualTo(3);
  }

  @Test
  @DisplayName("Provider 缺少配置 / 未注册实例 → UNCONFIGURED，已注册 → UNCHECKED")
  void classifiesProviderDependencyStatus() {
    ProfileRegistry local = new ProfileRegistry();
    local.register(profileWithoutProvider("no-provider"));
    local.register(manualProfile("ghost-provider", "ghost", "m"));
    local.register(manualProfile("broken-provider", "broken", "m"));
    AgentDiagnosticsService localService = newService(local);

    ProviderView noProvider = localService.inspect(ADMIN, "no-provider").orElseThrow().provider();
    assertThat(noProvider.configState()).isEqualTo(ProviderConfigState.UNCONFIGURED);
    assertThat(noProvider.dependencyStatus()).isEqualTo(DependencyStatus.UNCONFIGURED);

    ProviderView ghost = localService.inspect(ADMIN, "ghost-provider").orElseThrow().provider();
    assertThat(ghost.configState()).isEqualTo(ProviderConfigState.UNCONFIGURED);
    assertThat(ghost.dependencyStatus()).isEqualTo(DependencyStatus.UNCONFIGURED);

    ProviderView broken = localService.inspect(ADMIN, "broken-provider").orElseThrow().provider();
    assertThat(broken.configState()).isEqualTo(ProviderConfigState.INVALID);
    assertThat(broken.dependencyStatus()).isEqualTo(DependencyStatus.UNCONFIGURED);
  }

  @Test
  @DisplayName("URL / 绝对路径形态的标识整体隐藏，超长标识截断到 160")
  void hidesLocationLikeIdentifiersAndTruncates() throws IOException {
    Path agentDir = writeAgent("secret-agent", "report-a", List.of("weird_tool"), List.of());
    writePublicSkill("url-skill", "https://internal.example/skill?token=SECRET", "x");
    bindSkill("secret-agent", "url-skill", "../../../skills/url-skill");
    String longName = "a".repeat(200);
    writePublicSkill("long-skill", longName, "x");
    bindSkill("secret-agent", "long-skill", "../../../skills/long-skill");
    registry.register(loader.deriveProfile(agentDir));
    mcp.owners.put("weird_tool", "/srv/mcp?api_key=SECRET");

    AgentDiagnosticsReport report = inspect(ADMIN, "secret-agent");

    assertThat(report.skills())
        .extracting(SkillView::name)
        .contains("[HIDDEN]")
        .anyMatch(name -> name != null && name.length() == 160);
    assertThat(report.tools())
        .filteredOn(tool -> "weird_tool".equals(tool.name()))
        .extracting(ToolView::ownerServer)
        .containsExactly("[HIDDEN]");
    assertThat(report.mcpServers()).extracting(McpView::name).containsExactly("[HIDDEN]");
    assertThat(report.toString()).doesNotContain("SECRET").doesNotContain("/srv/");
  }

  @Test
  @DisplayName("Agent 目录是软链接时不读取他人的 Skill 绑定")
  void doesNotExposeSkillsThroughSymlinkedAgentDirectory() throws IOException {
    Files.createSymbolicLink(agentsDir.resolve("alias-agent"), agentsDir.resolve(AGENT_A));
    registry.register(manualProfile("alias-agent", "report-a"));

    AgentDiagnosticsReport report = inspect(ADMIN, "alias-agent");

    assertThat(report.profile().definitionState()).isEqualTo(DefinitionState.INVALID);
    assertThat(report.skills())
        .singleElement()
        .satisfies(
            skill -> {
              assertThat(skill.name()).isNull();
              assertThat(skill.state()).isEqualTo(SkillState.UNKNOWN);
              assertThat(skill.issueCode()).isEqualTo(ContextLoader.ISSUE_BINDING_UNREADABLE);
            });
  }

  @Test
  @DisplayName("只读诊断不执行工具、不写 MCP 状态、不更改登记引用")
  void readsWithoutSideEffects() {
    Profile before = registry.get(AGENT_A);
    AgentDiagnosticsReport first = inspect(ADMIN, AGENT_A);
    AgentDiagnosticsReport second = inspect(ADMIN, AGENT_A);

    assertThat(first).isEqualTo(second);
    assertThat(registry.get(AGENT_A)).isSameAs(before);
    assertThat(catalog.executed).isFalse();
    assertThat(mcp.mutations).isZero();
  }

  // ---------------------------------------------------------------- 夹具

  private AgentDiagnosticsService newService(ProfileRegistry targetRegistry) {
    return new AgentDiagnosticsService(
        new DefaultAccessAuthorizer(false),
        targetRegistry,
        agentStore,
        loader,
        contextLoader,
        providerSource,
        capabilities,
        catalog,
        toolAuthorization,
        mcp,
        sanitizer,
        clock);
  }

  private AgentDiagnosticsReport inspect(Principal principal, String name) {
    return service.inspect(principal, name).orElseThrow();
  }

  private static Map<String, ToolState> toolStates(AgentDiagnosticsReport report) {
    Map<String, ToolState> states = new LinkedHashMap<>();
    for (ToolView view : report.tools()) {
      states.put(view.name(), view.state());
    }
    return states;
  }

  private Path writeAgent(String name, String model, List<String> tools, List<String> mcpServers)
      throws IOException {
    return writeAgent(name, model, tools, mcpServers, List.of());
  }

  private Path writeAgent(
      String name,
      String model,
      List<String> tools,
      List<String> mcpServers,
      List<String> deferredTools)
      throws IOException {
    Path dir = agentsDir.resolve(name);
    Files.createDirectories(dir);
    Files.writeString(
        dir.resolve("AGENT.md"), agentMarkdown(name, model, tools, mcpServers, deferredTools));
    return dir;
  }

  private static String agentMarkdown(
      String name, String model, List<String> tools, List<String> mcpServers) {
    return agentMarkdown(name, model, tools, mcpServers, List.of());
  }

  private static String agentMarkdown(
      String name,
      String model,
      List<String> tools,
      List<String> mcpServers,
      List<String> deferredTools) {
    StringBuilder markdown = new StringBuilder();
    markdown.append("---\n");
    markdown.append("name: ").append(name).append('\n');
    markdown.append("description: 测试\n");
    markdown.append("provider:\n  name: fixture\n  model: ").append(model).append('\n');
    appendList(markdown, "tools", tools);
    appendList(markdown, "mcp_servers", mcpServers);
    if (!deferredTools.isEmpty()) {
      markdown.append("tool_discovery:\n  enabled: true\n  deferred_tools:\n");
      for (String tool : deferredTools) {
        markdown.append("    - ").append(tool).append('\n');
      }
    }
    markdown.append("settings:\n  max_iterations: 7\n  max_history_turns: 9\n");
    markdown.append("---\n");
    markdown.append(name).append(" 正文\n");
    return markdown.toString();
  }

  private static void appendList(StringBuilder markdown, String key, List<String> values) {
    if (values.isEmpty()) {
      markdown.append(key).append(": []\n");
      return;
    }
    markdown.append(key).append(":\n");
    for (String value : values) {
      markdown.append("  - ").append(value).append('\n');
    }
  }

  private void writePublicSkill(String directory, String name, String description)
      throws IOException {
    Path dir = skillsRoot.resolve(directory);
    Files.createDirectories(dir);
    Files.writeString(
        dir.resolve("SKILL.md"),
        "---\nname: " + name + "\ndescription: " + description + "\n---\n正文\n");
  }

  private void bindSkill(String agentName, String binding, String target) throws IOException {
    Path skillsDir = agentsDir.resolve(agentName).resolve("skills");
    Files.createDirectories(skillsDir);
    Path link = skillsDir.resolve(binding);
    if (!Files.exists(link, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
      Files.createSymbolicLink(link, Path.of(target));
    }
  }

  private static Profile manualProfile(String name, String model) {
    return manualProfile(name, "fixture", model);
  }

  private static Profile manualProfile(String name, String providerName, String model) {
    return new Profile(
        name,
        null,
        null,
        new Profile.ProviderRef(providerName, model, null),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        new Profile.Settings(null, null));
  }

  private static Profile profileWithoutProvider(String name) {
    return new Profile(
        name,
        null,
        null,
        null,
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        new Profile.Settings(null, null));
  }

  private static McpStatusSnapshot snapshot(
      String name,
      McpTransportType transport,
      boolean enabled,
      McpServerStatus status,
      int loadedToolCount,
      Instant checkedAt,
      long version) {
    return new McpStatusSnapshot(
        name,
        transport,
        enabled,
        McpServerSource.YAML_FILE,
        "stdio:fixture",
        CredentialStatus.NOT_REQUIRED,
        null,
        status,
        loadedToolCount,
        List.of(),
        "带有 sk-leak-secret-abcdef 与 https://internal.example/mcp?token=abc 的原始摘要",
        checkedAt,
        version);
  }

  private static McpServerDefinition definition(
      String name, McpTransportType transport, boolean enabled) {
    return new McpServerDefinition(
        name,
        transport,
        enabled,
        "fixture-mcp",
        Map.of(),
        null,
        null,
        "Authorization",
        "Bearer",
        1000,
        1000,
        McpServerSource.YAML_FILE,
        "tester",
        NOW,
        NOW);
  }

  private static final class StubCapabilityRegistry implements ModelCapabilityRegistry {

    @Override
    public ModelCapability resolve(String providerName, String modelName) {
      return new ModelCapability(
          128_000,
          8_192,
          true,
          true,
          false,
          ModelCapability.CapabilitySource.CONSERVATIVE_FALLBACK);
    }

    @Override
    public Optional<ModelCapability> findConfigured(String providerName, String modelName) {
      return Optional.empty();
    }
  }

  /** 注册表桩：常用、延迟与 MCP 工具都可解析；unavailable_tool 恒不可用。 */
  private static final class StubToolCatalog implements ToolCatalog {

    private static final Set<String> KNOWN =
        Set.of(
            "list_metrics",
            "mcp_metric_tool",
            "report_tool",
            "eager_tool",
            "unavailable_tool",
            "deferred_tool",
            "discover_tools",
            "remote_tool");

    private boolean executed;

    @Override
    public List<SableTool> toolsFor(Profile profile) {
      return List.of();
    }

    @Override
    public SableTool find(String name) {
      if (name == null || !KNOWN.contains(name)) {
        return null;
      }
      return new StubTool(name, this);
    }

    @Override
    public boolean isAvailable(String name) {
      return find(name) != null && !"unavailable_tool".equals(name);
    }
  }

  private static final class StubTool implements SableTool {

    private final String name;
    private final StubToolCatalog owner;

    private StubTool(String name, StubToolCatalog owner) {
      this.name = name;
      this.owner = owner;
    }

    @Override
    public String getName() {
      return name;
    }

    @Override
    public String getDescription() {
      return name;
    }

    @Override
    public String getInputSchema() {
      return "{\"type\":\"object\"}";
    }

    @Override
    public ToolResult execute(JsonNode input) {
      owner.executed = true;
      throw new AssertionError("诊断不得执行工具");
    }
  }

  private static final class DenyingAuthorizationService implements ToolAuthorizationService {

    @Override
    public ToolAuthorizationDecision authorizeExecution(
        Profile profile, ToolGrant grant, String toolName) {
      return ToolAuthorizationDecision.deny(ToolDenialReason.PROFILE_NOT_DECLARED, "denied");
    }

    @Override
    public EffectiveToolScope resolveScope(Profile profile, ToolGrant grant) {
      return new EffectiveToolScope(profile.name(), false, Set.of(), Set.of(), Set.of());
    }

    @Override
    public List<SableTool> discoverableTools(Profile profile, ToolGrant grant) {
      return List.of();
    }

    @Override
    public List<SableTool> visibleToolsForPrompt(
        Profile profile,
        ToolGrant grant,
        com.sableos.core.tool.SessionToolDiscoveryState discoveryState,
        String sessionId) {
      return List.of();
    }
  }

  private static final class StubMcpRegistry implements McpServerRegistry {

    private final Map<String, McpStatusSnapshot> statuses = new LinkedHashMap<>();
    private final Map<String, McpServerDefinition> definitions = new LinkedHashMap<>();
    private final Map<String, String> owners = new LinkedHashMap<>();
    private int mutations;

    @Override
    public List<McpStatusSnapshot> listStatuses() {
      return List.copyOf(statuses.values());
    }

    @Override
    public Optional<McpStatusSnapshot> findStatus(String serverName) {
      return Optional.ofNullable(statuses.get(serverName));
    }

    @Override
    public List<McpServerDefinition> listDefinitions() {
      return List.copyOf(definitions.values());
    }

    @Override
    public Optional<McpServerDefinition> findDefinition(String serverName) {
      return Optional.ofNullable(definitions.get(serverName));
    }

    @Override
    public McpStatusSnapshot upsertServer(McpServerDefinition definition, boolean connectNow) {
      mutations++;
      throw new AssertionError("诊断不得写入 MCP 配置");
    }

    @Override
    public McpStatusSnapshot refreshServer(String serverName) {
      mutations++;
      throw new AssertionError("诊断不得重连 MCP");
    }

    @Override
    public List<McpStatusSnapshot> refreshAll() {
      mutations++;
      throw new AssertionError("诊断不得重连 MCP");
    }

    @Override
    public McpStatusSnapshot disconnectServer(String serverName) {
      mutations++;
      throw new AssertionError("诊断不得断开 MCP");
    }

    @Override
    public void removeServer(String serverName) {
      mutations++;
      throw new AssertionError("诊断不得删除 MCP 配置");
    }

    @Override
    public Optional<String> ownerServerOfTool(String toolName) {
      return Optional.ofNullable(owners.get(toolName));
    }
  }

  /** 每次 get 都返回下一条 Profile 引用，用于验证最多重读一次。 */
  private static final class FlappingProfileRegistry extends ProfileRegistry {

    private final List<Profile> sequence;
    private int calls;

    private FlappingProfileRegistry(Profile first, Profile second) {
      this.sequence = List.of(first, second);
    }

    @Override
    public Profile get(String name) {
      Profile profile = sequence.get(calls % sequence.size());
      calls++;
      return profile;
    }
  }
}
