package com.sableos.web.api;

import com.sableos.core.mcp.CredentialResolver;
import com.sableos.core.mcp.McpServerDefinition;
import com.sableos.core.mcp.McpServerRegistry;
import com.sableos.core.mcp.McpServerSource;
import com.sableos.core.mcp.McpTransportType;
import com.sableos.core.security.Principal;
import com.sableos.core.security.PrincipalContext;
import com.sableos.tool.sandbox.ActionType;
import com.sableos.tool.sandbox.Sandbox;
import com.sableos.tool.sandbox.SandboxAction;
import com.sableos.web.api.dto.McpServerStatusView;
import com.sableos.web.api.dto.McpServerUpsertRequest;
import com.sableos.web.api.dto.McpServerView;
import com.sableos.web.common.ApiResponse;
import com.sableos.web.error.ResourceNotFoundException;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * MCP 服务管理与状态门面（028）。
 *
 * <p>薄门面：018 管理员鉴权（401 / 403）、URL 沙箱预检（403）、凭据引用格式校验（400）与零明文回显都在此收口， 分服务状态由 {@link
 * McpServerRegistry} 纯内存提供。
 */
@RestController
@RequestMapping("/api/v1/mcp/servers")
@Tag(name = "MCP Servers", description = "MCP 服务配置、连接状态与刷新/断连（028）")
@SuppressFBWarnings(
    value = "SPRING_ENDPOINT",
    justification =
        "核心阶段 Web 层无认证是既定前提（技术方案 §7.5）；本组端点自身先过 018 "
            + "AccessAuthorizer.requireAdmin（401 / 403），暴露面另由部署方式兜底。")
public class McpServerAdminApiController {

