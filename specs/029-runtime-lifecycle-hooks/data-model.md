# Data Model: 生命周期 Hook（`029-runtime-lifecycle-hooks`）

> 定义 `hook_rules` 与 `hook_executions` 两张持久化表（Flyway `V17__hook_rules_and_executions.sql` 双轨 DDL）、领域实体关系、状态流转与校验规则。表结构唯一权威为 Flyway 迁移脚本，`ddl-auto=none`。

---

## 1. 实体关系图（ER Overview）

```mermaid
erDiagram
    hook_rules {
        string id PK
        string name UK
        string hook_point
        int priority
        boolean enabled
        string scope_profiles_json
        string scope_tools_json
        string allowed_input_fields_json
        string action_type
        string action_config_json
        boolean allow_external_side_effect
        int timeout_ms
        string created_by
        string updated_by
        timestamp created_at
        timestamp updated_at
    }

    hook_executions {
        long id PK
        string hook_id
        string hook_name
        string hook_point
        string action_type
        string event_id
        string run_id
        string session_id
        string tool_call_id
        string tool_name
        string profile_name
        string run_mode
        int execution_order
        string decision
        string status
        string execution_mode
        string reason
        string input_summary_json
        long duration_ms
        string trace_id
        timestamp created_at
        timestamp finished_at
    }

    runs {
        string run_id PK
    }

    tool_invocations {
        long id PK
        string run_id
        string tool_call_id
    }

    hook_rules ||--o{ hook_executions : "logical ref (no cascade delete)"
    runs ||--o{ hook_executions : "run_id"
    tool_invocations ||--o{ hook_executions : "run_id + tool_call_id"
```

> **设计说明（无级联删除外键）**：`hook_executions.hook_id` 故意不建 `FOREIGN KEY ... ON DELETE CASCADE`，而是与 `hook_name` 一同快照保留。管理员删除一条 Hook 规则后，其历史阻断、超时或外发审计记录必须永久可查（宪法 VI）。

---

## 2. 核心实体与字段语义

### 2.1 `HookRule`（表：`hook_rules`）

| 字段（Java / DB） | 类型 | 必填 | 默认值 | 说明与校验 |
| --- | --- | --- | --- | --- |
| `id` / `id` | `String` / `TEXT` / `VARCHAR(64)` | 是 | `hk_<ulid/uuid>` | 全局唯一规则标识；新建时服务端生成或允许受控 `[A-Za-z0-9._-]{1,64}` |
| `name` / `name` | `String` / `TEXT` / `VARCHAR(128)` | 是 | — | 唯一规则名；`^[A-Za-z0-9._-]{1,128}$`，冲突返回 `409` |
| `description` / `description` | `String` / `TEXT` | 否 | `null` | 人类可读说明，≤ `1000` 字符 |
| `hookPoint` / `hook_point` | `HookPoint` | 是 | — | `PRE_TOOL` \| `POST_TOOL` \| `RUN_END` |
| `priority` / `priority` | `int` | 是 | `100` | 执行顺序权重，范围 `[0, 10000]`，值越小越先执行；同值按 `(createdAt ASC, id ASC)` 排定 |
| `enabled` / `enabled` | `boolean` | 是 | `true` | 启停开关；`false` 时不参与匹配 |
| `scopeProfiles` / `scope_profiles_json` | `List<String>`（JSON 数组） | 是 | `[]` | 适用 Agent Profile 名称列表；空数组 `[]` 表示匹配全部 Profile |
| `scopeTools` / `scope_tools_json` | `List<String>`（JSON 数组） | 是 | `[]` | 适用工具名称列表；仅 `PRE_TOOL` / `POST_TOOL` 可非空（空数组 `[]` 表示匹配全部工具）；`RUN_END` 必须为 `[]` |
| `allowedInputFields` / `allowed_input_fields_json` | `List<String>`（JSON 数组） | 是 | `[]` | 显式声明允许投影进 `HookContext.projectedArguments` 的参数字段名白名单；空数组表示仅提供安全键名与摘要预览，不暴露字段值；禁止包含敏感键名或 `_` 开头内部键 |
| `actionType` / `action_type` | `HookActionType` | 是 | — | `RULE_VALIDATE`（仅 `PRE_TOOL`）\| `AUDIT_LOG`（三节点）\| `NOTIFY_CHANNEL`（仅 `POST_TOOL` / `RUN_END`） |
| `actionConfig` / `action_config_json` | `Map<String, Object>`（JSON 对象） | 是 | `{}` | 动作专属配置（见 §2.2 校验 Schema）；禁止在配置中存放明文密钥，敏感配置改走全局渠道注册表 |
| `allowExternalSideEffect` / `allow_external_side_effect` | `boolean` | 是 | `false` | 外部副作用显式确认开关；当 `actionType == NOTIFY_CHANNEL` 时**必须为 `true`**，否则 `400` 拒绝 |
| `timeoutMs` / `timeout_ms` | `int` | 是 | `2000` / `3000` | 单次执行超时上限（毫秒）；`100 <= timeoutMs <= maxCap(hookPoint)` |
| `createdBy` / `created_by` | `String` | 是 | — | 创建者可信 `Principal.id()` |
| `updatedBy` / `updated_by` | `String` | 是 | — | 最后更新者可信 `Principal.id()` |
| `createdAt` / `created_at` | `Instant` | 是 | 当前时刻 | SQLite `INTEGER`（毫秒），PG `TIMESTAMPTZ` |
| `updatedAt` / `updated_at` | `Instant` | 是 | 当前时刻 | SQLite `INTEGER`（毫秒），PG `TIMESTAMPTZ` |

