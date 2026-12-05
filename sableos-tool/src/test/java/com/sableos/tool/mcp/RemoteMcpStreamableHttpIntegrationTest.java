package com.sableos.tool.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.core.mcp.CredentialResolver;
import com.sableos.core.mcp.EnvAndPropertyCredentialResolver;
import com.sableos.core.mcp.McpServerDefinition;
import com.sableos.core.mcp.McpServerStatus;
import com.sableos.core.mcp.McpStatusSnapshot;
import com.sableos.core.security.SensitiveDataSanitizer;
import com.sableos.core.tool.SableTool;
import com.sableos.core.tool.ToolResult;
import com.sableos.tool.ToolRegistry;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.spec.McpSchema;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * TC-028-03：三台 MCP 服务并存（stdio / 远端成功 / 远端失败）时的分服务状态与零凭据泄露。
 *
 * <p>成功路径用 JDK 内置 {@link HttpServer} 起一个只绑 {@code 127.0.0.1:0} 的极小 MCP Streamable HTTP
 * 服务端（initialize / tools/list / tools/call），真跑握手与调用；失败路径用注入的传输工厂在 {@code build} 阶段抛出带假凭据的 401
 * 异常，零出网。全程不依赖外网。
 */
class RemoteMcpStreamableHttpIntegrationTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  /** 假凭据：只允许出现在出站请求头与异常消息里，绝不允许出现在状态快照中。 */
  private static final String LEAK_PROBE = "FAKE-SECRET-LEAK-TEST-999";

  private static final String STDIO_SERVER = "local-stdio";
  private static final String REMOTE_SERVER = "remote-ok";
  private static final String FAIL_SERVER = "remote-fail";
  private static final String STDIO_TOOL = "stdio_echo";
  private static final String REMOTE_TOOL = "remote_sum";
  private static final String STALE_TOOL = "remote_stale";
  private static final String CREDENTIAL_REF = "env:MCP_FAKE_TOKEN";
  private static final int EXPECTED_SERVER_COUNT = 3;
  private static final int ONE_TOOL = 1;
  private static final int STATUS_NO_CONTENT = 202;
  private static final int STATUS_METHOD_NOT_ALLOWED = 405;

  private static final String INITIALIZE_RESULT =
      "{\"protocolVersion\":\"2025-06-18\",\"capabilities\":{\"tools\":{\"listChanged\":false}},"
          + "\"serverInfo\":{\"name\":\"fake-remote\",\"version\":\"1.0.0\"}}";
  private static final String TOOLS_LIST_RESULT =
      "{\"tools\":[{\"name\":\""
          + REMOTE_TOOL
          + "\",\"description\":\"远端求和\",\"inputSchema\":{\"type\":\"object\","
          + "\"properties\":{\"a\":{\"type\":\"number\"},\"b\":{\"type\":\"number\"}},"
          + "\"required\":[\"a\",\"b\"]}}]}";
  private static final String CALL_RESULT =
      "{\"content\":[{\"type\":\"text\",\"text\":\"sum=42\"}],\"isError\":false}";

  @TempDir Path dir;

  private final AtomicInteger remoteCallCount = new AtomicInteger();
  private final AtomicReference<String> lastAuthorization = new AtomicReference<>();

  private HttpServer server;

  @BeforeEach
  void startFakeRemoteServer() throws IOException {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext("/", this::handle);
    server.start();
  }

  @AfterEach
  void stopFakeRemoteServer() {
    if (server != null) {
      server.stop(0);
    }
  }

  @Test
  @DisplayName("三服务并存：状态逐服务隔离，失败只归属失败服务且 connectAll 不抛")
  void threeServersCoexistWithPerServerStatus() throws IOException {
    Fixture fixture = connectAll();

    List<McpStatusSnapshot> statuses = fixture.service().listStatuses();
    assertThat(statuses).hasSize(EXPECTED_SERVER_COUNT);
    assertThat(statuses).allSatisfy(s -> assertThat(s.lastCheckedAt()).isNotNull());

    McpStatusSnapshot stdio = statusOf(statuses, STDIO_SERVER);
    McpStatusSnapshot remote = statusOf(statuses, REMOTE_SERVER);
    McpStatusSnapshot failed = statusOf(statuses, FAIL_SERVER);

    assertThat(stdio.status()).isEqualTo(McpServerStatus.AVAILABLE);
    assertThat(stdio.loadedToolCount()).isEqualTo(ONE_TOOL);
    assertThat(remote.status()).isEqualTo(McpServerStatus.AVAILABLE);
    assertThat(remote.loadedToolCount()).isEqualTo(ONE_TOOL);
    assertThat(failed.status()).isEqualTo(McpServerStatus.UNREACHABLE);
    assertThat(failed.loadedToolCount()).isZero();
    assertThat(failed.failureSummary()).isNotBlank();
    assertThat(stdio.failureSummary()).isNull();
    assertThat(remote.failureSummary()).isNull();
  }

  @Test
  @DisplayName("成功服务的工具注册且可用，失败服务的归属工具保留注册但不可用")
  void successfulToolsRegisteredFailedToolsUnavailable() throws IOException {
    Fixture fixture = connectAll();
    ToolRegistry registry = fixture.registry();

    assertThat(registry.contains(STDIO_TOOL)).isTrue();
    assertThat(registry.isAvailable(STDIO_TOOL)).isTrue();
    assertThat(registry.contains(REMOTE_TOOL)).isTrue();
    assertThat(registry.isAvailable(REMOTE_TOOL)).isTrue();
    assertThat(registry.ownerServerOf(REMOTE_TOOL)).contains(REMOTE_SERVER);
    assertThat(registry.contains(STALE_TOOL)).isTrue();
    assertThat(registry.isAvailable(STALE_TOOL)).isFalse();
  }

  @Test
  @DisplayName("远端工具经真实 Streamable HTTP 服务端调用成功")
  void remoteToolRoundTripsThroughStreamableHttp() throws IOException {
    Fixture fixture = connectAll();
    SableTool tool = fixture.registry().find(REMOTE_TOOL);

    ToolResult result = tool.execute(MAPPER.readTree("{\"a\":1,\"b\":2}"));

    assertThat(result.success()).isTrue();
    assertThat(result.content()).contains("sum=42");
    assertThat(remoteCallCount.get()).isEqualTo(ONE_TOOL);
  }

  @Test
  @DisplayName("零凭据泄露：假凭据只出现在出站请求头，任何状态快照字段都不含它")
  void fakeCredentialNeverAppearsInStatusSnapshots() throws IOException {
    Fixture fixture = connectAll();

    assertThat(lastAuthorization.get()).contains(LEAK_PROBE);

    assertThat(fixture.service().listStatuses())
        .allSatisfy(
            snapshot -> {
              assertThat(snapshot.serverName()).doesNotContain(LEAK_PROBE);
              assertThat(snapshot.endpointSummary()).doesNotContain(LEAK_PROBE);
              assertThat(String.valueOf(snapshot.credentialRef())).doesNotContain(LEAK_PROBE);
              assertThat(String.valueOf(snapshot.credentialStatus())).doesNotContain(LEAK_PROBE);
              assertThat(String.valueOf(snapshot.failureSummary())).doesNotContain(LEAK_PROBE);
              assertThat(String.valueOf(snapshot.status())).doesNotContain(LEAK_PROBE);
              assertThat(String.valueOf(snapshot.transport())).doesNotContain(LEAK_PROBE);
              assertThat(String.valueOf(snapshot.source())).doesNotContain(LEAK_PROBE);
              assertThat(snapshot.loadedToolNames()).noneMatch(name -> name.contains(LEAK_PROBE));
              assertThat(snapshot.toString()).doesNotContain(LEAK_PROBE);
            });
  }

  // ---------------------------------------------------------------- 装配

  private Fixture connectAll() throws IOException {
    Path file = dir.resolve("mcp_servers.yaml");
    Files.writeString(file, yaml());
    ToolRegistry registry = new ToolRegistry();
    // 失败服务断连前曾注册过工具：markServerUnavailable 必须保留注册、只摘可用性。
    registry.registerMcpTools(FAIL_SERVER, List.of(adapterOf(STALE_TOOL)));
    McpClientService service =
        new McpClientService(
            new McpConfigLoader(file),
            config -> stdioClient(),
            registry,
            null,
            new EnvAndPropertyCredentialResolver(name -> LEAK_PROBE, Map.of()),
            new McpFailureSummarizer(new SensitiveDataSanitizer(List.of(LEAK_PROBE))),
            new SensitiveDataSanitizer(List.of(LEAK_PROBE)),
            new FailingRemoteFactory(),
            Clock.systemUTC(),
            url -> {});
    assertThatCode(() -> service.connectAll(registry)).doesNotThrowAnyException();
    return new Fixture(service, registry);
  }

  private String yaml() {
    String base = "http://127.0.0.1:" + server.getAddress().getPort();
    return """
        servers:
          - name: %s
            transport: stdio
            command: fake-stdio-server
          - name: %s
            transport: streamable_http
            url: %s/mcp
            credential_ref: %s
          - name: %s
            transport: streamable_http
            url: %s/mcp
            credential_ref: %s
        """
        .formatted(
            STDIO_SERVER, REMOTE_SERVER, base, CREDENTIAL_REF, FAIL_SERVER, base, CREDENTIAL_REF);
  }

  private static McpSyncClient stdioClient() {
    McpSyncClient client = mock(McpSyncClient.class);
    when(client.listTools())
        .thenReturn(new McpSchema.ListToolsResult(List.of(toolSpec(STDIO_TOOL)), null));
    return client;
  }

  private static McpToolAdapter adapterOf(String toolName) {
    return new McpToolAdapter(mock(McpSyncClient.class), toolSpec(toolName));
  }

  private static McpSchema.Tool toolSpec(String name) {
    return McpSchema.Tool.builder()
        .name(name)
        .description("夹具工具")
        .inputSchema(McpJsonDefaults.getMapper(), "{\"type\":\"object\"}")
        .build();
  }

  private static McpStatusSnapshot statusOf(List<McpStatusSnapshot> statuses, String name) {
    return statuses.stream()
        .filter(snapshot -> snapshot.serverName().equals(name))
        .findFirst()
        .orElseThrow();
  }

  // ---------------------------------------------------------------- 假 Streamable HTTP 服务端

  private void handle(HttpExchange exchange) throws IOException {
    if (!"POST".equals(exchange.getRequestMethod())) {
      exchange.sendResponseHeaders(STATUS_METHOD_NOT_ALLOWED, -1);
      exchange.close();
      return;
    }
    String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
    captureAuthorization(exchange);
    JsonNode request = MAPPER.readTree(body);
    if (!request.has("id")) {
      exchange.sendResponseHeaders(STATUS_NO_CONTENT, -1);
      exchange.close();
      return;
    }
    String result = resultFor(request.path("method").asText());
    writeJson(
        exchange,
        "{\"jsonrpc\":\"2.0\",\"id\":" + request.get("id") + ",\"result\":" + result + "}");
  }

  private void captureAuthorization(HttpExchange exchange) {
    String header = exchange.getRequestHeaders().getFirst("Authorization");
    if (header != null && header.contains(LEAK_PROBE)) {
      lastAuthorization.set(header);
    }
  }

  private String resultFor(String method) {
    if ("initialize".equals(method)) {
      return INITIALIZE_RESULT;
    }
    if ("tools/list".equals(method)) {
      return TOOLS_LIST_RESULT;
    }
    if ("tools/call".equals(method)) {
      remoteCallCount.incrementAndGet();
      return CALL_RESULT;
    }
    return "{}";
  }

  private static void writeJson(HttpExchange exchange, String json) throws IOException {
    byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
    exchange.getResponseHeaders().add("Content-Type", "application/json");
    exchange.sendResponseHeaders(200, bytes.length);
    exchange.getResponseBody().write(bytes);
    exchange.close();
  }

  /** 传输构建器替身：远端失败服务在 build 阶段抛带假凭据的 401，其余走真实传输。 */
  private static final class FailingRemoteFactory
      extends McpClientService.HttpClientStreamableHttpTransportFactory {

    @Override
    public HttpClientStreamableHttpTransport build(
        McpServerDefinition definition, CredentialResolver credentialResolver) {
      boolean authenticationFailure = FAIL_SERVER.equals(definition.name());
      if (authenticationFailure) {
        String message = "401 unauthorized Authorization: Bearer " + LEAK_PROBE;
        throw new RuntimeException(message);
      }
      return super.build(definition, credentialResolver);
    }
  }

  private record Fixture(McpClientService service, ToolRegistry registry) {}
}
