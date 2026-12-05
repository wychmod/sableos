package com.sableos.web.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sableos.core.mcp.CredentialResolver;
import com.sableos.core.mcp.CredentialStatus;
import com.sableos.core.mcp.EnvAndPropertyCredentialResolver;
import com.sableos.core.mcp.McpServerDefinition;
import com.sableos.core.mcp.McpServerRegistry;
import com.sableos.core.mcp.McpServerSource;
import com.sableos.core.mcp.McpServerStatus;
import com.sableos.core.mcp.McpStatusSnapshot;
import com.sableos.core.mcp.McpTransportType;
import com.sableos.core.security.AccessAuthorizer;
import com.sableos.core.security.ForbiddenException;
import com.sableos.core.security.Principal;
import com.sableos.core.security.PrincipalType;
import com.sableos.tool.sandbox.Sandbox;
import com.sableos.tool.sandbox.SandboxAction;
import com.sableos.tool.sandbox.SandboxViolationException;
import com.sableos.web.GlobalExceptionHandler;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** 028：MCP 管理端点鉴权、5 字段信封、零凭据与 URL 沙箱 403。 */
class McpServerAdminApiControllerTest {

  private static final Instant NOW = Instant.parse("2026-12-03T04:00:00Z");
  private static final Principal ADMIN =
      new Principal("admin-1", PrincipalType.ADMIN, java.util.Set.of("ADMIN"), java.util.Set.of());

  private McpServerRegistry registry;
  private Sandbox sandbox;
  private AccessAuthorizer authorizer;
  private CredentialResolver credentialResolver;
  private MockMvc mvc;

  @BeforeEach
  void setUp() {
    registry = mock(McpServerRegistry.class);
    sandbox = mock(Sandbox.class);
    authorizer = mock(AccessAuthorizer.class);
    when(authorizer.requireAdmin(any())).thenReturn(ADMIN);
    credentialResolver = new EnvAndPropertyCredentialResolver(name -> null, Map.of());
    mvc = buildMvc(registry, sandbox, authorizer);
  }

  private MockMvc buildMvc(
      McpServerRegistry target, Sandbox targetSandbox, AccessAuthorizer targetAuthorizer) {
    return MockMvcBuilders.standaloneSetup(
            new McpServerAdminApiController(
                target, credentialResolver, targetSandbox, targetAuthorizer))
        .setControllerAdvice(new GlobalExceptionHandler())
        .build();
  }

  @Test
  @DisplayName("列表返回 5 字段信封与零明文凭据引用")
  void listEnvelope() throws Exception {
    when(registry.listDefinitions()).thenReturn(List.of(definition(null)));

    mvc.perform(get("/api/v1/mcp/servers"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.code").value(0))
        .andExpect(jsonPath("$.data[0].name").value("remote-ok"))
        .andExpect(jsonPath("$.data[0].credentialRef").value(org.hamcrest.Matchers.nullValue()));
  }

  @Test
  @DisplayName("状态端点返回分服务快照（零明文）")
  void statusEndpoint() throws Exception {
    when(registry.listStatuses())
        .thenReturn(
            List.of(
                new McpStatusSnapshot(
                    "remote-ok",
                    McpTransportType.STREAMABLE_HTTP,
                    true,
                    McpServerSource.DATABASE,
                    "https://mcp.internal.example/mcp",
                    CredentialStatus.CONFIGURED,
                    "env:MCP_TOKEN",
                    McpServerStatus.AVAILABLE,
                    1,
                    List.of("remote_sum"),
                    null,
                    NOW,
                    1L),
                new McpStatusSnapshot(
                    "remote-fail",
                    McpTransportType.STREAMABLE_HTTP,
                    true,
                    McpServerSource.DATABASE,
                    "https://bad.internal.example/mcp",
                    CredentialStatus.MISSING,
                    "env:MCP_BAD",
                    McpServerStatus.UNREACHABLE,
                    0,
                    List.of(),
                    "远端 MCP 认证失败（HTTP 401）",
                    NOW,
                    1L)));

    mvc.perform(get("/api/v1/mcp/servers/status"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data[0].status").value("AVAILABLE"))
        .andExpect(jsonPath("$.data[1].status").value("UNREACHABLE"))
        .andExpect(jsonPath("$.data[1].loadedToolCount").value(0))
        .andExpect(jsonPath("$.data[1].failureSummary").isNotEmpty());
  }

  @Test
  @DisplayName("明文 credentialRef 被拒 400")
  void plaintextCredentialRejected() throws Exception {
    mvc.perform(
            post("/api/v1/mcp/servers")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"name\":\"remote-ok\",\"transport\":\"streamable_http\","
                        + "\"url\":\"https://mcp.example.com/mcp\",\"credentialRef\":\"sk-plaintext-secret\"}"))
        .andExpect(status().isBadRequest());
  }

  @Test
  @DisplayName("url 含 userInfo 被拒 400")
  void userInfoRejected() throws Exception {
    mvc.perform(
            post("/api/v1/mcp/servers")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"name\":\"r\",\"transport\":\"streamable_http\",\"url\":\"https://token@host/mcp\"}"))
        .andExpect(status().isBadRequest());
  }

  @Test
  @DisplayName("url 未过沙箱白名单 403")
  void sandboxRejected() throws Exception {
    org.mockito.Mockito.doThrow(new SandboxViolationException("HTTP 域名不在白名单: evil.example"))
        .when(sandbox)
        .enforce(any(SandboxAction.class));

    mvc.perform(
            post("/api/v1/mcp/servers")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"name\":\"r\",\"transport\":\"streamable_http\",\"url\":\"https://evil.example/mcp\"}"))
        .andExpect(status().isForbidden());
  }

  @Test
  @DisplayName("stdio 缺 command 400")
  void stdioMissingCommand() throws Exception {
    mvc.perform(
            post("/api/v1/mcp/servers")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"s\",\"transport\":\"stdio\"}"))
        .andExpect(status().isBadRequest());
  }

