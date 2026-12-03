# Data Model: 工具按需发现、授权与只读并行（021）

> **无新增 Flyway 迁移，无新增数据库表**（跨特性基线第 2 节）。持久化审计完全复用 018（`V8__runs_and_audit_run_id.sql`）已扩展的 `tool_invocations` 表；其余实体均为 `sableos-core` 内存运行态领域模型与 `AGENT.md` frontmatter 可选配置模型。

## 1. 运行态领域模型（`com.sableos.core.tool` 与 `com.sableos.core.profile`）

### 1.1 `SideEffectClass`（枚举）

| 枚举值 | 语义 | 是否允许并行 |
| --- | --- | --- |
| `READ_ONLY` | 纯只读动作，不修改本地文件、会话状态、长期记忆或远端业务状态 | 仅当 `readOnly=true && parallelizable=true` 时允许 |
| `WRITE` | 修改本地文件、执行外部进程、写会话状态/长期记忆、发起非幂等 HTTP POST 或人工交互 | 禁止（串行屏障） |
| `EXTERNAL_NOTIFY` | 对外发送消息/告警/Webhook 通知 | 禁止（串行屏障） |
| `UNKNOWN` | 未声明、未知来源或外部 MCP 默认类别 | 禁止（保守串行屏障） |

### 1.2 `ToolExecutionAttributes`（不可变值对象）

```java
public record ToolExecutionAttributes(
    boolean readOnly,
    boolean parallelizable,
    SideEffectClass sideEffectClass)
```

- **构造不变量**：
  - `sideEffectClass` 不可为 `null`。
  - 若 `parallelizable == true`，则必须同时满足 `readOnly == true && sideEffectClass == SideEffectClass.READ_ONLY`；否则抛出 `IllegalArgumentException`。
  - 若 `readOnly == true`，则 `sideEffectClass` 必须为 `SideEffectClass.READ_ONLY`；否则抛出 `IllegalArgumentException`。
- **预置常量**：
  - `DEFAULT_UNKNOWN = new ToolExecutionAttributes(false, false, SideEffectClass.UNKNOWN)`
  - `READ_ONLY_PARALLEL = new ToolExecutionAttributes(true, true, SideEffectClass.READ_ONLY)`
  - `READ_ONLY_SERIAL = new ToolExecutionAttributes(true, false, SideEffectClass.READ_ONLY)`
  - `WRITE_SERIAL = new ToolExecutionAttributes(false, false, SideEffectClass.WRITE)`
  - `EXTERNAL_NOTIFY_SERIAL = new ToolExecutionAttributes(false, false, SideEffectClass.EXTERNAL_NOTIFY)`
- **辅助方法**：`boolean isParallelReadOnly()` 等价于 `readOnly && parallelizable && sideEffectClass == SideEffectClass.READ_ONLY`。

### 1.3 `ToolGrant`（单次运行授权）

```java
public record ToolGrant(
    Set<String> directTools,
    Set<String> delegatableTools,
    Set<String> discoverableCatalog,
    Set<String> revokedTools)
```

| 字段 | 类型 | 说明与不变量 |
| --- | --- | --- |
| `directTools` | `Set<String>`（不可变副本） | 本次运行允许**直接执行**的工具名集合（`null` 归一化为 `Set.of()`） |
| `delegatableTools` | `Set<String>`（不可变副本） | 本次运行允许**委派给子代理**（023）的工具名集合；**永不参与**当前运行的直调并集 |
| `discoverableCatalog` | `Set<String>`（不可变副本） | 本次运行允许经 `discover_tools` 检索的候选集合；实际可发现集仍须与 `Profile` 延迟目录、`directTools` 及注册表可用性求交 |
| `revokedTools` | `Set<String>`（不可变副本） | 已在运行期被显式撤销的工具名集合；优先于 `directTools` 与 `discoverableCatalog` 生效 |

- **语义规则**：
  - `ToolGrant.fromProfile(Profile profile)`：默认授权——`directTools` 等于 `profile.allDeclaredTools()`，`delegatableTools` 为空集，`discoverableCatalog` 等于 `profile.toolDiscovery().deferredTools()`，`revokedTools` 为空集。
  - `ToolGrant.narrowDirect(Set<String> allowedSubset)`：返回新 `ToolGrant`，`directTools = this.directTools ∩ allowedSubset`，`discoverableCatalog = this.discoverableCatalog ∩ allowedSubset`，保证授权只缩不扩。
  - `ToolGrant.revoke(String toolName)`：返回新 `ToolGrant`，将 `toolName` 加入 `revokedTools`（执行期命中时返回精确拒绝码 `TOOL_REVOKED`）。

### 1.4 `EffectiveToolScope`（实时有效工具范围）

```java
public record EffectiveToolScope(
    String profileName,
    boolean discoveryEnabled,
    Set<String> eagerExecutableTools,
    Set<String> deferredExecutableTools,
    Set<String> allDirectExecutableTools)
```

