package com.sableos.boot;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.cli.SableOsRuntime;
import com.sableos.core.agent.AgentLifecycleService;
import com.sableos.core.agent.WorkspaceWatcher;
import com.sableos.core.diagnostics.AgentDiagnosticsService;
import com.sableos.core.mcp.CredentialStatus;
import com.sableos.core.mcp.McpServerDefinition;
import com.sableos.core.mcp.McpServerRegistry;
import com.sableos.core.mcp.McpServerSource;
import com.sableos.core.mcp.McpServerStatus;
import com.sableos.core.mcp.McpStatusSnapshot;
import com.sableos.core.mcp.McpTransportType;
import com.sableos.core.profile.Profile;
import com.sableos.core.profile.ProfileRegistry;
import com.sableos.core.provider.ProviderHealthProbe;
import com.sableos.core.provider.ProviderStatus;
import com.sableos.core.run.MutableClock;
import com.sableos.storage.LlmCallRepository;
import com.sableos.storage.ToolInvocationRepository;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * 031 TC-031-01~04：诊断的整机验收（真 SQLite / 真工作区 / 真 HTTP + 018 Bearer 身份）。
 *
 * <p>隔离工作区里放两套 Agent、Skill 绑定与受控 MCP 状态桩；固定时钟与计数探测器让「只读、零模型调用、零重连」可被确定性地断言。
 */