  @Test
  @DisplayName("新增成功返回状态视图")
  void createOk() throws Exception {
    when(registry.findDefinition("remote-ok")).thenReturn(Optional.empty());
    when(registry.upsertServer(any(), anyBoolean()))
        .thenReturn(
            new McpStatusSnapshot(
                "remote-ok",
                McpTransportType.STREAMABLE_HTTP,
                true,
                McpServerSource.DATABASE,
                "https://mcp.example.com/mcp",
                CredentialStatus.CONFIGURED,
                "env:MCP_TOKEN",
                McpServerStatus.UNCHECKED,
                0,
                List.of(),
                null,
                null,
                1L));

    mvc.perform(
            post("/api/v1/mcp/servers")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"name\":\"remote-ok\",\"transport\":\"streamable_http\","
                        + "\"url\":\"https://mcp.example.com/mcp\",\"credentialRef\":\"env:MCP_TOKEN\","
                        + "\"connectNow\":false}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.serverName").value("remote-ok"))
        .andExpect(jsonPath("$.data.status").value("UNCHECKED"));
  }

  @Test
  @DisplayName("删除不存在 404")
  void deleteNotFound() throws Exception {
    when(registry.findDefinition("missing")).thenReturn(Optional.empty());

    mvc.perform(delete("/api/v1/mcp/servers/missing")).andExpect(status().isNotFound());
  }

  @Test
  @DisplayName("重复创建返回 409（不是 400）")
  void duplicateCreateConflict() throws Exception {
    when(registry.findDefinition("remote-ok"))
        .thenReturn(Optional.of(definition("remote-ok", "https://mcp.example.com/mcp")));

    mvc.perform(
            post("/api/v1/mcp/servers")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"name\":\"remote-ok\",\"transport\":\"streamable_http\","
                        + "\"url\":\"https://mcp.example.com/mcp\",\"connectNow\":false}"))
        .andExpect(status().isConflict());
  }

  @Test
  @DisplayName("超时越界返回 400，不被静默 clamp")
  void timeoutOutOfRangeBadRequest() throws Exception {
    when(registry.findDefinition("remote-ok")).thenReturn(Optional.empty());

    mvc.perform(
            post("/api/v1/mcp/servers")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"name\":\"remote-ok\",\"transport\":\"streamable_http\","
                        + "\"url\":\"https://mcp.example.com/mcp\",\"readTimeoutMs\":1,"
                        + "\"connectNow\":false}"))
        .andExpect(status().isBadRequest());
  }

  @Test
  @DisplayName("列表用 endpointSummary 而非原始 url（query 不外泄）")
  void listHidesUrlQuery() throws Exception {
    when(registry.listDefinitions())
        .thenReturn(
            List.of(definition("remote-ok", "https://mcp.example.com/mcp?api_key=SECRET_SIG")));

    mvc.perform(get("/api/v1/mcp/servers"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data[0].endpointSummary").value("https://mcp.example.com/mcp"))
        .andExpect(
            org.springframework.test.web.servlet.result.MockMvcResultMatchers.content()
                .string(
                    org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("SECRET_SIG"))));
  }

  @Test
  @DisplayName("未认证 401，非管理员 403")
  void authGates() throws Exception {
    when(authorizer.requireAdmin(any()))
        .thenThrow(
            new com.sableos.core.security.UnauthenticatedException("Authentication required"));
    mvc.perform(get("/api/v1/mcp/servers")).andExpect(status().isUnauthorized());

    McpServerRegistry localRegistry = mock(McpServerRegistry.class);
    AccessAuthorizer forbidden = mock(AccessAuthorizer.class);
    when(forbidden.requireAdmin(any())).thenThrow(new ForbiddenException("Access denied"));
    MockMvc forbiddenMvc = buildMvc(localRegistry, mock(Sandbox.class), forbidden);
    forbiddenMvc.perform(get("/api/v1/mcp/servers")).andExpect(status().isForbidden());
  }

  @Test
  @DisplayName("状态视图不泄露凭据明文")
  void noPlaintextLeak() throws Exception {
    when(registry.listStatuses())
        .thenReturn(
            List.of(
                new McpStatusSnapshot(
                    "s",
                    McpTransportType.STREAMABLE_HTTP,
                    true,
                    McpServerSource.DATABASE,
                    "https://h/mcp",
                    CredentialStatus.CONFIGURED,
                    "env:TOKEN",
                    McpServerStatus.UNREACHABLE,
                    0,
                    List.of(),
                    "远端 MCP 认证失败（HTTP 401）",
                    NOW,
                    1L)));

    String body =
        mvc.perform(get("/api/v1/mcp/servers/status"))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();

    assertThat(body).doesNotContain("sk-").doesNotContain("Bearer ");
  }

  private static McpServerDefinition definition(String credentialRef) {
    return new McpServerDefinition(
        "remote-ok",
        McpTransportType.STREAMABLE_HTTP,
        true,
        null,
        Map.of(),
        "https://mcp.internal.example/mcp",
        credentialRef,
        "Authorization",
        "Bearer",
        5000,
        15000,
        McpServerSource.DATABASE,
        "admin-1",
        NOW,
        NOW);
  }

  private static McpServerDefinition definition(String name, String url) {
    return new McpServerDefinition(
        name,
        McpTransportType.STREAMABLE_HTTP,
        true,
        null,
        Map.of(),
        url,
        "env:MCP_TOKEN",
        "Authorization",
        "Bearer",
        5000,
        15000,
        McpServerSource.DATABASE,
        "admin-1",
        NOW,
        NOW);
  }
}
