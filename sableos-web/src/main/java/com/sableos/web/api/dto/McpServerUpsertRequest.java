package com.sableos.web.api.dto;

/** MCP 服务新增 / 更新请求（028）。 */
public record McpServerUpsertRequest(
    String name,
    String transport,
    Boolean enabled,
    String command,
    String url,
    String credentialRef,
    String authHeaderName,
    String authScheme,
    Integer connectTimeoutMs,
    Integer readTimeoutMs,
    Boolean connectNow) {}