- **派生公式**：
  - `profileEager = profile.tools()`
  - `profileDeferred = profile.toolDiscovery().enabled() ? profile.toolDiscovery().deferredTools() : List.of()`
  - `profileDeclared = profileEager ∪ profileDeferred ∪ (discoveryEnabled ? {"discover_tools"} : ∅)`
  - `activeGrantDirect = grant.directTools() \ grant.revokedTools()`
  - `allDirectExecutableTools = { t ∈ profileDeclared | t ∈ activeGrantDirect ∧ catalog.isAvailable(t) }`
  - `eagerExecutableTools = { t ∈ profileEager | t ∈ allDirectExecutableTools }`（另在 `discoveryEnabled` 且 `discover_tools ∈ allDirectExecutableTools` 时包含 `discover_tools`）
  - `deferredExecutableTools = { t ∈ profileDeferred | t ∈ allDirectExecutableTools ∧ t ∈ grant.discoverableCatalog() }`
- **生命周期**：非长驻缓存，每次构造提示词与每次工具正式执行前实时求值，保证运行期撤权与工具下线即时生效。

### 1.5 `SessionToolDiscoveryState`（单会话发现状态）

```text
SessionToolDiscoveryState (singleton bean, 内存态)
└── discoveredBySession: ConcurrentHashMap<String, LinkedHashSet-backed synchronized-free Set / ConcurrentHashMap.KeySetView<String, Boolean>>
```

| 成员 / 操作 | 说明与约束 |
| --- | --- |
| `Set<String> discoveredTools(String sessionId)` | 返回该会话已发现工具名的不可变快照；未知会话返回 `Set.of()` |
| `Set<String> markDiscovered(String sessionId, Collection<String> toolNames)` | 仅向 `sessionId` 对应集合追加工具名，返回本次新增集合；对其他会话零影响 |
| `void clear(String sessionId)` | 会话归档/重置时清理内存条目，防止无界增长 |
| `int activeSessionCount()` | 诊断/测试观测用 |

- **隔离与安全不变量**：
  1. 按 `sessionId` 强隔离：同一 Profile 下的会话 A 与会话 B 互不可见。
  2. 只控制**可见性**：`PromptBuilder` 在生成下一轮 `availableTools` 时，始终计算 `discoveredTools(sessionId) ∩ effectiveScope.deferredExecutableTools()`；若某工具随后被撤权或下线，即便仍在 `discoveredTools(sessionId)` 中，既不会继续发给模型，也不会通过 `ToolExecutor` 执行期检查。
  3. 无 `synchronized` 阻塞：全部基于 `ConcurrentHashMap`，满足 JDK 21 虚拟线程约束。
  4. 容量防护：单会话最多记录 `MAX_DISCOVERED_PER_SESSION = 256` 个工具名；总会话桶采用上限保护（如 LRU / 最大 10_000 会话），避免长期运行内存泄漏。

### 1.6 `ToolBatchPlan`（单轮批次执行计划）

```java
public record ToolBatchPlan(List<Step> steps) {
  public sealed interface Step permits ParallelBatch, SerialStep {}
  public record ParallelBatch(List<IndexedCall> calls) implements Step {}
  public record SerialStep(IndexedCall call) implements Step {}
  public record IndexedCall(int originalIndex, ToolCallRequest request) {}
}
```

- **不变量**：
  - 所有 `IndexedCall.originalIndex` 严格按 `0, 1, ..., n - 1` 递增覆盖本轮 `response.toolCalls()`，无遗漏、无重排、无重复。
  - `ParallelBatch.calls` 长度必 ≥ 2，且其中每一项在规划时刻均满足 `tool != null && catalog.isAvailable(name) && tool.executionAttributes().isParallelReadOnly()`。
  - 任何非只读、不可并行、类别未知、未注册或不可用的调用一律落入 `SerialStep`，并在其前后形成天然执行屏障（前一批彻底结束后本步才启动，本步彻底结束后下一批才启动）。
  - 单个孤立的只读调用同样归入 `SerialStep`，避免无意义的虚拟线程创建。

## 2. Profile Frontmatter 扩展（`AGENT.md`）

在既有 `Profile` record 末尾新增可选配置段 `ToolDiscoveryConfig`（保留既有 10 参构造器委托默认 `DISABLED`）：

```yaml
---
name: research-agent
description: 按需发现大量 MCP 工具的调研助手
provider:
  name: deepseek
  model: deepseek-chat
tools:
  - read_file
  - grep
tool_discovery:            # 可选；省略或 enabled: false 时保持既有行为（FR-004）
  enabled: true
  deferred_tools:          # 可选列表；仅在 enabled: true 时作为按需发现的授权目录
    - mcp_wiki_search
    - mcp_jira_read
    - web_fetch
settings:
  max_iterations: 10
  max_history_turns: 20
---
```

