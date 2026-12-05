package com.sableos.tool.mcp;

import com.sableos.core.mcp.McpTransportType;
import java.util.Map;

/**
 * 一个 MCP server 的配置条目（{@code .sableos/mcp_servers.yaml} 的一条）。
 *
 * <p>028 起扩展支持 {@code streamable_http}：新增 {@code url} / {@code credentialRef} / 认证头 / 超时等可选字段； 保留 4
 * 参构造，既有 stdio YAML 与单测零改动。
 *
 * @param name server 名（日志与点名用）
 * @param transport 传输方式（{@code stdio} / {@code streamable_http}）
 * @param command 启动命令（空白拆分归 {@link McpClientService}；HTTP 时为空）
 * @param env 环境变量（缺省为空 Map）
 * @param url Streamable HTTP 端点（stdio 时为空）
 * @param credentialRef 受控凭据引用（{@code env:} / {@code config:}）
 * @param authHeaderName 认证头名
 * @param authScheme 认证前缀
 * @param enabled 是否启用
 * @param connectTimeoutMs 连接超时
 * @param readTimeoutMs 读取超时
 */
public record McpServerConfig(
    String name,
    String transport,
    String command,
    Map<String, String> env,
    String url,
    String credentialRef,
    String authHeaderName,
    String authScheme,
    boolean enabled,
    int connectTimeoutMs,
    int readTimeoutMs) {

  /** 旧 4 参构造：stdio + 默认超时 + 启用。 */
  public McpServerConfig(String name, String transport, String command, Map<String, String> env) {
    this(
        name, transport, command, env, null, null, "Authorization", "Bearer", true, 10_000, 30_000);
  }

  public McpServerConfig {
    // 防御性拷贝为不可变 Map：env() 返回内部表示不泄露（对齐 NotifyTarget 先例，清 EI_EXPOSE_REP/REP2）
    env = (env == null) ? Map.of() : Map.copyOf(env);
    connectTimeoutMs = connectTimeoutMs > 0 ? connectTimeoutMs : 10_000;
    readTimeoutMs = readTimeoutMs > 0 ? readTimeoutMs : 30_000;
    authHeaderName =
        (authHeaderName == null || authHeaderName.isBlank()) ? "Authorization" : authHeaderName;
    authScheme = (authScheme == null) ? "Bearer" : authScheme;
  }

  /** 解析后的传输类型；无法解析按 stdio（既有默认）。 */
  public McpTransportType transportType() {
    try {
      return McpTransportType.parse(transport);
    } catch (IllegalArgumentException unsupported) {
      return McpTransportType.STDIO;
    }
  }
}
