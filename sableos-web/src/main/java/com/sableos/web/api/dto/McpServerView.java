package com.sableos.web.api.dto;

import com.sableos.core.mcp.McpServerDefinition;
import java.time.Instant;

/**
 * MCP 服务配置视图（028）：只暴露受控凭据引用与<b>安全端点摘要</b>，零明文密钥。
 *
 * <p>{@code endpointSummary} 而非原始 {@code url}：URL 的 query 常带签名或短期 token，回显即泄露。
 */
public record McpServerView(
    String name,
    String transport,
    boolean enabled,
    String command,
    String endpointSummary,
    String credentialRef,
    String authHeaderName,
    String authScheme,
    int connectTimeoutMs,
    int readTimeoutMs,
    String source,
    String createdBy,
    Instant createdAt,
    Instant updatedAt) {

  public static McpServerView from(McpServerDefinition definition) {
    return new McpServerView(
        definition.name(),
        definition.transport().name(),
        definition.enabled(),
        definition.command(),
        com.sableos.tool.mcp.McpClientService.endpointSummary(definition),
        definition.credentialRef(),
        definition.authHeaderName(),
        definition.authScheme(),
        definition.connectTimeoutMs(),
        definition.readTimeoutMs(),
        definition.source().name(),
        definition.createdBy(),
        definition.createdAt(),
        definition.updatedAt());
  }
}
