package com.sableos.core.mcp;

import java.util.List;
import java.util.Optional;

/** MCP 服务配置持久化端口（028）。实现落在 {@code sableos-storage} 的 {@code JpaMcpServerConfigStore}。 */
public interface McpServerConfigStore {

  List<McpServerDefinition> listAll();

  Optional<McpServerDefinition> findByName(String name);

  McpServerDefinition save(McpServerDefinition definition);

  boolean deleteByName(String name);
}
