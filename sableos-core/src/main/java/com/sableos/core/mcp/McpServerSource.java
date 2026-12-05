package com.sableos.core.mcp;

/** MCP 配置来源（028）：用于合并 YAML 基线与数据库动态配置时溯源。 */
public enum McpServerSource {
  /** {@code .sableos/mcp_servers.yaml}。 */
  YAML_FILE,
  /** 数据库 {@code mcp_server_configs}。 */
  DATABASE
}