**校验规则（`AgentLoader`）**：
- `tool_discovery` 缺省时：`ToolDiscoveryConfig.DISABLED`（`enabled=false, deferredTools=List.of()`）。
- `tool_discovery.enabled` 缺省或为 `false` 时：视为未启用发现；`deferred_tools` 若存在则忽略（不改变既有 `profile.tools()` 顺序与可见性）。
- `tool_discovery.enabled == true` 时：
  - `deferred_tools` 去重并过滤空白项，保持声明顺序；
  - 若某工具名同时出现在 `tools` 与 `deferred_tools`，以 `tools`（常用直发）优先，不重复发送两次 schema；
  - `AgentLoader.warnUnknownTools` 同时对 `deferred_tools` 输出未注册告警（与既有 `tools` 同口径：仅 WARN、不拒加载，因为 MCP 工具可能在 Agent 加载后注册）。

## 3. 审计表映射（复用 018 V8 `tool_invocations`）

本特性**不新增 Flyway 迁移脚本**，直接落入 `V2__tool_invocations.sql` + `V8__runs_and_audit_run_id.sql` 定义的 `tool_invocations` 表：

| 列名 | SQLite / PostgreSQL 类型 | 021 写入口径 |
| --- | --- | --- |
| `id` | `INTEGER PK` / `BIGSERIAL PK` | 自增主键 |
| `session_id` | `TEXT` / `VARCHAR(255)` NOT NULL | 当前会话 ID |
| `run_id` | `TEXT` / `VARCHAR(64)`（V8 新增） | 018 当前运行 ID（取自 `RunContext`，无运行上下文时 `null`） |
| `tool_call_id` | `TEXT` / `VARCHAR(128)`（V8 新增） | `ToolCallRequest.id()`（与 018 `TOOL_STARTED`/`TOOL_FINISHED` 及 020 消息精确对账） |
| `tool_name` | `TEXT` / `VARCHAR(128)` NOT NULL | 模型请求的原始工具名（即使未注册或被拒也原样记录） |
| `input_json` | `TEXT` | 入参原始 JSON |
| `result_json` | `TEXT` | 成功时的结果内容；失败或 `DENIED` 时恒为 `null` |
| `success` | `INTEGER` / `BOOLEAN` NOT NULL | 成功为 `true`/`1`；拒绝、参数错、沙箱拦截、执行异常均为 `false`/`0` |
| `error_message` | `TEXT` | 失败/拒绝原因；授权拒绝统一带结构化前缀 `[DENIED:<ToolDenialReason>] ...`；沙箱拦截保持 `工具执行异常：<SandboxViolationException.getMessage()>` |
| `execution_mode` | `TEXT` / `VARCHAR(32)`（V8 新增） | `REAL`（通过授权进入工具，含成功/参数错/沙箱拦截/运行异常）、`DENIED`（授权交集或可用性拒绝，零工具进入）、`SIMULATED`（030 试跑）、`SKIPPED`（显式跳过策略） |
| `duration_ms` | `INTEGER` / `BIGINT` NOT NULL | 本次调用耗时（毫秒，不含审计写库） |
| `trace_id` | `TEXT` / `VARCHAR(64)` | 当前线程 `TraceContext.traceId()`（并行虚拟线程经 `RuntimeContextSnapshot` 显式传播，与主运行一致） |
| `created_at` | `INTEGER` / `TIMESTAMPTZ` NOT NULL | 写入时间戳 |

## 4. 状态流转图

### 4.1 单次工具调用裁决与执行状态机

```mermaid
stateDiagram-v2
    [*] --> GateCheck : 轮到该调用
    GateCheck --> AbortedNotStarted : 已取消或预算耗尽(启动数=0)
    GateCheck --> AuthzCheck : 门禁放行
    AuthzCheck --> DeniedAudited : 未注册/缺Profile/缺Grant/已撤权/不可用\n(execution_mode=DENIED, 副作用=0)
    AuthzCheck --> ArgParse : 授权交集与可用性通过
    ArgParse --> FailedAudited : JSON非法\n(execution_mode=REAL)
    ArgParse --> ToolExecute : 入参合法
    ToolExecute --> SandboxDeniedAudited : WhitelistSandbox.enforce 抛异常\n(execution_mode=REAL, 涉外动作=0)
    ToolExecute --> FailedAudited : 工具运行异常/返回failure\n(execution_mode=REAL)
    ToolExecute --> SucceededAudited : 工具返回success\n(execution_mode=REAL)
```

### 4.2 按需发现与权限撤销联动

```mermaid
stateDiagram-v2
    [*] --> Hidden : 工具在 deferred_tools 且获准
    Hidden --> VisibleInSession : 当前会话调用 discover_tools 命中\n(仅影响本 sessionId)
    VisibleInSession --> Hidden : 会话清理/重建
    VisibleInSession --> RevokedBlocked : 运行期撤权或工具不可用\n(下一轮自动不可见 + 执行期 DENIED)
    Hidden --> RevokedBlocked : 运行期撤权或工具不可用\n(discover_tools 不返回 + 执行期 DENIED)
```