@Tag("integration")
@SpringBootTest(
    classes = {SableOsRuntime.class, AgentDiagnosticsIT.TestBeans.class},
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class AgentDiagnosticsIT {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final Instant NOW = Instant.parse("2026-12-03T01:00:00Z");
  private static final MutableClock CLOCK = new MutableClock(NOW);
  private static final FakeMcpRegistry MCP = new FakeMcpRegistry();
  private static final CountingHealthProbe PROBE = new CountingHealthProbe();
  private static final Path WORKSPACE = tempDir("sableos-031-ws-");

  private static final String ADMIN_TOKEN = "tok-031-admin";
  private static final String AGENT_A_TOKEN = "tok-031-a";
  private static final String AGENT_B_TOKEN = "tok-031-b";

  private static final String DAILY_A = "daily-a";
  private static final String DAILY_B = "daily-b";
  private static final String MCP_AGENT = "mcp-agent";
  private static final String REDACT_AGENT = "redact-a";
  private static final String READONLY_AGENT = "readonly-a";
  private static final String REDACT_B = "redact-b";
  private static final String LEAK_SECRET = "sk-leak-secret-abcdef";
  private static final String LEAK_URL = "https://internal.example/mcp?token=abc";

  private static final boolean SYMLINKS = prepareWorkspace();

  @DynamicPropertySource
  static void properties(DynamicPropertyRegistry registry) {
    registry.add("workspace.root", WORKSPACE::toString);
    registry.add("sableos.providers[0].name", () -> "mock");
    registry.add("sableos.providers[0].type", () -> "mock");
    registry.add("sableos.security.mode", () -> "enforced");
    registry.add("sableos.security.tokens[0].id", () -> "diag-admin");
    registry.add("sableos.security.tokens[0].token", () -> ADMIN_TOKEN);
    registry.add("sableos.security.tokens[0].type", () -> "ADMIN");
    registry.add("sableos.security.tokens[1].id", () -> "diag-a");
    registry.add("sableos.security.tokens[1].token", () -> AGENT_A_TOKEN);
    registry.add("sableos.security.tokens[1].type", () -> "ADMIN");
    registry.add("sableos.security.tokens[1].allowedAgents[0]", () -> REDACT_AGENT);
    registry.add("sableos.security.tokens[2].id", () -> "diag-b");
    registry.add("sableos.security.tokens[2].token", () -> AGENT_B_TOKEN);
    registry.add("sableos.security.tokens[2].type", () -> "ADMIN");
    registry.add("sableos.security.tokens[2].allowedAgents[0]", () -> REDACT_B);
  }

  @Autowired private TestRestTemplate rest;
  @Autowired private ProfileRegistry profileRegistry;
  @Autowired private AgentLifecycleService lifecycle;
  @Autowired private WorkspaceWatcher watcher;
  @Autowired private LlmCallRepository llmCalls;
  @Autowired private ToolInvocationRepository toolInvocations;
  @Autowired private AgentDiagnosticsService diagnostics;

  @BeforeEach
  void reset() {
    CLOCK.set(NOW);
    MCP.reset();
    PROBE.reset();
    watcher.stop();
  }

  @AfterEach
  void clearContext() {
    com.sableos.core.security.PrincipalContext.clear();
  }

  @Test
  @DisplayName("TC-031-01：两个 Agent 各自生效配置、断链定位与 PENDING_RELOAD / INVALID")
  void reportsRegisteredProfileAndPendingDiskChanges() throws IOException {
    JsonNode a = data(getOk("/api/v1/agents/" + DAILY_A + "/diagnostics", ADMIN_TOKEN));
    JsonNode b = data(getOk("/api/v1/agents/" + DAILY_B + "/diagnostics", ADMIN_TOKEN));

    assertThat(a.path("agentName").asText()).isEqualTo(DAILY_A);
    assertThat(a.path("observedAt").asText()).isEqualTo(NOW.toString());
    assertThat(a.path("profile").path("definitionState").asText()).isEqualTo("MATCHES_REGISTERED");
    assertThat(a.path("profile").path("bodyAvailable").asBoolean()).isTrue();
    assertThat(a.path("provider").path("model").asText()).isEqualTo("report-a");
    assertThat(a.path("provider").path("configState").asText()).isEqualTo("EFFECTIVE");
    assertThat(b.path("provider").path("model").asText()).isEqualTo("report-b");
    assertThat(a.path("profile").path("name").asText())
        .isNotEqualTo(b.path("profile").path("name").asText());

    if (SYMLINKS) {
      Map<String, JsonNode> skills = byName(a.path("skills"));
      assertThat(skills.get("report-format").path("state").asText()).isEqualTo("EFFECTIVE");
      assertThat(skills.get("broken").path("state").asText()).isEqualTo("MISSING");
      assertThat(skills.get("broken").path("issueCode").asText()).isEqualTo("BROKEN_LINK");
      assertThat(skills.get("broken").path("summary").asText()).isEqualTo("绑定目标缺失");
    }

    Path definition = WORKSPACE.resolve("agents").resolve(DAILY_A).resolve("AGENT.md");
    Files.writeString(
        definition,
        agentMarkdown(DAILY_A, "report-a-v2", List.of("list_metrics"), List.of("metrics")));
    JsonNode pending = data(getOk("/api/v1/agents/" + DAILY_A + "/diagnostics", ADMIN_TOKEN));
    assertThat(pending.path("profile").path("definitionState").asText())
        .isEqualTo("PENDING_RELOAD");
    assertThat(pending.path("provider").path("model").asText()).isEqualTo("report-a");

    lifecycle.refresh(WORKSPACE.resolve("agents").resolve(DAILY_A));
    JsonNode reloaded = data(getOk("/api/v1/agents/" + DAILY_A + "/diagnostics", ADMIN_TOKEN));
    assertThat(reloaded.path("profile").path("definitionState").asText())
        .isEqualTo("MATCHES_REGISTERED");
    assertThat(reloaded.path("provider").path("model").asText()).isEqualTo("report-a-v2");

    Files.writeString(definition, "---\nname: daily-a\nprovider: [\n---\n坏定义\n");
    JsonNode invalid = data(getOk("/api/v1/agents/" + DAILY_A + "/diagnostics", ADMIN_TOKEN));
    assertThat(invalid.path("profile").path("definitionState").asText()).isEqualTo("INVALID");
    assertThat(invalid.path("provider").path("model").asText()).isEqualTo("report-a-v2");
  }

  @Test
  @DisplayName("TC-031-02：MCP 状态来自同一权威快照、数量一致、旧观测按 stale 标记")
  void reportsAuthoritativeMcpStatusAndFreshness() throws IOException {
    MCP.statuses.put(
        "available",
        snapshot(
            "available",
            McpTransportType.STDIO,
            true,
            McpServerStatus.AVAILABLE,
            2,
            NOW.minus(Duration.ofMinutes(1)),
            3));
    MCP.statuses.put(
        "unreachable",
        snapshot(
            "unreachable",
            McpTransportType.STREAMABLE_HTTP,
            true,
            McpServerStatus.UNREACHABLE,
            0,
            NOW.minus(Duration.ofMinutes(10)),
            4));
    MCP.statuses.put(
        "unchecked",
        snapshot(
            "unchecked",
            McpTransportType.STDIO,
            true,
            McpServerStatus.UNCHECKED,
            0,
            NOW.minus(Duration.ofMinutes(1)),
            5));
    MCP.statuses.put(
        "disabled",
        snapshot(
            "disabled",
            McpTransportType.STDIO,
            false,
            McpServerStatus.UNCHECKED,
            0,
            NOW.minus(Duration.ofMinutes(1)),
            6));
    MCP.statuses.put(
        "remote-only",
        snapshot(
            "remote-only",
            McpTransportType.STDIO,
            true,
            McpServerStatus.AVAILABLE,
            1,
            NOW.minus(Duration.ofMinutes(1)),
            7));
    MCP.statuses.put(
        "unrelated",
        snapshot("unrelated", McpTransportType.STDIO, true, McpServerStatus.AVAILABLE, 9, NOW, 8));
    MCP.definitions.put("unknown-status", definition("unknown-status", true));
    MCP.definitions.put("disabled", definition("disabled", false));
    MCP.definitions.put("unrelated", definition("unrelated", true));
    MCP.owners.put("remote_tool", "remote-only");

    JsonNode report = data(getOk("/api/v1/agents/" + MCP_AGENT + "/diagnostics", ADMIN_TOKEN));
    Map<String, JsonNode> servers = byName(report.path("mcpServers"));

    assertThat(servers).doesNotContainKey("unrelated");
    assertThat(servers).containsKey("remote-only");

    JsonNode available = servers.get("available");
    assertThat(available.path("status").asText()).isEqualTo("AVAILABLE");
    assertThat(available.path("loadedToolCount").asInt()).isEqualTo(2);
    assertThat(available.path("configVersion").asLong()).isEqualTo(3L);
    assertThat(available.path("lastCheckedAt").asText())
        .isEqualTo(NOW.minus(Duration.ofMinutes(1)).toString());
    assertThat(available.path("stale").asBoolean()).isFalse();

    JsonNode unreachable = servers.get("unreachable");
    assertThat(unreachable.path("status").asText()).isEqualTo("UNREACHABLE");
    assertThat(unreachable.path("loadedToolCount").asInt()).isZero();
    assertThat(unreachable.path("stale").asBoolean()).isTrue();
    assertThat(unreachable.path("issueCode").asText()).isEqualTo("MCP_UNREACHABLE");

    assertThat(servers.get("unchecked").path("status").asText()).isEqualTo("UNCHECKED");
    assertThat(servers.get("unchecked").path("stale").asBoolean()).isFalse();
    assertThat(servers.get("disabled").path("status").asText()).isEqualTo("UNCONFIGURED");
    assertThat(servers.get("disabled").path("issueCode").asText()).isEqualTo("MCP_DISABLED");
    assertThat(servers.get("missing-config").path("status").asText()).isEqualTo("UNCONFIGURED");
    assertThat(servers.get("missing-config").path("issueCode").asText())
        .isEqualTo("MCP_CONFIG_MISSING");
    assertThat(servers.get("unknown-status").path("status").asText()).isEqualTo("UNKNOWN");
    assertThat(servers.get("unknown-status").path("issueCode").asText())
        .isEqualTo("MCP_STATUS_UNAVAILABLE");

    assertThat(MCP.findStatusCalls.get()).isPositive();
    assertThat(MCP.mutations.get()).isZero();
  }

  @Test
  @DisplayName("TC-031-03：A 管理员 / A 终端 / B 管理员 / 匿名分别 200 / 200 / 403 / 401，响应与日志零泄露")
  void redactsReportAndLogs() throws IOException {
    MCP.statuses.put(
        "leaky",
        new McpStatusSnapshot(
            "leaky",
            McpTransportType.STREAMABLE_HTTP,
            true,
            McpServerSource.DATABASE,
            "https://internal.example/mcp",
            CredentialStatus.MISSING,
            "env:LEAK",
            McpServerStatus.UNREACHABLE,
            0,
            List.of(),
            "原始错误 " + LEAK_SECRET + " " + LEAK_URL + " " + WORKSPACE.toAbsolutePath(),
            NOW,
            2L));
    MCP.definitions.put("leaky", definition("leaky", true));

    Logger root = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
    ListAppender<ILoggingEvent> appender = new ListAppender<>();
    appender.start();
    root.addAppender(appender);
    try {
      ResponseEntity<String> admin =
          getRaw("/api/v1/agents/" + REDACT_AGENT + "/diagnostics", ADMIN_TOKEN);
      ResponseEntity<String> scopedA =
          getRaw("/api/v1/agents/" + REDACT_AGENT + "/diagnostics", AGENT_A_TOKEN);
      ResponseEntity<String> scopedB =
          getRaw("/api/v1/agents/" + REDACT_AGENT + "/diagnostics", AGENT_B_TOKEN);
      ResponseEntity<String> hidden =
          getRaw("/api/v1/agents/hidden-agent/diagnostics", AGENT_B_TOKEN);
      ResponseEntity<String> anonymous =
          getRaw("/api/v1/agents/" + REDACT_AGENT + "/diagnostics", null);

      assertThat(admin.getStatusCode().value()).isEqualTo(200);
      assertThat(scopedA.getStatusCode().value()).isEqualTo(200);
      assertThat(scopedB.getStatusCode().value()).isEqualTo(403);
      assertThat(hidden.getStatusCode().value()).isEqualTo(403);
      assertThat(anonymous.getStatusCode().value()).isEqualTo(401);
      assertThat(admin.getHeaders().getFirst("Cache-Control")).isEqualTo("no-store");
      assertThat(message(scopedB)).isEqualTo("Access denied");
      assertThat(message(hidden)).isEqualTo("Access denied");
      assertThat(rootBody(admin))
          .doesNotContain(LEAK_SECRET, LEAK_URL, WORKSPACE.toAbsolutePath().toString(), "?token=");
      assertThat(rootBody(admin)).contains("[REDACTED]");
    } finally {
      root.detachAppender(appender);
    }
    for (ILoggingEvent event : appender.list) {
      String message = event.getFormattedMessage();
      assertThat(message)
          .doesNotContain(LEAK_SECRET, LEAK_URL, WORKSPACE.toAbsolutePath().toString(), "?token=");
    }
  }

  @Test
  @DisplayName("TC-031-04：重复读取零模型调用、零 MCP 重连、零探测，配置与登记引用不变")
  void readsWithoutModelProbesOrMutations() throws IOException {
    long llmBefore = llmCalls.count();
    long toolBefore = toolInvocations.count();
    Profile profileBefore = profileRegistry.get(READONLY_AGENT);

    JsonNode first = data(getOk("/api/v1/agents/" + READONLY_AGENT + "/diagnostics", ADMIN_TOKEN));
    JsonNode second = data(getOk("/api/v1/agents/" + READONLY_AGENT + "/diagnostics", ADMIN_TOKEN));

    assertThat(first.path("provider").path("dependencyStatus").asText()).isEqualTo("UNCHECKED");
    assertThat(second.path("agentName").asText()).isEqualTo(READONLY_AGENT);
    assertThat(llmCalls.count()).isEqualTo(llmBefore);
    assertThat(toolInvocations.count()).isEqualTo(toolBefore);
    assertThat(PROBE.calls.get()).isZero();
    assertThat(MCP.mutations.get()).isZero();
    assertThat(profileRegistry.get(READONLY_AGENT)).isSameAs(profileBefore);
    assertThat(diagnostics).isNotNull();
  }

  // ---------------------------------------------------------------- HTTP 辅助

  private ResponseEntity<String> getRaw(String path, String token) {
    HttpHeaders headers = new HttpHeaders();
    if (token != null) {
      headers.setBearerAuth(token);
    }
    return rest.exchange(path, HttpMethod.GET, new HttpEntity<>(headers), String.class);
  }

  private JsonNode getOk(String path, String token) throws IOException {
    ResponseEntity<String> response = getRaw(path, token);
    assertThat(response.getStatusCode().is2xxSuccessful())
        .as("GET %s 应成功，实际 %s，body=%s", path, response.getStatusCode(), response.getBody())
        .isTrue();
    assertThat(response.getHeaders().getFirst("Cache-Control")).isEqualTo("no-store");
    return MAPPER.readTree(response.getBody());
  }

  private static JsonNode data(JsonNode envelope) {
    assertThat(envelope.path("code").asInt()).isZero();
    assertThat(envelope.path("message").asText()).isEqualTo("ok");
    assertThat(envelope.has("timestamp")).isTrue();
    assertThat(envelope.has("traceId")).isTrue();
    return envelope.path("data");
  }

  private static String message(ResponseEntity<String> response) throws IOException {
    return MAPPER.readTree(response.getBody()).path("message").asText();
  }

  private static String rootBody(ResponseEntity<String> response) {
    return response.getBody() == null ? "" : response.getBody();
  }

  private static Map<String, JsonNode> byName(JsonNode array) {
    Map<String, JsonNode> result = new LinkedHashMap<>();
    for (JsonNode node : array) {
      result.put(node.path("name").asText(), node);
    }
    return result;
  }

  // ---------------------------------------------------------------- 工作区夹具

  private static boolean prepareWorkspace() {
    try {
      writeAgent(DAILY_A, "report-a", List.of("list_metrics"), List.of("metrics"));
      writeAgent(DAILY_B, "report-b", List.of("report_tool"), List.of());
      writeAgent(
          MCP_AGENT,
          "report-mcp",
          List.of("remote_tool"),
          List.of(
              "available",
              "unreachable",
              "unchecked",
              "disabled",
              "missing-config",
              "unknown-status"));
      writeAgent(REDACT_AGENT, "report-redact", List.of(), List.of("leaky"));
      writeAgent(READONLY_AGENT, "report-readonly", List.of(), List.of());

      writeSkill("report-format", "report-format", "日报格式");
      writeSkill(
          "leaky-skill", "sk-redact-secret-123456789", "http://internal.example/secret?token=abc");
      boolean ok = true;
      ok &= bind(DAILY_A, "report-format", "../../../skills/report-format");
      ok &= bind(DAILY_A, "broken", "../../../skills/does-not-exist");
      ok &= bind(REDACT_AGENT, "leaky-skill", "../../../skills/leaky-skill");
      return ok;
    } catch (IOException e) {
      throw new IllegalStateException("031 工作区夹具初始化失败", e);
    }
  }

  private static void writeAgent(
      String name, String model, List<String> tools, List<String> mcpServers) throws IOException {
    Path dir = WORKSPACE.resolve("agents").resolve(name);
    Files.createDirectories(dir);
    Files.writeString(dir.resolve("AGENT.md"), agentMarkdown(name, model, tools, mcpServers));
  }

  private static String agentMarkdown(
      String name, String model, List<String> tools, List<String> mcpServers) {
    StringBuilder markdown = new StringBuilder();
    markdown.append("---\n");
    markdown.append("name: ").append(name).append('\n');
    markdown.append("description: 031 夹具\n");
    markdown.append("provider:\n  name: mock\n  model: ").append(model).append('\n');
    appendList(markdown, "tools", tools);
    appendList(markdown, "mcp_servers", mcpServers);
    markdown.append("settings:\n  max_iterations: 10\n  max_history_turns: 20\n");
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

  private static void writeSkill(String directory, String name, String description)
      throws IOException {
    Path dir = WORKSPACE.resolve("skills").resolve(directory);
    Files.createDirectories(dir);
    Files.writeString(
        dir.resolve("SKILL.md"),
        "---\nname: " + name + "\ndescription: " + description + "\n---\n正文\n");
  }

  private static boolean bind(String agentName, String binding, String target) throws IOException {
    Path skillsDir = WORKSPACE.resolve("agents").resolve(agentName).resolve("skills");
    Files.createDirectories(skillsDir);
    Path link = skillsDir.resolve(binding);
    if (Files.exists(link, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
      return true;
    }
    try {
      Files.createSymbolicLink(link, Path.of(target));
      return true;
    } catch (IOException | UnsupportedOperationException e) {
      return false;
    }
  }

  private static Path tempDir(String prefix) {
    try {
      return Files.createTempDirectory(prefix);
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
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
        null,
        checkedAt,
        version);
  }

  private static McpServerDefinition definition(String name, boolean enabled) {
    return new McpServerDefinition(
        name,
        McpTransportType.STDIO,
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

  @TestConfiguration
  static class TestBeans {

    @Bean
    @Primary
    Clock diagnosticsClock() {
      return CLOCK;
    }

    @Bean
    @Primary
    McpServerRegistry diagnosticsMcpRegistry() {
      return MCP;
    }

    @Bean
    @Primary
    ProviderHealthProbe diagnosticsHealthProbe() {
      return PROBE;
    }
  }

  private static final class CountingHealthProbe implements ProviderHealthProbe {

    private final AtomicInteger calls = new AtomicInteger();

    private void reset() {
      calls.set(0);
    }

    @Override
    public List<ProviderStatus> probe() {
      calls.incrementAndGet();
      return List.of();
    }
  }

  private static final class FakeMcpRegistry implements McpServerRegistry {

    private final Map<String, McpStatusSnapshot> statuses = new ConcurrentHashMap<>();
    private final Map<String, McpServerDefinition> definitions = new ConcurrentHashMap<>();
    private final Map<String, String> owners = new ConcurrentHashMap<>();
    private final AtomicInteger findStatusCalls = new AtomicInteger();
    private final AtomicInteger mutations = new AtomicInteger();

    private void reset() {
      statuses.clear();
      definitions.clear();
      owners.clear();
      findStatusCalls.set(0);
      mutations.set(0);
    }

    @Override
    public List<McpStatusSnapshot> listStatuses() {
      return List.copyOf(statuses.values());
    }

    @Override
    public Optional<McpStatusSnapshot> findStatus(String serverName) {
      findStatusCalls.incrementAndGet();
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
      mutations.incrementAndGet();
      throw new AssertionError("诊断不得写入 MCP 配置");
    }

    @Override
    public McpStatusSnapshot refreshServer(String serverName) {
      mutations.incrementAndGet();
      throw new AssertionError("诊断不得重连 MCP");
    }

    @Override
    public List<McpStatusSnapshot> refreshAll() {
      mutations.incrementAndGet();
      throw new AssertionError("诊断不得重连 MCP");
    }

    @Override
    public McpStatusSnapshot disconnectServer(String serverName) {
      mutations.incrementAndGet();
      throw new AssertionError("诊断不得断开 MCP");
    }

    @Override
    public void removeServer(String serverName) {
      mutations.incrementAndGet();
      throw new AssertionError("诊断不得删除 MCP 配置");
    }

    @Override
    public Optional<String> ownerServerOfTool(String toolName) {
      return Optional.ofNullable(owners.get(toolName));
    }
  }
}
