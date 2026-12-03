# 数据模型 — Agent 配置和依赖诊断

## 1. 报告与数据来源

一次读取产生一个临时、不可变的报告。报告通过 Agent 名关联已登记 Profile，部署可以在同一工作区管理多个 Agent。原始数据保留在各自的运行时来源。

| 实体 | 主要字段 | 权威来源与约束 |
| --- | --- | --- |
| `AgentDiagnosticsReport` | `agentName`, `observedAt`, `profile`, `provider`, `tools[]`, `skills[]`, `mcpServers[]` | 单请求投影。UTC 观察时间在组装完成时取值。列表按安全标识稳定排序，空列表输出 `[]`。 |
| `ProfileView` | `name`, `source`, `definitionState`, `bodySource`, `bodyAvailable`, `maxIterations`, `maxHistoryTurns` | 同一份已登记 `Profile` 提供运行参数。源定义检查与已登记对象做前置和后置对照。 |
| `ProviderView` | `name`, `model`, `type`, `configState`, `credentialStatus`, `dependencyStatus`, `capabilitySource` | 模型名来自 Profile。协议、登记与凭据状态来自同一显式实例映射的安全投影。能力来源来自 020。 |
| `ToolView` | `name`, `state`, `ownerServer` | 021 默认工具授权范围和逐条声明的裁决。归属来自 028 同一注册表。 |
| `SkillView` | `name`, `source`, `state`, `issueCode`, `summary` | 当前 Agent 的受控相对软链接是唯一绑定来源。解析失败逐条记录。遇到整个目录不可检查时用一条 `name=null` 的目录级问题。 |
| `McpView` | `name`, `transport`, `source`, `status`, `credentialStatus`, `loadedToolCount`, `lastCheckedAt`, `configVersion`, `stale`, `issueCode`, `summary` | 028 的 `McpStatusSnapshot`。无快照时按配置是否存在报告原因，未获得的观察字段保持 `null`。 |

## 2. 配置状态

| 状态 | 适用场景 |
| --- | --- |
| `MATCHES_REGISTERED` | 当前磁盘声明解析结果等于报告中的登记 Profile。正文和 Skill 另行观测。 |
| `PENDING_RELOAD` | 当前磁盘声明可解析且与登记 Profile 不同，报告仍使用登记对象。 |
| `MISSING` | 已登记 Profile 对应的主定义文件暂未找到。 |
| `INVALID` | 解析失败或文件来源违反边界。 |
| `UNKNOWN` | 当前有文件许可或 I/O 错误，无法确认磁盘状态。 |

Provider `configState` 使用 `EFFECTIVE`、`UNCONFIGURED`、`INVALID`。工具状态使用 `EAGER`、`DEFERRED`、`MISSING`、`UNAVAILABLE`、`DENIED`。Skill 明确区分 `EFFECTIVE`、`MISSING`、`INVALID`、`UNKNOWN`，错误细分到断链、缺说明、越界、格式异常或读取失败。

## 3. 依赖状态与时间

| `DependencyStatus` | 条件 |
| --- | --- |
| `AVAILABLE` | MCP 权威快照当前报告可用。 |
| `UNREACHABLE` | MCP 已尝试连接并由快照报告失联。 |
| `UNCONFIGURED` | 缺失或停用的 MCP 配置、MCP 快照报告未配置或实际 Provider 缺少有效实例。 |
| `UNCHECKED` | MCP 快照记录尚未尝试连接，或 Provider 已登记且本路径没有连通性观测。 |
| `UNKNOWN` | MCP 定义存在而可用快照缺失，或来源当前无法给出可信结果。 |

对有观测的 MCP 服务，在 `observedAt - lastCheckedAt >= 5min` 时设置 `stale=true`，原状态与原时间可同时显示。无时间戳时 `stale=null`，没有快照时 `loadedToolCount=null`。已知的零条工具为整数 `0`。Provider 连接状态与配置生效状态分别判断。

## 4. 版本、授权与保留

- `observedAt` 表示本次报告的观察时间。MCP 的 `configVersion` 和 `lastCheckedAt` 仍来自该服务的快照。
- Agent 名经 `AgentStore.isValidName` 校验，读取使用既有相对路径边界。安全来源格式和问题码见 [核心契约](contracts/diagnostics-core.md)。
- 报告在服务端按请求创建。配置及连接状态继续按来源自身的生命周期管理，031 无新增表、列、索引或持久化缓存。
