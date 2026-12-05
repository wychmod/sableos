package com.sableos.core.diagnostics;

import com.sableos.core.agent.AgentDefinitionFile;
import com.sableos.core.agent.AgentLoader;
import com.sableos.core.agent.AgentStore;
import com.sableos.core.context.ContextLoader;
import com.sableos.core.mcp.CredentialStatus;
import com.sableos.core.mcp.McpServerDefinition;
import com.sableos.core.mcp.McpServerRegistry;
import com.sableos.core.mcp.McpServerStatus;
import com.sableos.core.mcp.McpStatusSnapshot;
import com.sableos.core.mcp.McpTransportType;
import com.sableos.core.profile.Profile;
import com.sableos.core.profile.ProfileRegistry;
import com.sableos.core.provider.ModelCapability;
import com.sableos.core.provider.ModelCapabilityRegistry;
import com.sableos.core.security.AccessAuthorizer;
import com.sableos.core.security.Principal;
import com.sableos.core.security.SensitiveDataSanitizer;
import com.sableos.core.tool.EffectiveToolScope;
import com.sableos.core.tool.ToolAuthorizationDecision;
import com.sableos.core.tool.ToolAuthorizationService;
import com.sableos.core.tool.ToolCatalog;
import com.sableos.core.tool.ToolGrant;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/**
 * Agent 配置与依赖诊断的只读聚合（031）。
 *
 * <p>读取顺序固定：先认证、再校验 Agent 名、再做对象级授权、最后才读取 Profile 与依赖。因此越权请求在读取任何来源之前就结束， 403 与目标是否存在无关。默认查询零模型调用、零
 * MCP 重连、零工具执行、零审计写入。
 *
 * <p>报告字段全部来自运行时权威来源：Profile 登记表、028 {@code McpServerRegistry} 快照、021 工具授权范围与 020 能力注册表。
 * 原始定义、快照、绝对路径与凭据值都不进入 DTO。
 */
@SuppressFBWarnings(
    value = "EI_EXPOSE_REP2",
    justification =
        "确认误报：协作者均为 Spring 注入的共享单例（授权器 / 注册表 / 存储 / 加载器 / 上下文 / 工具与 MCP 只读端口），"
            + "构造注入共享同一引用正是意图；本类不返回它们，也不暴露其内部集合。"
            + "撤销条件：一旦新增暴露上述字段的 getter 或 public 字段，须重新评估。")
public final class AgentDiagnosticsService {

  private static final int MAX_IDENTIFIER_LENGTH = 160;
  private static final int MAX_ATTEMPTS = 2;
  private static final Duration STALE_THRESHOLD = Duration.ofMinutes(5);
  private static final String HIDDEN_IDENTIFIER = "[HIDDEN]";
  private static final String AGENT_SOURCE_PREFIX = "workspace:agents/";
  private static final String DEFINITION_FILE = "AGENT.md";
  private static final String BODY_SUFFIX = "#body";
  private static final String SKILLS_SEGMENT = "/skills/";
  private static final String URL_SCHEME_SEPARATOR = "://";
  private static final String QUERY_PREFIX = "?";
  private static final String PATH_PREFIX = "/";
  private static final String BACKSLASH_PREFIX = "\\";

  private static final String MCP_UNREACHABLE = "MCP_UNREACHABLE";
  private static final String MCP_CONFIG_MISSING = "MCP_CONFIG_MISSING";
  private static final String MCP_DISABLED = "MCP_DISABLED";
  private static final String MCP_CREDENTIAL_MISSING = "MCP_CREDENTIAL_MISSING";
  private static final String MCP_STATUS_UNAVAILABLE = "MCP_STATUS_UNAVAILABLE";

  private final AccessAuthorizer authorizer;
  private final ProfileRegistry profiles;
  private final AgentStore agentStore;
  private final AgentLoader agentLoader;
  private final ContextLoader contextLoader;
  private final ProviderDiagnosticsSource providerSource;
  private final ModelCapabilityRegistry capabilities;
  private final ToolCatalog toolCatalog;
  private final ToolAuthorizationService toolAuthorization;
  private final McpServerRegistry mcpRegistry;
  private final SensitiveDataSanitizer sanitizer;
  private final Clock clock;

