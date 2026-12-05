package com.sableos.tool.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.core.mcp.McpServerDefinition;
import com.sableos.core.mcp.McpServerSource;
import com.sableos.core.mcp.McpServerStatus;
import com.sableos.core.mcp.McpTransportType;
import com.sableos.core.profile.Profile;
import com.sableos.core.tool.SableTool;
import com.sableos.core.tool.ToolAuthorizationDecision;
import com.sableos.core.tool.ToolAuthorizationService;
import com.sableos.core.tool.ToolDenialReason;
import com.sableos.core.tool.ToolGrant;
import com.sableos.core.tool.ToolResult;
import com.sableos.tool.ToolRegistry;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.spec.McpSchema;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * TC-028-04：发现后撤权 / 服务断连两条路径都零真实远端调用，且可用性状态可查。
 *
 * <p>021 的五步授权裁决（含 {@code TOOL_REVOKED} / {@code TOOL_UNAVAILABLE} 原因码）已在 {@code
 * ToolAuthorizationServiceTest} 覆盖，本类聚焦 028 新增的 MCP 归属与可用性状态：{@code isAvailable} 为假时工具既不被广告也不被执行，
 * 远端调用计数保持为零。
 */
class McpRevocationAndDisconnectTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  private static final String SERVER = "remote-ok";
  private static final String TOOL_A = "remote_sum";
  private static final String TOOL_B = "remote_avg";
  private static final String DEFERRED_TOOL = "remote_extra";

  @TempDir Path dir;

  private final AtomicInteger remoteInvocationCount = new AtomicInteger();

  @Test
  @DisplayName("撤权：不可用后 find 仍可解析（区分 UNAVAILABLE 与 UNKNOWN），零远端调用")
  void revokeKeepsRegistrationButMarksUnavailable() {
    ToolRegistry registry = new ToolRegistry();
    SableTool adapter = adapterOf(TOOL_A);
    registry.registerMcpTools(SERVER, List.of(adapter));
    assertThat(registry.isAvailable(TOOL_A)).isTrue();

    registry.markServerUnavailable(SERVER);

    assertThat(registry.isAvailable(TOOL_A)).isFalse();
    assertThat(registry.find(TOOL_A)).as("保留注册，授权层才能判 TOOL_UNAVAILABLE").isNotNull();
    assertThat(registry.toolsFor(profile(List.of(TOOL_A)))).isEmpty();
    assertThat(registry.findAll(List.of(TOOL_A))).isEmpty();
    assertThat(registry.toolsOfServer(SERVER)).containsExactly(TOOL_A);
    assertThat(remoteInvocationCount.get()).isZero();
  }

  @Test
  @DisplayName("断连：disconnectServer 使工具不可用且零远端调用")
  void disconnectServerMarksToolsUnavailable() {
    ToolRegistry registry = new ToolRegistry();
    McpClientService service = serviceWithMockClient(registry);
    service.upsertServer(definition(true), true);
    assertThat(registry.isAvailable(TOOL_A)).isTrue();

    service.disconnectServer(SERVER);

    assertThat(registry.isAvailable(TOOL_A)).isFalse();
    assertThat(registry.contains(TOOL_A)).isTrue();
    assertThat(service.findStatus(SERVER))
        .hasValueSatisfying(
            snapshot -> {
              assertThat(snapshot.status()).isEqualTo(McpServerStatus.UNREACHABLE);
              assertThat(snapshot.loadedToolCount()).isZero();
            });
    assertThat(remoteInvocationCount.get()).isZero();
  }

  @Test
  @DisplayName("重新注册：isAvailable 恢复为真，工具可再次成功执行")
  void reRegisterRestoresAvailability() throws Exception {
    ToolRegistry registry = new ToolRegistry();
    SableTool adapter = adapterOf(TOOL_A);
    registry.registerMcpTools(SERVER, List.of(adapter));
    registry.markServerUnavailable(SERVER);
    assertThat(registry.isAvailable(TOOL_A)).isFalse();

    registry.registerMcpTools(SERVER, List.of(adapter));

    assertThat(registry.isAvailable(TOOL_A)).isTrue();
    ToolResult result = registry.find(TOOL_A).execute(MAPPER.readTree("{}"));
    assertThat(result.success()).isTrue();
    assertThat(remoteInvocationCount.get()).isEqualTo(1);
  }

  @Test
  @DisplayName("远端移除工具：第二次只注册 toolA 后 toolB 被增量摘除")
  void incrementalSyncRemovesVanishedTool() {
    ToolRegistry registry = new ToolRegistry();
    registry.registerMcpTools(SERVER, List.of(adapterOf(TOOL_A), adapterOf(TOOL_B)));
    assertThat(registry.contains(TOOL_B)).isTrue();

    registry.registerMcpTools(SERVER, List.of(adapterOf(TOOL_A)));

    assertThat(registry.contains(TOOL_A)).isTrue();
    assertThat(registry.contains(TOOL_B)).isFalse();
    assertThat(registry.ownerServerOf(TOOL_B)).isEmpty();
  }

  @Test
  @DisplayName("授权联动：不可用时授权裁决给出 TOOL_UNAVAILABLE")
  void unavailableToolDeniedByAuthorization() {
    ToolRegistry registry = new ToolRegistry();
    registry.registerMcpTools(SERVER, List.of(adapterOf(TOOL_A)));
    ToolAuthorizationService authorization =
        new ToolAuthorizationService.ToolAuthorizationServiceImpl(registry);
    Profile profile = discoveryProfile();
    ToolGrant grant = ToolGrant.fromProfile(profile);
    assertThat(authorization.authorizeExecution(profile, grant, TOOL_A).allowed()).isTrue();

    registry.markServerUnavailable(SERVER);

    ToolAuthorizationDecision decision = authorization.authorizeExecution(profile, grant, TOOL_A);
    assertThat(decision.allowed()).isFalse();
    assertThat(decision.reason()).isEqualTo(ToolDenialReason.TOOL_UNAVAILABLE);
    assertThat(remoteInvocationCount.get()).isZero();
  }

  // ---------------------------------------------------------------- 装配

  private SableTool adapterOf(String toolName) {
    McpSyncClient client = mock(McpSyncClient.class);
    when(client.callTool(any()))
        .thenAnswer(
            invocation -> {
              remoteInvocationCount.incrementAndGet();
              return McpSchema.CallToolResult.builder()
                  .addTextContent(toolName + "=42")
                  .isError(false)
                  .build();
            });
    return new McpToolAdapter(client, toolSpec(toolName));
  }

  private McpClientService serviceWithMockClient(ToolRegistry registry) {
    McpSyncClient client = mock(McpSyncClient.class);
    when(client.listTools())
        .thenReturn(new McpSchema.ListToolsResult(List.of(toolSpec(TOOL_A)), null));
    return new McpClientService(
        new McpConfigLoader(dir.resolve("absent.yaml")),
        config -> client,
        registry,
        new InMemoryConfigStore(),
        null,
        null,
        null,
        null,
        null);
  }

  /** 028：upsertServer 先落库再连接，测试需要一个最小内存实现。 */
  private static final class InMemoryConfigStore
      implements com.sableos.core.mcp.McpServerConfigStore {

    private final Map<String, McpServerDefinition> rows = new java.util.LinkedHashMap<>();

    @Override
    public List<McpServerDefinition> listAll() {
      return List.copyOf(rows.values());
    }

    @Override
    public java.util.Optional<McpServerDefinition> findByName(String name) {
      return java.util.Optional.ofNullable(rows.get(name));
    }

    @Override
    public McpServerDefinition save(McpServerDefinition definition) {
      rows.put(definition.name(), definition);
      return definition;
    }

    @Override
    public boolean deleteByName(String name) {
      return rows.remove(name) != null;
    }
  }

  private static McpServerDefinition definition(boolean enabled) {
    Instant now = Instant.now();
    return new McpServerDefinition(
        SERVER,
        McpTransportType.STDIO,
        enabled,
        "fake-remote-server",
        Map.of(),
        null,
        null,
        null,
        null,
        McpServerDefinition.DEFAULT_CONNECT_TIMEOUT_MS,
        McpServerDefinition.DEFAULT_READ_TIMEOUT_MS,
        McpServerSource.DATABASE,
        "test",
        now,
        now);
  }

  private static McpSchema.Tool toolSpec(String name) {
    return McpSchema.Tool.builder()
        .name(name)
        .description("远端夹具工具")
        .inputSchema(McpJsonDefaults.getMapper(), "{\"type\":\"object\"}")
        .build();
  }

  private static Profile profile(List<String> tools) {
    return new Profile(
        "remote-agent",
        "测试",
        null,
        new Profile.ProviderRef("deepseek", "deepseek-chat", null),
        tools,
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        new Profile.Settings(null, null));
  }

  private static Profile discoveryProfile() {
    return new Profile(
        "remote-agent",
        "测试",
        null,
        new Profile.ProviderRef("deepseek", "deepseek-chat", null),
        List.of(TOOL_A),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        new Profile.Settings(null, null),
        Profile.ToolDiscoveryConfig.enabled(List.of(DEFERRED_TOOL)));
  }
}