### 2.2 `action_config_json` 各动作类型 Schema

1. **`RULE_VALIDATE`**（仅 `PRE_TOOL`）：
   ```json
   {
     "requiredFields": ["path"],
     "forbiddenFields": ["force"],
     "fieldAllowlist": {
       "env": ["staging", "dev"]
     },
     "fieldDenylist": {
       "channel": ["prod-all"]
     },
     "argumentRegexAllow": {
       "path": "^/workspace/[A-Za-z0-9._/-]+$"
     },
     "argumentRegexDeny": {
       "command": "(rm\\s+-rf|shutdown)"
     },
     "maxArgumentChars": 4096,
     "denyMessage": "违反部署合规策略：禁止访问生产渠道"
   }
   ```
   - 校验规则：
     - 至少声明一项校验条件（不能全空无操作，除非显式 `"defaultDecision": "ALLOW"` 或 `"DENY"` 用于测试/开关规则）；
     - 凡引用具体参数字段（`fieldAllowlist` / `fieldDenylist` / `argumentRegexAllow` / `argumentRegexDeny`），该字段必须在 `allowedInputFields` 中声明（防止规则尝试读取未获准投影的字段）；
     - 每个正则长度 ≤ `512` 字符且可由 `Pattern.compile` 合法编译；正则条目总数 ≤ `16`；
     - `denyMessage` ≤ `240` 字符。

2. **`AUDIT_LOG`**（`PRE_TOOL` / `POST_TOOL` / `RUN_END`）：
   ```json
   {
     "loggerCategory": "sableos.hook.audit",
     "level": "INFO",
     "tag": "ops-compliance"
   }
   ```
   - 校验规则：`loggerCategory` 匹配 `^[A-Za-z0-9._-]{1,128}$`；`level` 仅限 `INFO` \| `WARN`；`tag` 匹配 `^[A-Za-z0-9._-]{1,64}$`。

3. **`NOTIFY_CHANNEL`**（仅 `POST_TOOL` / `RUN_END`，要求 `allowExternalSideEffect=true`）：
   ```json
   {
     "channelName": "ops-alerts",
     "onlyOnFailure": false,
     "titlePrefix": "[SableOS Hook]"
   }
   ```
   - 校验规则：`channelName` 必填，匹配 `^[A-Za-z0-9._-]{1,128}$`（执行期从 `NotifyChannelStore` 动态解析并先过 `WhitelistSandbox.enforce(HTTP_REQUEST, url)`）；`onlyOnFailure` 布尔可选（默认 `false`；为 `true` 时仅在工具失败或非 `COMPLETED` 终态时发送，否则记 `SKIPPED`）；`titlePrefix` 可选，≤ `64` 字符。

---

### 2.3 `HookExecutionRecord`（表：`hook_executions`）

