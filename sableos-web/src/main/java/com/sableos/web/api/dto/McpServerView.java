package com.sableos.web.api.dto;

import com.sableos.core.mcp.McpServerDefinition;
import java.time.Instant;

/** MCP 服务配置视图（028）：只暴露受控凭据引用，<b>零明文</b>。 */
public record McpServerView(
    String name,
    String transport,
    boolean enabled,
    String command,
    String url,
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
        definition.url(),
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