  private static final Pattern NAME_PATTERN = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_.-]{0,63}");

  /** 认证头名 / scheme 的允许字符与长度上限（防 DB VARCHAR 溢出与本应 400 的 500）。 */
  private static final Pattern HEADER_TOKEN_PATTERN =
      Pattern.compile("[A-Za-z0-9!#$%&'*+.^_`|~-]{1,64}");

  private static final int MAX_HEADER_TOKEN_LENGTH = 64;
  private static final int MIN_CONNECT_TIMEOUT_MS = 500;
  private static final int MAX_CONNECT_TIMEOUT_MS = 60_000;
  private static final int MIN_READ_TIMEOUT_MS = 1_000;
  private static final String HTTP_SCHEME = "http";
  private static final String HTTPS_SCHEME = "https";
  private static final int MAX_READ_TIMEOUT_MS = 300_000;

  private final McpServerRegistry registry;
  private final CredentialResolver credentialResolver;
  private final Sandbox sandbox;
  private final com.sableos.core.security.AccessAuthorizer authorizer;

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：全部参数均为注入的协作者引用（状态权威源 / 凭据解析 / 沙箱 / 授权器），"
              + "本类不返回它们也不暴露其内部集合。撤销条件：新增暴露这些字段的 getter 或 public 字段。")
  public McpServerAdminApiController(
      McpServerRegistry registry,
      CredentialResolver credentialResolver,
      Sandbox sandbox,
      com.sableos.core.security.AccessAuthorizer authorizer) {
    this.registry = registry;
    this.credentialResolver = credentialResolver;
    this.sandbox = sandbox;
    this.authorizer = authorizer;
  }

  /** 列出全部 MCP 服务配置（含来源，零明文凭据）。 */
  @Operation(summary = "列出 MCP 服务配置")
  @GetMapping
  public ApiResponse<List<McpServerView>> list() {
    requireAdmin();
    return ApiResponse.ok(registry.listDefinitions().stream().map(McpServerView::from).toList());
  }

  /** 分服务状态快照（只读，零网络 IO）。 */
  @Operation(summary = "查看 MCP 服务状态")
  @GetMapping("/status")
  public ApiResponse<List<McpServerStatusView>> status() {
    requireAdmin();
    return ApiResponse.ok(registry.listStatuses().stream().map(McpServerStatusView::from).toList());
  }

  /** 新增 MCP 服务配置；可选立即连接。 */
  @Operation(summary = "新增 MCP 服务")
  @PostMapping
  public ApiResponse<McpServerStatusView> create(@RequestBody McpServerUpsertRequest request) {
    Principal principal = requireAdmin();
    McpServerDefinition definition = toDefinition(request, principal);
    if (registry.findDefinition(definition.name()).isPresent()) {
      // 契约：重复创建是 409（不是 400）。
      throw new com.sableos.web.error.ConflictException("MCP 服务已存在: " + definition.name());
    }
    boolean connectNow = request.connectNow() == null || request.connectNow();
    return ApiResponse.ok(McpServerStatusView.from(registry.upsertServer(definition, connectNow)));
  }

  /** 更新 MCP 服务配置并同步连接状态。 */
  @Operation(summary = "更新 MCP 服务")
  @PutMapping("/{name}")
  public ApiResponse<McpServerStatusView> update(
      @PathVariable String name, @RequestBody McpServerUpsertRequest request) {
    Principal principal = requireAdmin();
    if (registry.findDefinition(name).isEmpty()) {
      throw new ResourceNotFoundException("MCP 服务不存在: " + name);
    }
    McpServerDefinition definition = toDefinition(withName(request, name), principal);
    boolean connectNow = request.connectNow() == null || request.connectNow();
    return ApiResponse.ok(McpServerStatusView.from(registry.upsertServer(definition, connectNow)));
  }

  /** 删除 MCP 服务：断连、注销归属工具并删除数据库配置。 */
  @Operation(summary = "删除 MCP 服务")
  @DeleteMapping("/{name}")
  public ApiResponse<Void> delete(@PathVariable String name) {
    requireAdmin();
    if (registry.findDefinition(name).isEmpty()) {
      throw new ResourceNotFoundException("MCP 服务不存在: " + name);
    }
    registry.removeServer(name);
    return ApiResponse.ok(null);
  }

  /** 显式重连并刷新单台服务。 */
  @Operation(summary = "刷新 MCP 服务")
  @PostMapping("/{name}/refresh")
  public ApiResponse<McpServerStatusView> refresh(@PathVariable String name) {
    requireAdmin();
    requireExists(name);
    return ApiResponse.ok(McpServerStatusView.from(registry.refreshServer(name)));
  }

  /** 显式断开单台服务（归属工具标记不可用）。 */
  @Operation(summary = "断开 MCP 服务")
  @PostMapping("/{name}/disconnect")
  public ApiResponse<McpServerStatusView> disconnect(@PathVariable String name) {
    requireAdmin();
    requireExists(name);
    return ApiResponse.ok(McpServerStatusView.from(registry.disconnectServer(name)));
  }

  private void requireExists(String name) {
    if (registry.findDefinition(name).isEmpty()) {
      throw new ResourceNotFoundException("MCP 服务不存在: " + name);
    }
  }

  private Principal requireAdmin() {
    return authorizer.requireAdmin(PrincipalContext.current());
  }

  private static McpServerUpsertRequest withName(McpServerUpsertRequest request, String name) {
    return new McpServerUpsertRequest(
        name,
        request.transport(),
        request.enabled(),
        request.command(),
        request.url(),
        request.credentialRef(),
        request.authHeaderName(),
        request.authScheme(),
        request.connectTimeoutMs(),
        request.readTimeoutMs(),
        request.connectNow());
  }

  private McpServerDefinition toDefinition(McpServerUpsertRequest request, Principal principal) {
    if (request == null) {
      throw new IllegalArgumentException("请求体不能为空");
    }
    // name / credentialRef 是受控标识，只做格式校验；url / command 是功能性配置，绝不能脱敏后落库
    // （否则合法的 ?api_key=xxx 会被改写成 [REDACTED]，服务直接连不上）。
    String name = request.name() == null ? null : request.name().trim();
    if (name == null || !NAME_PATTERN.matcher(name).matches()) {
      throw new IllegalArgumentException("MCP 服务名格式非法");
    }
    McpTransportType transport = McpTransportType.parse(request.transport());
    String credentialRef = request.credentialRef() == null ? null : request.credentialRef().trim();
    if (credentialRef != null
        && !credentialRef.isBlank()
        && !credentialResolver.isValidReference(credentialRef)) {
      throw new IllegalArgumentException("credentialRef 必须是受控引用（env: 或 config: 前缀），拒绝明文密钥");
    }
    String url = request.url() == null ? null : request.url().trim();
    String command = request.command() == null ? null : request.command().trim();
    String authHeaderName = requireHeaderToken(request.authHeaderName(), "authHeaderName");
    String authScheme = requireHeaderToken(request.authScheme(), "authScheme");
    if (transport == McpTransportType.STREAMABLE_HTTP) {
      validateRemoteUrl(url);
      command = null;
    } else {
      if (command == null || command.isBlank()) {
        throw new IllegalArgumentException("stdio 服务必须提供 command");
      }
      url = null;
      credentialRef = null;
    }
    int connectTimeout =
        requireTimeout(
            request.connectTimeoutMs(), 10_000, MIN_CONNECT_TIMEOUT_MS, MAX_CONNECT_TIMEOUT_MS);
    int readTimeout =
        requireTimeout(request.readTimeoutMs(), 30_000, MIN_READ_TIMEOUT_MS, MAX_READ_TIMEOUT_MS);
    Instant now = Instant.now();
    return new McpServerDefinition(
        name,
        transport,
        request.enabled() == null || request.enabled(),
        command,
        java.util.Map.of(),
        url,
        credentialRef,
        authHeaderName,
        authScheme,
        connectTimeout,
        readTimeout,
        McpServerSource.DATABASE,
        principal == null ? "" : principal.id(),
        now,
        now);
  }

  /** 认证头名 / scheme 只允许安全字符且长度受控；超长会在 DB 的 VARCHAR 上溢出成 500。 */
  private static String requireHeaderToken(String value, String field) {
    if (value == null || value.isBlank()) {
      return value;
    }
    String trimmed = value.trim();
    if (trimmed.length() > MAX_HEADER_TOKEN_LENGTH
        || !HEADER_TOKEN_PATTERN.matcher(trimmed).matches()) {
      throw new IllegalArgumentException(field + " 含非法字符或超长");
    }
    return trimmed;
  }

  /** 超时越界是调用方错误，必须 400，而不是静默 clamp 成另一个值。 */
  private static int requireTimeout(Integer value, int fallback, int min, int max) {
    if (value == null) {
      return fallback;
    }
    if (value < min || value > max) {
      throw new IllegalArgumentException("超时必须在 " + min + " ~ " + max + " ms 之间");
    }
    return value;
  }

  /** 远端 URL：必须 http(s)、有 host、无 userInfo，且过沙箱域名白名单。 */
  @SuppressFBWarnings(
      value = "IMPROPER_UNICODE",
      justification =
          "确认误报：只把 URL scheme 与 http / https 两个 ASCII 字面量做忽略大小写比较，"
              + "不用于权限或路径判定；域名白名单由 Sandbox 强制校验。撤销条件：改用归一化结果做权限比较。")
  private void validateRemoteUrl(String url) {
    if (url == null || url.isBlank()) {
      throw new IllegalArgumentException("streamable_http 服务必须提供 url");
    }
    URI uri;
    try {
      uri = URI.create(url);
    } catch (IllegalArgumentException malformed) {
      throw new IllegalArgumentException("url 格式非法");
    }
    String scheme = uri.getScheme();
    boolean httpScheme = HTTP_SCHEME.equalsIgnoreCase(scheme);
    boolean httpsScheme = HTTPS_SCHEME.equalsIgnoreCase(scheme);
    if (!httpScheme && !httpsScheme) {
      throw new IllegalArgumentException("url 必须为 http 或 https");
    }
    if (uri.getHost() == null || uri.getHost().isBlank()) {
      throw new IllegalArgumentException("url 缺少合法主机名");
    }
    if (uri.getUserInfo() != null) {
      throw new IllegalArgumentException("url 严禁包含 userInfo 凭据");
    }
    // 保存即过沙箱：不在部署者允许连接范围 → 403（SandboxViolationException）。
    sandbox.enforce(new SandboxAction(ActionType.HTTP_REQUEST, url));
  }
}
