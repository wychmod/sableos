# 核心契约 — 诊断聚合

## 1. 查询与装配

以下签名由 `sableos-core/com.sableos.core.diagnostics` 提供，Spring 装配在既有 Boot 配置类完成。所有返回列表都是不可变副本。

```java
public final class AgentDiagnosticsService {
  // 空值表示已获授权但 Agent 未登记。
  public Optional<AgentDiagnosticsReport> inspect(Principal actor, String agentName);
}

public interface ProviderDiagnosticsSource {
  Optional<ProviderMetadata> findConfigured(String providerName);
}

public record ProviderMetadata(
    String type, boolean registered, CredentialStatus credentialStatus) {}

public record AgentDiagnosticsReport(
    String agentName, Instant observedAt, ProfileView profile, ProviderView provider,
    List<ToolView> tools, List<SkillView> skills, List<McpView> mcpServers) {}

public record ProfileView(
    String name, String source, DefinitionState definitionState,
    String bodySource, Boolean bodyAvailable, int maxIterations, int maxHistoryTurns) {}

public record ProviderView(
    String name, String model, String type, ProviderConfigState configState,
    CredentialStatus credentialStatus, DependencyStatus dependencyStatus,
    ModelCapability.CapabilitySource capabilitySource) {}

public record ToolView(String name, ToolState state, String ownerServer) {}

public record SkillView(
    String name, String source, SkillState state, String issueCode, String summary) {}

public record McpView(
    String name, McpTransportType transport, McpServerSource source, DependencyStatus status,
    CredentialStatus credentialStatus, Integer loadedToolCount, Instant lastCheckedAt,
    Long configVersion, Boolean stale, String issueCode, String summary) {}
```

`CredentialStatus`、`McpTransportType`、`McpServerSource` 复用 028 值对象。其余枚举、空值与状态语义见 [数据模型](../data-model.md)。`bodyAvailable` 为 `true` 或 `false` 时对应一次有结果的读取检查，无法完成来源检查时为 `null`。

### 1.1 读取顺序

1. 调用 018 `AccessAuthorizer.requireAuthenticated(actor)`。按 `AgentStore.isValidName` 校验目标名，再调用同一授权器的对象鉴权扩展 `requireAgentAdmin(Principal actor, String agentName)`。
2. 读取 `ProfileRegistry.get(agentName)`，为空即返回 `Optional.empty()`。从这份不可变 Profile 采集 Provider、运行设置和声明范围。
3. 从 `AgentStore.resolveWithin("agents/" + agentName)` 获取受控根，再用 `AgentDefinitionFile.locate` 决定当前主定义文件。打开文件前确认真实路径位于该 Agent 目录且目录属于工作区真实 Agent 根，拒绝通过定义文件或目录软链接跨 Agent 或逃逸。复用 `AgentLoader.parse`，经净化的状态用于标记磁盘声明是否已生效。正文按 `ContextLoader` 的规则判断可用性，响应只带逻辑来源。
4. 复用具备同一显式映射的 `ProviderDiagnosticsSource`。无描述 → `UNCONFIGURED`，有描述但未注册实例 → `INVALID`，已注册实例 → `EFFECTIVE`。仅对有效实例调用 020 本地 `ModelCapabilityRegistry.resolve`，输出能力来源枚举。
5. 以 021 `ToolGrant.fromProfile` 调用 `ToolAuthorizationService.resolveScope`。对声明项用 021 裁决的只读路径识别存在性、可用性或授权结果。若一个工具同时进入两个有效集合，报告取 `EAGER`。其余有效项标 `DEFERRED`，不存在、不可用或不允许的项分别标 `MISSING`、`UNAVAILABLE`、`DENIED`。当前调用未进入执行器，诊断查询不写工具调用审计。
6. 在 `ContextLoader` 抽取与运行提示词共用的逐绑定解析，按 Agent 收集摘要。目录和目标依次校验受控相对软链接、真实根边界和 `SKILL.md` 是否可解析。每个绑定失败独立生成问题。只读诊断可返回部分结果，实际提示词仍按原绑定失败规则处理。
7. 以 `Profile.mcpServers()` 和 028 `ownerServerOfTool` 对声明工具的查询结果求并集。对每个已关联服务优先读取 `findStatus`，缺失时才使用 `findDefinition` 提取是否配置与可安全展示的传输类型、来源。原始定义及快照从聚合边界排除。
8. 再读注册表验证 Profile 引用，变更时回到步骤 2 一次。两次都变更时抛 `DiagnosticsSnapshotConflictException`。源文件或依赖局部故障保留状态行，继续处理其余字段项。

### 1.2 对象授权

全局 `ADMIN` 允许查看各 Agent。带非空 `allowedAgents` 的 `ADMIN` 以及 `AGENT_ADMIN` 仅能查看显式列出的 Agent，`AGENT_ADMIN` 的空集合不授予权限。身份和范围由 018 服务端映射提供。仅有运行权限、请求头自报角色、回环访问或能够读取工作区均不构成诊断权限。

### 1.3 安全投影

| 数据 | 报告允许值 |
| --- | --- |
| Profile 来源 | `workspace:agents/<agent>/AGENT.md` 逻辑别名，现场定位仍走大小写兼容的匹配器。 |
| 正文来源 | `workspace:agents/<agent>/AGENT.md#body` 与可用性。 |
| Skill 来源 | `workspace:agents/<agent>/skills/<binding>` 或绑定目录标识，软链接目标路径只用于内部授权。 |
| Provider 和 MCP 凭据 | `CONFIGURED` 或 `MISSING`，`NOT_REQUIRED` 用于无需凭据的类型。`null` 表示没有可验证的观测。 |
| Skill 故障 | `BROKEN_LINK`、`MISSING_SKILL_FILE`、`BINDING_OUTSIDE_ROOT`、`INVALID_SKILL_METADATA`、`BINDING_UNREADABLE`，均映射固定文案。 |
| MCP 故障 | `MCP_UNREACHABLE`、`MCP_CONFIG_MISSING`、`MCP_DISABLED`、`MCP_CREDENTIAL_MISSING`、`MCP_STATUS_UNAVAILABLE`，按来源状态和可见配置态映射固定文案。 |
| 可显示标识 | 展示名称、模型与来源标签前使用 018 `SensitiveDataSanitizer` 净化凭据及控制字符。带 URL、绝对路径或查询参数形态的输入归为固定的已隐藏占位，模型的 `owner/model` 相对名称可按普通标识显示。输出标识至多 160 字符，工作区标签只含受控命名段。日志最终用 `String.replaceAll("[\r\n]", "_")` 净化。 |

报告采用字段白名单映射。MCP 快照的 `loadedToolCount` 原样投影，独立于 Agent 授权工具数。管理日志输出固定事件码、HTTP 状态和 traceId，获准查询可以关联净化后的 Agent 名。序列化与日志验证使用包含假凭据、真实路径形态和 CR/LF 的夹具。