| 字段（Java / DB） | 类型 | 必填 | 说明 |
| --- | --- | --- | --- |
| `id` / `id` | `Long` | 是 | 自增主键 |
| `hookId` / `hook_id` | `String` | 是 | 规则 ID（快照） |
| `hookName` / `hook_name` | `String` | 是 | 规则名（快照） |
| `hookPoint` / `hook_point` | `HookPoint` | 是 | `PRE_TOOL` \| `POST_TOOL` \| `RUN_END` |
| `actionType` / `action_type` | `HookActionType` | 是 | `RULE_VALIDATE` \| `AUDIT_LOG` \| `NOTIFY_CHANNEL` |
| `eventId` / `event_id` | `String` | 是 | 稳定事件标识；与 `hook_id` 构成唯一去重键 `UNIQUE (hook_id, event_id)` |
| `runId` / `run_id` | `String` | 否 | 关联 018 `runs.run_id`（新链路必填，旧直调单测允许为 `null`） |
| `sessionId` / `session_id` | `String` | 是 | 关联会话 ID |
| `toolCallId` / `tool_call_id` | `String` | 否 | `PRE_TOOL` / `POST_TOOL` 必填，与 `tool_invocations.tool_call_id` 严格一致；`RUN_END` 为 `null` |
| `toolName` / `tool_name` | `String` | 否 | 工具名；`RUN_END` 为 `null` |
| `profileName` / `profile_name` | `String` | 是 | 当前运行的 Agent Profile 名称 |
| `runMode` / `run_mode` | `RunMode` | 是 | `NORMAL` \| `PREFLIGHT` |
| `executionOrder` / `execution_order` | `int` | 是 | 本次事件中按优先级排序的 1-based 执行序号 |
| `decision` / `decision` | `HookDecision` | 否 | `PRE_TOOL` 产生 `ALLOW` 或 `DENY`（失败/超时/缺失决定收敛为 `DENY`）；`POST_TOOL` / `RUN_END` 为 `null` |
| `status` / `status` | `HookExecutionStatus` | 是 | 详见 §3 状态枚举 |
| `executionMode` / `execution_mode` | `HookExecutionMode` | 是 | `REAL` \| `SIMULATED` \| `SKIPPED`（对齐 030 报告统计） |
| `reason` / `reason` | `String` | 否 | 经脱敏与 CRLF 净化后的原因说明（≤ `500` 字符） |
| `inputSummaryJson` / `input_summary_json` | `String` | 否 | 实际传给 Hook 的已净化 `HookContext` 摘要 JSON（≤ `4096` 字符） |
| `durationMs` / `duration_ms` | `long` | 是 | 单次 Hook 执行耗时（毫秒） |
| `traceId` / `trace_id` | `String` | 否 | W3C 32 位小写 hex `traceId`（取自 `TraceContext`） |
| `createdAt` / `created_at` | `Instant` | 是 | 占坑开始时刻 |
| `finishedAt` / `finished_at` | `Instant` | 否 | 收尾完成时刻 |

---

## 3. 执行状态枚举与状态机

### 3.1 `HookExecutionStatus`

| 状态 | 适用节点 | `PRE_TOOL` 等效决策 | 语义 |
| --- | --- | --- | --- |
| `RUNNING` | 全部（占坑中间态） | — | `tryClaim` 插入成功，动作尚未收尾；进程异常中断后可用于对账识别 |
| `SUCCEEDED` | 全部 | `ALLOW`（`PRE_TOOL`） / `null`（后置） | Hook 正常执行完成；`PRE_TOOL` 下表示显式允许继续 |
| `DENIED` | 仅 `PRE_TOOL` | `DENY` | 前置规则显式拒绝该工具调用 |
| `FAILED` | 全部 | `DENY`（fail-closed） | Hook 处理器抛出异常、渠道不存在或并发配额耗尽 |
| `TIMEOUT` | 全部 | `DENY`（fail-closed） | 超出 `min(rule.timeoutMs, globalCap)` 被强行中断 |
| `INVALID_DECISION` | 仅 `PRE_TOOL` | `DENY`（fail-closed） | 前置处理器返回 `null` 或无法识别的决定 |
| `SANDBOX_DENIED` | `POST_TOOL` / `RUN_END` | — | `NOTIFY_CHANNEL` 目标 URL 未通过 `WhitelistSandbox.enforce(HTTP_REQUEST, url)` |
| `SIMULATED` | `POST_TOOL` / `RUN_END` | — | `RunMode.PREFLIGHT` 下外发型 Hook 已按试跑策略模拟，正式渠道零投递 |
| `SKIPPED` | `POST_TOOL` / `RUN_END` | — | `RunMode.PREFLIGHT` 跳过策略，或 `onlyOnFailure=true` 且原动作成功 |

### 3.2 单条记录状态流转

