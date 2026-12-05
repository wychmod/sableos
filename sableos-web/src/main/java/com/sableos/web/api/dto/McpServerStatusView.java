package com.sableos.web.api.dto;

import com.sableos.core.mcp.McpStatusSnapshot;
import java.time.Instant;
import java.util.List;

/** MCP 服务分服务状态视图（028）：零网络 IO、零凭据明文。 */
public record McpServerStatusView(
    String serverName,
    String transport,
    boolean enabled,
    String source,
    String endpointSummary,
    String credentialStatus,
    String credentialRef,
    String status,
    int loadedToolCount,
    List<String> loadedToolNames,
    String failureSummary,
    Instant lastCheckedAt,
    long configVersion) {

  public McpServerStatusView {
    loadedToolNames = (loadedToolNames == null) ? List.of() : List.copyOf(loadedToolNames);
  }

  public static McpServerStatusView from(McpStatusSnapshot snapshot) {
    return new McpServerStatusView(
        snapshot.serverName(),
        snapshot.transport().name(),
        snapshot.enabled(),
        snapshot.source().name(),
        snapshot.endpointSummary(),
        snapshot.credentialStatus().name(),
        snapshot.credentialRef(),
        snapshot.status().name(),
        snapshot.loadedToolCount(),
        snapshot.loadedToolNames(),
        snapshot.failureSummary(),
        snapshot.lastCheckedAt(),
        snapshot.configVersion());
  }
}
