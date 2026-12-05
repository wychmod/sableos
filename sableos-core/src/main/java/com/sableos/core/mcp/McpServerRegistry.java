package com.sableos.core.mcp;

import java.util.List;
import java.util.Optional;

/**
 * 运行时 MCP 服务注册与状态单一权威源（028）。
 *
 * <p>实现落在 {@code sableos-tool} 的 {@code McpClientService}。031 Agent 配置诊断必须直接注入本接口消费状态，
 * 禁止自建连接或第二套状态表。
 */
public interface McpServerRegistry {

  /** 纯内存只读快照（零网络 IO、零重连）。 */
  List<McpStatusSnapshot> listStatuses();

  /** 按服务名读取纯内存快照（零网络 IO）。 */
  Optional<McpStatusSnapshot> findStatus(String serverName);

  /** 全部已生效服务定义（合并 YAML 与 DATABASE，不含明文凭据）。 */
  List<McpServerDefinition> listDefinitions();

  /** 按名称查询单个服务定义。 */
  Optional<McpServerDefinition> findDefinition(String serverName);

  /** 新增或更新数据库托管的配置；{@code connectNow=false} 时状态保持 UNCHECKED。 */
  McpStatusSnapshot upsertServer(McpServerDefinition definition, boolean connectNow);

  /** 显式重连并刷新单台服务的 tools/list、工具可用性与状态快照。 */
  McpStatusSnapshot refreshServer(String serverName);

  /** 逐服务隔离刷新全部已启用服务，单台失败不阻断其余。 */
  List<McpStatusSnapshot> refreshAll();

  /** 显式断开单台服务连接，并将其归属工具标记为 UNAVAILABLE。 */
  McpStatusSnapshot disconnectServer(String serverName);

  /** 断连、注销归属工具并删除数据库配置。 */
  void removeServer(String serverName);

  /** 反查指定工具名归属的 MCP 服务名（非 MCP 工具返回 empty）。 */
  Optional<String> ownerServerOfTool(String toolName);
}