```mermaid
stateDiagram-v2
    [*] --> RUNNING : tryClaim(hook_id, event_id) 唯一约束插入成功
    RUNNING --> SUCCEEDED : 动作成功（PRE_TOOL=ALLOW）
    RUNNING --> DENIED : PRE_TOOL 规则显式拒绝
    RUNNING --> TIMEOUT : 超过 timeoutMs 被取消中断
    RUNNING --> FAILED : 异常 / 渠道缺失 / 配额耗尽
    RUNNING --> INVALID_DECISION : PRE_TOOL 返回 null 或非法决定
    RUNNING --> SANDBOX_DENIED : WhitelistSandbox.enforce 拒绝外发 URL
    RUNNING --> SIMULATED : PREFLIGHT 模式模拟外发
    RUNNING --> SKIPPED : PREFLIGHT 跳过 / 条件不触发
```

> 重复投递相同 `(hook_id, event_id)` 时：`tryClaim` 命中唯一约束冲突，**不创建新行、不执行处理器、不覆盖原终态**，直接返回 `deduplicated=true`。

---

## 4. Flyway `V17__hook_rules_and_executions.sql` 双轨 DDL

### 4.1 SQLite：`sableos-storage/src/main/resources/db/migration/sqlite/V17__hook_rules_and_executions.sql`

```sql
-- hook_rules：运行时生命周期 Hook 规则配置（029-runtime-lifecycle-hooks）
-- 排序键为 (priority ASC, created_at ASC, id ASC)；时间列采用 INTEGER 毫秒以兼容 sqlite-jdbc。
CREATE TABLE IF NOT EXISTS hook_rules (
    id                         TEXT PRIMARY KEY,
    name                       TEXT NOT NULL UNIQUE,
    description                TEXT,
    hook_point                 TEXT NOT NULL,
    priority                   INTEGER NOT NULL DEFAULT 100,
    enabled                    INTEGER NOT NULL DEFAULT 1,
    scope_profiles_json        TEXT NOT NULL DEFAULT '[]',
    scope_tools_json           TEXT NOT NULL DEFAULT '[]',
    allowed_input_fields_json  TEXT NOT NULL DEFAULT '[]',
    action_type                TEXT NOT NULL,
    action_config_json         TEXT NOT NULL DEFAULT '{}',
    allow_external_side_effect INTEGER NOT NULL DEFAULT 0,
    timeout_ms                 INTEGER NOT NULL DEFAULT 2000,
    created_by                 TEXT NOT NULL,
    updated_by                 TEXT NOT NULL,
    created_at                 INTEGER NOT NULL,
    updated_at                 INTEGER NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_hook_rules_point_enabled_priority
    ON hook_rules (hook_point, enabled, priority, created_at, id);

-- hook_executions：生命周期 Hook 独立审计表与原子去重表（029-runtime-lifecycle-hooks）
-- UNIQUE (hook_id, event_id) 保证重放或并发投递同一事件对同一 Hook 至多执行一次。
-- 故意不建 ON DELETE CASCADE 外键，确保规则删除后历史审计永久留存。
CREATE TABLE IF NOT EXISTS hook_executions (
    id                 INTEGER PRIMARY KEY AUTOINCREMENT,
    hook_id            TEXT NOT NULL,
    hook_name          TEXT NOT NULL,
    hook_point         TEXT NOT NULL,
    action_type        TEXT NOT NULL,
    event_id           TEXT NOT NULL,
    run_id             TEXT,
    session_id         TEXT NOT NULL,
    tool_call_id       TEXT,
    tool_name          TEXT,
    profile_name       TEXT NOT NULL,
    run_mode           TEXT NOT NULL DEFAULT 'NORMAL',
    execution_order    INTEGER NOT NULL DEFAULT 0,
    decision           TEXT,
    status             TEXT NOT NULL,
    execution_mode     TEXT NOT NULL DEFAULT 'REAL',
    reason             TEXT,
    input_summary_json TEXT,
    duration_ms        INTEGER NOT NULL DEFAULT 0,
    trace_id           TEXT,
    created_at         INTEGER NOT NULL,
    finished_at        INTEGER,
    CONSTRAINT uq_hook_executions_hook_event UNIQUE (hook_id, event_id)
);

CREATE INDEX IF NOT EXISTS idx_hook_executions_run_id
    ON hook_executions (run_id, created_at, id);

CREATE INDEX IF NOT EXISTS idx_hook_executions_event_id
    ON hook_executions (event_id);

CREATE INDEX IF NOT EXISTS idx_hook_executions_session_id
    ON hook_executions (session_id, created_at);

CREATE INDEX IF NOT EXISTS idx_hook_executions_trace_id
    ON hook_executions (trace_id);
```

### 4.2 PostgreSQL：`sableos-storage/src/main/resources/db/migration/postgresql/V17__hook_rules_and_executions.sql`