  public AgentDiagnosticsService(
      AccessAuthorizer authorizer,
      ProfileRegistry profiles,
      AgentStore agentStore,
      AgentLoader agentLoader,
      ContextLoader contextLoader,
      ProviderDiagnosticsSource providerSource,
      ModelCapabilityRegistry capabilities,
      ToolCatalog toolCatalog,
      ToolAuthorizationService toolAuthorization,
      McpServerRegistry mcpRegistry,
      SensitiveDataSanitizer sanitizer,
      Clock clock) {
    this.authorizer = authorizer;
    this.profiles = profiles;
    this.agentStore = agentStore;
    this.agentLoader = agentLoader;
    this.contextLoader = contextLoader;
    this.providerSource = providerSource;
    this.capabilities = capabilities;
    this.toolCatalog = toolCatalog;
    this.toolAuthorization = toolAuthorization;
    this.mcpRegistry = mcpRegistry;
    this.sanitizer = sanitizer;
    this.clock = clock;
  }

  /**
   * 读取一个已登记 Agent 的诊断报告。
   *
   * <p>授权先于目标查找：未认证 401、名称非法 400、无对象管理权 403 都与目标是否存在无关。名称合法且授权通过但未登记时返回空，由 web 层映射 404。
   *
   * @param actor 可信主体
   * @param agentName 目标 Agent 名
   * @return 报告；已授权但未登记时为空
   */
  public Optional<AgentDiagnosticsReport> inspect(Principal actor, String agentName) {
    Principal principal = authorizer.requireAuthenticated(actor);
    if (!AgentStore.isValidName(agentName)) {
      throw new IllegalArgumentException("非法的 Agent 名");
    }
    authorizer.requireAgentAdmin(principal, agentName);

    Profile profile = profiles.get(agentName);
    if (profile == null) {
      return Optional.empty();
    }
    for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
      AgentDiagnosticsReport report = assemble(agentName, profile);
      Profile latest = profiles.get(agentName);
      if (latest == null) {
        return Optional.empty();
      }
      if (latest == profile) {
        return Optional.of(report);
      }
      if (attempt == MAX_ATTEMPTS - 1) {
        throw new DiagnosticsSnapshotConflictException("Agent 配置在读取期间持续变化，请重试");
      }
      profile = latest;
    }
    throw new DiagnosticsSnapshotConflictException("Agent 配置在读取期间持续变化，请重试");
  }

  private AgentDiagnosticsReport assemble(String agentName, Profile profile) {
    Instant observedAt = clock.instant();
    DiskInspection disk = inspectDiskDefinition(agentName, profile);
    return new AgentDiagnosticsReport(
        sanitizeIdentifier(agentName),
        observedAt,
        profileView(profile, disk),
        providerView(profile),
        toolViews(profile),
        skillViews(agentName),
        mcpViews(profile, observedAt));
  }

  // ---------------------------------------------------------------- Profile 与磁盘对照

  private ProfileView profileView(Profile profile, DiskInspection disk) {
    String name = sanitizeIdentifier(profile.name());
    Profile.Settings settings = profile.settings();
    int maxIterations =
        settings == null ? Profile.Settings.DEFAULT_MAX_ITERATIONS : settings.maxIterations();
    int maxHistoryTurns =
        settings == null ? Profile.Settings.DEFAULT_MAX_HISTORY_TURNS : settings.maxHistoryTurns();
    return new ProfileView(
        name,
        definitionSource(name),
        disk.state(),
        definitionSource(name) + BODY_SUFFIX,
        disk.bodyAvailable(),
        maxIterations,
        maxHistoryTurns);
  }

  private static String definitionSource(String agentName) {
    return AGENT_SOURCE_PREFIX + agentName + "/" + DEFINITION_FILE;
  }

  /**
   * 对照磁盘主定义与登记 Profile。
   *
   * <p>打开文件前校验真实路径：Agent 目录必须是工作区真实 Agent 根的直接子目录（拒绝跨 Agent 软链接）， 定义文件的真实父目录必须是该 Agent
   * 目录（拒绝定义文件逃逸）。
   */
  private DiskInspection inspectDiskDefinition(String agentName, Profile registered) {
    Path agentDir;
    try {
      agentDir = agentStore.resolveWithin("agents/" + agentName);
    } catch (RuntimeException e) {
      return new DiskInspection(DefinitionState.INVALID, null);
    }
    if (!Files.exists(agentDir, LinkOption.NOFOLLOW_LINKS)) {
      return new DiskInspection(DefinitionState.MISSING, Boolean.FALSE);
    }
    Path realRoot;
    try {
      realRoot = agentStore.agentsDir().toRealPath();
    } catch (IOException e) {
      return new DiskInspection(DefinitionState.UNKNOWN, null);
    }
    Path realDir;
    try {
      realDir = agentDir.toRealPath();
    } catch (IOException e) {
      DefinitionState state =
          Files.isSymbolicLink(agentDir) ? DefinitionState.INVALID : DefinitionState.UNKNOWN;
      return new DiskInspection(state, null);
    }
    Path nameSegment = realDir.getFileName();
    Path parent = realDir.getParent();
    boolean underRoot = realDir.startsWith(realRoot) && !realDir.equals(realRoot);
    boolean directChild = parent != null && parent.equals(realRoot);
    boolean sameAgent = nameSegment != null && agentName.equals(nameSegment.toString());
    if (!underRoot || !directChild || !sameAgent) {
      return new DiskInspection(DefinitionState.INVALID, null);
    }
    Optional<Path> located;
    try {
      located = AgentDefinitionFile.locate(realDir);
    } catch (IOException e) {
      return new DiskInspection(DefinitionState.UNKNOWN, null);
    }
    if (located.isEmpty()) {
      return new DiskInspection(DefinitionState.MISSING, Boolean.FALSE);
    }
    Path realDefinition;
    try {
      realDefinition = located.get().toRealPath();
    } catch (IOException e) {
      return new DiskInspection(DefinitionState.UNKNOWN, null);
    }
    Path definitionParent = realDefinition.getParent();
    if (definitionParent == null || !definitionParent.equals(realDir)) {
      return new DiskInspection(DefinitionState.INVALID, null);
    }
    String markdown;
    try {
      markdown = Files.readString(realDefinition, StandardCharsets.UTF_8);
    } catch (IOException | SecurityException e) {
      return new DiskInspection(DefinitionState.UNKNOWN, null);
    }
    try {
      Profile derived = agentLoader.parse(markdown, agentName);
      DefinitionState state =
          derived.equals(registered)
              ? DefinitionState.MATCHES_REGISTERED
              : DefinitionState.PENDING_RELOAD;
      return new DiskInspection(state, Boolean.TRUE);
    } catch (RuntimeException e) {
      return new DiskInspection(DefinitionState.INVALID, Boolean.TRUE);
    }
  }

  // ---------------------------------------------------------------- Provider

  private ProviderView providerView(Profile profile) {
    Profile.ProviderRef ref = profile.provider();
    if (ref == null) {
      return new ProviderView(
          null,
          null,
          null,
          ProviderConfigState.UNCONFIGURED,
          null,
          DependencyStatus.UNCONFIGURED,
          null);
    }
    String providerName = sanitizeIdentifier(ref.name());
    String model = sanitizeIdentifier(ref.model());
    ProviderMetadata metadata;
    try {
      metadata = providerSource.findConfigured(ref.name()).orElse(null);
    } catch (RuntimeException e) {
      return new ProviderView(
          providerName,
          model,
          null,
          ProviderConfigState.INVALID,
          null,
          DependencyStatus.UNCONFIGURED,
          null);
    }
    if (metadata == null) {
      return new ProviderView(
          providerName,
          model,
          null,
          ProviderConfigState.UNCONFIGURED,
          null,
          DependencyStatus.UNCONFIGURED,
          null);
    }
    String type = sanitizeIdentifier(metadata.type());
    if (!metadata.registered()) {
      return new ProviderView(
          providerName,
          model,
          type,
          ProviderConfigState.INVALID,
          metadata.credentialStatus(),
          DependencyStatus.UNCONFIGURED,
          null);
    }
    ModelCapability.CapabilitySource capabilitySource = null;
    if (ref.name() != null && ref.model() != null) {
      try {
        capabilitySource = capabilities.resolve(ref.name(), ref.model()).source();
      } catch (RuntimeException e) {
        capabilitySource = null;
      }
    }
    return new ProviderView(
        providerName,
        model,
        type,
        ProviderConfigState.EFFECTIVE,
        metadata.credentialStatus(),
        DependencyStatus.UNCHECKED,
        capabilitySource);
  }

  // ---------------------------------------------------------------- 工具

  private List<ToolView> toolViews(Profile profile) {
    ToolGrant grant = ToolGrant.fromProfile(profile);
    EffectiveToolScope scope = toolAuthorization.resolveScope(profile, grant);
    List<ToolView> views = new ArrayList<>();
    for (String toolName : profile.allDeclaredTools()) {
      ToolState state = toolState(profile, grant, scope, toolName);
      views.add(new ToolView(sanitizeIdentifier(toolName), state, ownerServer(toolName)));
    }
    views.sort(
        Comparator.comparing(ToolView::name, Comparator.nullsFirst(Comparator.naturalOrder())));
    return List.copyOf(views);
  }

  private ToolState toolState(
      Profile profile, ToolGrant grant, EffectiveToolScope scope, String toolName) {
    if (scope.eagerExecutableTools().contains(toolName)) {
      return ToolState.EAGER;
    }
    if (scope.deferredExecutableTools().contains(toolName)) {
      return ToolState.DEFERRED;
    }
    ToolAuthorizationDecision decision =
        toolAuthorization.authorizeExecution(profile, grant, toolName);
    if (decision.allowed()) {
      if (toolCatalog.find(toolName) == null) {
        return ToolState.MISSING;
      }
      if (!toolCatalog.isAvailable(toolName)) {
        return ToolState.UNAVAILABLE;
      }
      return ToolState.DENIED;
    }
    if (decision.reason() == null) {
      return ToolState.DENIED;
    }
    return switch (decision.reason()) {
      case UNKNOWN_TOOL -> ToolState.MISSING;
      case TOOL_UNAVAILABLE -> ToolState.UNAVAILABLE;
      default -> ToolState.DENIED;
    };
  }

  private String ownerServer(String toolName) {
    try {
      return mcpRegistry.ownerServerOfTool(toolName).map(this::sanitizeIdentifier).orElse(null);
    } catch (RuntimeException e) {
      return null;
    }
  }

  // ---------------------------------------------------------------- Skill

  private List<SkillView> skillViews(String agentName) {
    List<ContextLoader.SkillBindingInspection> inspections;
    try {
      inspections = contextLoader.inspectSkillBindings(agentName);
    } catch (RuntimeException e) {
      return List.of(directorySkillIssue(agentName));
    }
    List<SkillView> views = new ArrayList<>(inspections.size());
    for (ContextLoader.SkillBindingInspection inspection : inspections) {
      if (inspection.bindingName() == null) {
        views.add(directorySkillIssue(agentName));
        continue;
      }
      String issueCode = inspection.issueCode();
      String displayName =
          inspection.declaredName() == null ? inspection.bindingName() : inspection.declaredName();
      String source = AGENT_SOURCE_PREFIX + agentName + SKILLS_SEGMENT + inspection.bindingName();
      views.add(
          new SkillView(
              sanitizeIdentifier(displayName),
              sanitizeIdentifier(source),
              skillState(issueCode),
              issueCode,
              skillSummary(issueCode)));
    }
    views.sort(
        Comparator.comparing(SkillView::name, Comparator.nullsFirst(Comparator.naturalOrder())));
    return List.copyOf(views);
  }

  private SkillView directorySkillIssue(String agentName) {
    String source = AGENT_SOURCE_PREFIX + agentName + SKILLS_SEGMENT;
    return new SkillView(
        null,
        sanitizeIdentifier(source),
        SkillState.UNKNOWN,
        ContextLoader.ISSUE_BINDING_UNREADABLE,
        skillSummary(ContextLoader.ISSUE_BINDING_UNREADABLE));
  }

  private static SkillState skillState(String issueCode) {
    if (issueCode == null) {
      return SkillState.EFFECTIVE;
    }
    if (ContextLoader.ISSUE_BROKEN_LINK.equals(issueCode)
        || ContextLoader.ISSUE_MISSING_SKILL_FILE.equals(issueCode)) {
      return SkillState.MISSING;
    }
    if (ContextLoader.ISSUE_BINDING_OUTSIDE_ROOT.equals(issueCode)
        || ContextLoader.ISSUE_INVALID_SKILL_METADATA.equals(issueCode)) {
      return SkillState.INVALID;
    }
    return SkillState.UNKNOWN;
  }

  private static String skillSummary(String issueCode) {
    if (issueCode == null) {
      return null;
    }
    return switch (issueCode) {
      case ContextLoader.ISSUE_BROKEN_LINK -> "绑定目标缺失";
      case ContextLoader.ISSUE_MISSING_SKILL_FILE -> "缺少 SKILL.md";
      case ContextLoader.ISSUE_BINDING_OUTSIDE_ROOT -> "绑定目标不在 Skill 根目录内";
      case ContextLoader.ISSUE_INVALID_SKILL_METADATA -> "Skill 元数据无法解析";
      default -> "绑定内容不可读";
    };
  }

  // ---------------------------------------------------------------- MCP

  private List<McpView> mcpViews(Profile profile, Instant observedAt) {
    Set<String> names = new TreeSet<>();
    for (String server : profile.mcpServers()) {
      if (server != null && !server.isBlank()) {
        names.add(server);
      }
    }
    for (String toolName : profile.allDeclaredTools()) {
      try {
        mcpRegistry.ownerServerOfTool(toolName).ifPresent(names::add);
      } catch (RuntimeException ignored) {
        // 归属查询是只读增强：失败不阻断其余依赖项。
      }
    }
    List<McpView> views = new ArrayList<>(names.size());
    for (String name : names) {
      views.add(mcpView(name, observedAt));
    }
    return List.copyOf(views);
  }

  private McpView mcpView(String name, Instant observedAt) {
    Optional<McpStatusSnapshot> snapshot;
    try {
      snapshot = mcpRegistry.findStatus(name);
    } catch (RuntimeException e) {
      snapshot = Optional.empty();
    }
    if (snapshot.isPresent()) {
      return snapshotView(name, snapshot.get(), observedAt);
    }
    Optional<McpServerDefinition> definition;
    boolean lookupFailed = false;
    try {
      definition = mcpRegistry.findDefinition(name);
    } catch (RuntimeException e) {
      definition = Optional.empty();
      lookupFailed = true;
    }
    if (definition.isPresent()) {
      return definitionView(name, definition.get());
    }
    if (lookupFailed) {
      return new McpView(
          sanitizeIdentifier(name),
          null,
          null,
          DependencyStatus.UNKNOWN,
          null,
          null,
          null,
          null,
          null,
          MCP_STATUS_UNAVAILABLE,
          mcpSummary(MCP_STATUS_UNAVAILABLE));
    }
    return new McpView(
        sanitizeIdentifier(name),
        null,
        null,
        DependencyStatus.UNCONFIGURED,
        null,
        null,
        null,
        null,
        null,
        MCP_CONFIG_MISSING,
        mcpSummary(MCP_CONFIG_MISSING));
  }

  private McpView snapshotView(String name, McpStatusSnapshot snapshot, Instant observedAt) {
    DependencyStatus status = dependencyStatus(snapshot);
    String issueCode = mcpIssue(snapshot, status);
    return new McpView(
        sanitizeIdentifier(name),
        snapshot.transport(),
        snapshot.source(),
        status,
        snapshot.credentialStatus(),
        snapshot.loadedToolCount(),
        snapshot.lastCheckedAt(),
        snapshot.configVersion(),
        stale(observedAt, snapshot.lastCheckedAt()),
        issueCode,
        mcpSummary(issueCode));
  }

  private McpView definitionView(String name, McpServerDefinition definition) {
    DependencyStatus status =
        definition.enabled() ? DependencyStatus.UNKNOWN : DependencyStatus.UNCONFIGURED;
    String issueCode = definition.enabled() ? MCP_STATUS_UNAVAILABLE : MCP_DISABLED;
    return new McpView(
        sanitizeIdentifier(name),
        definition.transport(),
        definition.source(),
        status,
        definitionCredential(definition),
        null,
        null,
        null,
        null,
        issueCode,
        mcpSummary(issueCode));
  }

  private static DependencyStatus dependencyStatus(McpStatusSnapshot snapshot) {
    if (!snapshot.enabled()) {
      return DependencyStatus.UNCONFIGURED;
    }
    McpServerStatus status = snapshot.status();
    if (status == null) {
      return DependencyStatus.UNKNOWN;
    }
    return switch (status) {
      case AVAILABLE -> DependencyStatus.AVAILABLE;
      case UNREACHABLE -> DependencyStatus.UNREACHABLE;
      case UNCONFIGURED -> DependencyStatus.UNCONFIGURED;
      case UNCHECKED -> DependencyStatus.UNCHECKED;
    };
  }

  private static String mcpIssue(McpStatusSnapshot snapshot, DependencyStatus status) {
    if (!snapshot.enabled()) {
      return MCP_DISABLED;
    }
    if (status == DependencyStatus.UNREACHABLE) {
      return MCP_UNREACHABLE;
    }
    if (status == DependencyStatus.UNCONFIGURED) {
      return MCP_CONFIG_MISSING;
    }
    if (snapshot.credentialStatus() == CredentialStatus.MISSING) {
      return MCP_CREDENTIAL_MISSING;
    }
    return null;
  }

  private static CredentialStatus definitionCredential(McpServerDefinition definition) {
    if (definition.transport() == McpTransportType.STDIO) {
      return CredentialStatus.NOT_REQUIRED;
    }
    String reference = definition.credentialRef();
    return (reference == null || reference.isBlank())
        ? CredentialStatus.NOT_REQUIRED
        : CredentialStatus.CONFIGURED;
  }

  @SuppressFBWarnings(
      value = "NP_BOOLEAN_RETURN_NULL",
      justification =
          "确认误报：契约要求无时间戳时 stale 为 null（表示没有可验证的观测），"
              + "与 false（明确未过期）语义不同；返回类型因此必须是包装类型。"
              + "撤销条件：契约改为三态枚举或允许用 false 表达未知。")
  private static Boolean stale(Instant observedAt, Instant lastCheckedAt) {
    if (lastCheckedAt == null) {
      return null;
    }
    return Duration.between(lastCheckedAt, observedAt).compareTo(STALE_THRESHOLD) >= 0;
  }

  private static String mcpSummary(String issueCode) {
    if (issueCode == null) {
      return null;
    }
    return switch (issueCode) {
      case MCP_UNREACHABLE -> "MCP 服务不可达";
      case MCP_CONFIG_MISSING -> "MCP 服务未配置";
      case MCP_DISABLED -> "MCP 服务已停用";
      case MCP_CREDENTIAL_MISSING -> "缺少 MCP 凭据配置";
      case MCP_STATUS_UNAVAILABLE -> "MCP 状态快照不可用";
      default -> null;
    };
  }

  // ---------------------------------------------------------------- 安全投影

  /** 可显示标识净化：先识别 URL / 绝对路径 / 查询参数形态并整体隐藏，再套用 018 脱敏器并截断到 160 字符。 */
  private String sanitizeIdentifier(String value) {
    if (value == null) {
      return null;
    }
    String trimmed = value.trim();
    if (trimmed.isEmpty()) {
      return trimmed;
    }
    if (looksLikeLocation(trimmed)) {
      return HIDDEN_IDENTIFIER;
    }
    String sanitized = sanitizer.sanitize(trimmed).text();
    String collapsed = sanitized.replaceAll("\\s+", " ").trim();
    return SensitiveDataSanitizer.truncate(collapsed, MAX_IDENTIFIER_LENGTH);
  }

  private static boolean looksLikeLocation(String value) {
    String lower = value.toLowerCase(Locale.ROOT);
    if (lower.contains(URL_SCHEME_SEPARATOR)
        || value.startsWith(PATH_PREFIX)
        || value.startsWith(BACKSLASH_PREFIX)
        || value.matches("^[A-Za-z]:[\\\\/].*")) {
      return true;
    }
    return value.contains(QUERY_PREFIX) || value.matches(".*[&][^\\s=]+=.*");
  }

  /** 磁盘对照的内部结果。 */
  private record DiskInspection(DefinitionState state, Boolean bodyAvailable) {}
}
