package com.sableos.core.mcp;

import java.time.Instant;
import java.util.Map;

/**
 * 一个 MCP 服务的配置定义（028，不可变）。只保存受控凭据引用 {@code credentialRef}，<b>零明文</b>。
 *
 * @param name 全局唯一名
 * @param transport 传输类型
 * @param enabled 是否启用
 * @param command stdio 启动命令（Streamable HTTP 时为空）
 * @param env stdio 环境变量（仅安全配置或引用）
 * @param url Streamable HTTP 端点（stdio 时为空，严禁含 userInfo）
 * @param credentialRef 受控凭据引用（{@code env:XXX} 或 {@code config:XXX}）
 * @param authHeaderName 认证头名
 * @param authScheme 认证前缀（空串表示裸值）
 * @param connectTimeoutMs 连接超时
 * @param readTimeoutMs 读取 / 请求超时
 * @param source 配置来源
 * @param createdBy 创建者
 * @param createdAt 创建时间
 * @param updatedAt 更新时间
 */
public record McpServerDefinition(
    String name,
    McpTransportType transport,
    boolean enabled,
    String command,
    Map<String, String> env,
    String url,
    String credentialRef,
    String authHeaderName,
    String authScheme,
    int connectTimeoutMs,
    int readTimeoutMs,
    McpServerSource source,
    String createdBy,
    Instant createdAt,
    Instant updatedAt) {

  /** 默认连接超时。 */
  public static final int DEFAULT_CONNECT_TIMEOUT_MS = 10_000;

  /** 默认读取超时。 */
  public static final int DEFAULT_READ_TIMEOUT_MS = 30_000;

  /** 默认认证头。 */
  public static final String DEFAULT_AUTH_HEADER = "Authorization";

  /** 默认认证前缀。 */
  public static final String DEFAULT_AUTH_SCHEME = "Bearer";

  public McpServerDefinition {
    env = (env == null) ? Map.of() : Map.copyOf(env);
    authHeaderName =
        (authHeaderName == null || authHeaderName.isBlank()) ? DEFAULT_AUTH_HEADER : authHeaderName;
    authScheme = (authScheme == null) ? DEFAULT_AUTH_SCHEME : authScheme;
    transport = (transport == null) ? McpTransportType.STDIO : transport;
    source = (source == null) ? McpServerSource.DATABASE : source;
  }
}