```sql
-- hook_rules：运行时生命周期 Hook 规则配置（029-runtime-lifecycle-hooks）
CREATE TABLE IF NOT EXISTS hook_rules (
    id                         VARCHAR(64)  PRIMARY KEY,
    name                       VARCHAR(128) NOT NULL UNIQUE,
    description                TEXT,
    hook_point                 VARCHAR(32)  NOT NULL,
    priority                   INTEGER      NOT NULL DEFAULT 100,
    enabled                    BOOLEAN      NOT NULL DEFAULT TRUE,
    scope_profiles_json        TEXT         NOT NULL DEFAULT '[]',
    scope_tools_json           TEXT         NOT NULL DEFAULT '[]',
    allowed_input_fields_json  TEXT         NOT NULL DEFAULT '[]',
    action_type                VARCHAR(32)  NOT NULL,
    action_config_json         TEXT         NOT NULL DEFAULT '{}',
    allow_external_side_effect BOOLEAN      NOT NULL DEFAULT FALSE,
    timeout_ms                 INTEGER      NOT NULL DEFAULT 2000,
    created_by                 VARCHAR(128) NOT NULL,
    updated_by                 VARCHAR(128) NOT NULL,
    created_at                 TIMESTAMPTZ  NOT NULL,
    updated_at                 TIMESTAMPTZ  NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_hook_rules_point_enabled_priority
    ON hook_rules (hook_point, enabled, priority, created_at, id);

-- hook_executions：生命周期 Hook 独立审计表与原子去重表（029-runtime-lifecycle-hooks）
CREATE TABLE IF NOT EXISTS hook_executions (
    id                 BIGSERIAL    PRIMARY KEY,
    hook_id            VARCHAR(64)  NOT NULL,
    hook_name          VARCHAR(128) NOT NULL,
    hook_point         VARCHAR(32)  NOT NULL,
    action_type        VARCHAR(32)  NOT NULL,
    event_id           VARCHAR(128) NOT NULL,
    run_id             VARCHAR(64),
    session_id         VARCHAR(255) NOT NULL,
    tool_call_id       VARCHAR(128),
    tool_name          VARCHAR(128),
    profile_name       VARCHAR(128) NOT NULL,
    run_mode           VARCHAR(32)  NOT NULL DEFAULT 'NORMAL',
    execution_order    INTEGER      NOT NULL DEFAULT 0,
    decision           VARCHAR(32),
    status             VARCHAR(32)  NOT NULL,
    execution_mode     VARCHAR(32)  NOT NULL DEFAULT 'REAL',
    reason             TEXT,
    input_summary_json TEXT,
    duration_ms        BIGINT       NOT NULL DEFAULT 0,
    trace_id           VARCHAR(64),
    created_at         TIMESTAMPTZ  NOT NULL,
    finished_at        TIMESTAMPTZ,
    CONSTRAINT uq_hook_executions_hook_event UNIQUE (hook_id, event_id)
);

CREATE INDEX IF NOT EXISTS idx_hook_executions_run_id
    ON hook_executions (run_id, created_at, id);

CREATE INDEX IF NOT EXISTS idx_hook_executions_event_id
    ON hook_executions (event_id);

CREATE INDEX IF NOT EXISTS idx_hook_executions_session_id
    ON hook_executions (session_id, created_at);

CREATE INDEX IF NOT EXISTS idx_hook_executions_trace_id
    ON hook_executions (trace_id);
```

---

## 5. 范围匹配与校验不变量

1. **`HookScope.matches(HookPoint point, String profileName, String toolName)`**：
   - `profileNames` 非空时要求 `profileName != null && profileNames.contains(profileName)`；为空表示匹配所有 Profile。
   - 若 `point == PRE_TOOL || point == POST_TOOL`，`toolNames` 非空时要求 `toolName != null && toolNames.contains(toolName)`；为空表示匹配所有工具。
   - 若 `point == RUN_END`，仅核对 `profileNames`。
2. **规则数量上限**：每个 `HookPoint` 允许启用的规则总数受 `sableos.hooks.max-rules-per-point`（默认 `32`）限制，超限创建/启用返回 `400`，防止管理员误配导致链路无限拉长。
3. **敏感字段拒配规则**：`allowedInputFields` 中任何匹配敏感键模式（`secret`/`token`/`password`/`passwd`/`pwd`/`apikey`/`api_key`/`authorization`/`auth`/`cookie`/`credential`/`private_key`/`access_key`/`bearer` 或 `_` 前缀）的字段名，在规则创建/更新阶段即被 `400` 拒绝，同时在运行期 `HookContextProjector` 二次强制过滤（纵深防御）。
