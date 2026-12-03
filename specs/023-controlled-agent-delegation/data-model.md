# Data Model: 受控子 Agent 委派（023-controlled-agent-delegation）

> 表结构唯一权威是 Flyway 双轨迁移脚本（`sableos-storage/src/main/resources/db/migration/{sqlite,postgresql}/V12__work_orders.sql`），严禁 `ddl-auto` 改结构。
> 时间戳沿用仓库既定规范：SQLite 使用 `INTEGER`（Epoch 毫秒，对应 `hibernate.type.preferred_instant_jdbc_type: TIMESTAMP`），PostgreSQL 使用 `TIMESTAMPTZ`。

## 1. 实体与关系概览

```mermaid
erDiagram
    sessions ||--o{ runs : "has runs (session_id)"
    runs ||--o{ runs : "parent_run_id (V8)"
    runs ||--o{ work_orders : "parent_run_id (V12)"
    runs ||--o| work_orders : "child_run_id UNIQUE (V12)"
    sessions ||--o| work_orders : "child_session_id UNIQUE (V12)"
    runs ||--o{ llm_calls : "run_id (V8)"
    runs ||--o{ tool_invocations : "run_id (V8)"
    runs ||--o{ run_interactions : "run_id (V11)"
    task_workspaces ||--o| work_orders : "workspace_id (V14 reserved)"

    work_orders {
        string work_order_id PK
        string parent_run_id
        string parent_session_id
        string child_run_id UK
        string child_session_id UK
        string idempotency_key "UK with parent_run_id"
        string request_fingerprint
        string parent_profile_name
        string target_profile_name
        string mode "SYNC|ASYNC"
        int depth
        string owner_principal_id
        string trace_id
        string task_title
        text task_input_json
        text granted_tools_json
        string workspace_id "025 reserved"
        long budget_ms
        string status
        text result_summary
        text error_message
        long active_duration_ms
        int prompt_tokens
        int completion_tokens
        int total_tokens
        instant created_at
        instant started_at
        instant finished_at
        instant updated_at
    }
```

### 跨表关联关系说明

1. **与 `runs`（V8）**：
   - `work_orders.parent_run_id` 关联发起委派的父运行 `runs.run_id`（1:N，单父运行可派发多张工单，受配额限制）。
   - `work_orders.child_run_id` 唯一关联该工单创建的子运行 `runs.run_id`（1:1），且子运行自身在 `runs.parent_run_id` 写入同一个 `parent_run_id`，形成双向可追索引。
2. **与 `sessions`（V3 / V8）**：
   - `work_orders.parent_session_id` 记录父会话 ID（仅作引用，不改动既有粘性/定时/管理台固定会话身份）。
   - `work_orders.child_session_id` 唯一关联子运行专属的新建子会话行（1:1），由 `SessionManager.sessionId(channel, userId, targetProfileName, "wo-" + workOrderId)` 单点拼出，并继承父会话的 `owner_principal_id` 与 `visibility`。
3. **与 `llm_calls` / `tool_invocations`（V1 / V2 / V8）**：
   - 子运行的所有模型调用与工具调用（含 `execution_mode = 'DENIED'` 的越权拦截）一律写入 `run_id = child_run_id`、`session_id = child_session_id`，可通过 `work_orders.child_run_id` 精准对账，绝不与父运行或兄弟工单串账。
4. **与 `run_interactions`（V11 / 022）**：
   - 同步子运行触发提问或审批时，`run_interactions.run_id` 绑定实际请求的子运行 `child_run_id`；通过 `work_orders` 的 `(parent_run_id, parent_session_id, child_run_id)` 映射把待处理交互呈现在父会话视图中。
5. **与 `task_workspaces`（V14 / 025 预留）**：
   - `work_orders.workspace_id` 默认 `NULL`（v1 只读模式）；开放并行写入门禁后绑定 025 分配的任务工作区主键。

---

## 2. `work_orders` 表字段与校验规则

| 字段（Java） | 列名（SQL） | 类型（SQLite / PG） | 可空 | 约束与语义 |
| --- | --- | --- | --- | --- |
| `workOrderId` | `work_order_id` | `TEXT` / `VARCHAR(64)` | NO | 主键，非自增；服务端生成（`wo_` + 24 位时间序/随机小写 hex，基于 `ThreadLocalRandom`，禁 `UUID.randomUUID()`） |
| `parentRunId` | `parent_run_id` | `TEXT` / `VARCHAR(64)` | NO | 发起工单的父运行 ID；与 `idempotency_key` 组成复合唯一键 |
| `parentSessionId` | `parent_session_id` | `TEXT` / `VARCHAR(255)` | NO | 父会话 ID |
| `childRunId` | `child_run_id` | `TEXT` / `VARCHAR(64)` | NO | 子运行唯一 ID（`UNIQUE`），落单时即确定，对应 `runs.run_id` |
| `childSessionId` | `child_session_id` | `TEXT` / `VARCHAR(255)` | NO | 子会话唯一 ID（`UNIQUE`），经 `SessionManager.sessionId` 生成，对应 `sessions.session_id` |
| `idempotencyKey` | `idempotency_key` | `TEXT` / `VARCHAR(128)` | NO | 父运行内幂等键（调用方传入或回落 `toolCallId`）；`UNIQUE (parent_run_id, idempotency_key)` |
| `requestFingerprint` | `request_fingerprint` | `TEXT` / `VARCHAR(64)` | NO | 规范化请求参数 SHA-256 十六进制指纹，用于区分「合法重放」与「同键异参冲突」 |
| `parentProfileName` | `parent_profile_name` | `TEXT` / `VARCHAR(255)` | NO | 父 Agent Profile 名称 |
| `targetProfileName` | `target_profile_name` | `TEXT` / `VARCHAR(255)` | NO | 目标子 Agent Profile 名称（v1 默认等于 `parent_profile_name`） |
| `mode` | `mode` | `TEXT` / `VARCHAR(16)` | NO | 委派模式：`SYNC`（默认）\| `ASYNC`（需开关启用） |
| `depth` | `depth` | `INTEGER` / `INTEGER` | NO | 嵌套深度（1-based；v1 恒为 `1`） |
| `ownerPrincipalId` | `owner_principal_id` | `TEXT` / `VARCHAR(128)` | YES | 继承自父运行的可信主体 `Principal.id()`；受保护会话必非空 |
| `traceId` | `trace_id` | `TEXT` / `VARCHAR(64)` | YES | 继承自父运行的链路 `traceId` |
| `taskTitle` | `task_title` | `TEXT` / `VARCHAR(255)` | NO | 工单标题（≤ 255 字符，经脱敏） |
| `taskInputJson` | `task_input_json` | `TEXT` / `TEXT` | NO | 经最小化字段白名单筛选并脱敏的任务指令与结构化输入 JSON |
| `grantedToolsJson` | `granted_tools_json` | `TEXT` / `TEXT` | NO | 实际生效的三方交集工具名有序 JSON 数组（如 `["read_file","grep_search"]`） |
| `workspaceId` | `workspace_id` | `TEXT` / `VARCHAR(64)` | YES | 025 任务工作区 ID；只读模式为 `NULL` |
| `budgetMs` | `budget_ms` | `INTEGER` / `BIGINT` | YES | `ASYNC` 模式为独立明确预算（毫秒，必 > 0）；`SYNC` 模式记录派发时父剩余活跃预算快照 |
| `status` | `status` | `TEXT` / `VARCHAR(24)` | NO | 工单状态：`CREATED` / `RUNNING` / `WAITING_INPUT` / `COMPLETED` / `FAILED` / `TIMED_OUT` / `CANCELLED` |
| `resultSummary` | `result_summary` | `TEXT` / `TEXT` | YES | 经 `SensitiveDataSanitizer` 脱敏且截断（≤ 1024 字符）的工单结果摘要（供主会话记录与展示） |
| `errorMessage` | `error_message` | `TEXT` / `TEXT` | YES | 脱敏失败/取消/超时原因（≤ 512 字符）；`COMPLETED` 时恒为 `NULL` |
| `activeDurationMs` | `active_duration_ms` | `INTEGER` / `BIGINT` | NO | 默认 `0`；子运行累计活跃执行耗时（毫秒，不含 022 等人挂起墙钟时间） |
| `promptTokens` | `prompt_tokens` | `INTEGER` / `INTEGER` | YES | 子运行汇总 prompt tokens（`NULL` 表示 Provider 未上报，与 020 口径一致） |
| `completionTokens` | `completion_tokens` | `INTEGER` / `INTEGER` | YES | 子运行汇总 completion tokens |
| `totalTokens` | `total_tokens` | `INTEGER` / `INTEGER` | YES | 子运行汇总 total tokens |
| `createdAt` | `created_at` | `INTEGER` / `TIMESTAMPTZ` | NO | 工单创建时间（注入 `Clock`） |
| `startedAt` | `started_at` | `INTEGER` / `TIMESTAMPTZ` | YES | 子运行开始执行时刻；未开始即取消/超时可为 `NULL` |
| `finishedAt` | `finished_at` | `INTEGER` / `TIMESTAMPTZ` | YES | 进入唯一终态时刻；非终态为 `NULL` |
| `updatedAt` | `updated_at` | `INTEGER` / `TIMESTAMPTZ` | NO | 最后一次状态更新时间 |

---

## 3. 工单状态机与单终态不变量

```mermaid
stateDiagram-v2
    [*] --> CREATED : 校验通过 + 幂等落单 + 建子会话/子 run
    CREATED --> RUNNING : 获取并发槽位，子 run 进入 ReAct
    CREATED --> CANCELLED : 排队/启动前父取消或单工单取消 (CAS)
    CREATED --> TIMED_OUT : 排队等待槽位或启动前越过剩余预算 (CAS)
    CREATED --> FAILED : 启动前内部异常 (CAS)

    RUNNING --> WAITING_INPUT : 同步有人值守子 run 触发 022 提问/审批
    WAITING_INPUT --> RUNNING : 022 授权答复/批准生效，按原剩余预算恢复
    WAITING_INPUT --> CANCELLED : 等待期间父取消或单工单取消 (CAS)
    WAITING_INPUT --> TIMED_OUT : 022 等待期限到期 (CAS)
    WAITING_INPUT --> FAILED : 重启恢复态无效 (CAS)

    RUNNING --> COMPLETED : 子会话保存成功 + 子 run COMPLETED 后 CAS
    RUNNING --> FAILED : 子 run FAILED（异常 / 无人值守提问快速失败 / 迭代耗尽）(CAS)
    RUNNING --> TIMED_OUT : 活跃执行越过共享/独立预算 (CAS)
    RUNNING --> CANCELLED : 父取消级联或单工单取消 (CAS)

    COMPLETED --> [*]
    FAILED --> [*]
    TIMED_OUT --> [*]
    CANCELLED --> [*]
```

### 状态迁移规则表

| 当前状态 | 触发事件 | 目标状态 | 条件与不变量 |
| --- | --- | --- | --- |
| *(无)* | `createOrGetExisting()` | `CREATED` | 策略/深度/权限交集/配额通过，`UNIQUE(parent_run_id, idempotency_key)` 插入成功 |
| `CREATED` | `markRunning()` | `RUNNING` | 仅当 `status = 'CREATED'` 且未取消、未超预算；记录 `started_at` |
| `RUNNING` | `markWaitingInput()` | `WAITING_INPUT` | 仅限有人值守运行且 022 `RunInteraction` 已落库绑定 `child_run_id`；冻结当前活跃计时段并累加至 `active_duration_ms` |
| `WAITING_INPUT` | `resumeRunning()` | `RUNNING` | 仅当 022 单决定 CAS 落到 `child_run_id` 且未过期/未取消；恢复后沿用原剩余预算，绝不重置 |
| `CREATED` / `RUNNING` / `WAITING_INPUT` | `transitionToTerminal()` | `COMPLETED` / `FAILED` / `TIMED_OUT` / `CANCELLED` | 条件 `UPDATE ... WHERE work_order_id = ? AND status IN ('CREATED','RUNNING','WAITING_INPUT')` 影响行数 = 1；同步记录 `result_summary` / `error_message` / `active_duration_ms` / token 汇总 / `finished_at` |
| 任一终态 | 任何迁移 / 重复取消 / 迟到超时 | *(保持原终态)* | 条件 UPDATE 影响行数 = 0，幂等返回既有真实终态，严禁覆盖 |

**与子 `RunRecord` 的一致性**：子 `RunRecord`（`runs` 表）与 `WorkOrder`（`work_orders` 表）共享 1:1 单终态语义——子 `RunRecord` 率先经 018 单终态 CAS 落定真实终态后，驱动 `WorkOrder` 同步收敛至同一终态；重启孤儿收敛时若子 `RunRecord` 被收口为 `FAILED(RESTART_INTERRUPTED)`，对应非终态 `WorkOrder` 同步收口为 `FAILED`。

---

## 4. Flyway V12 双轨迁移脚本草案

### 4.1 SQLite：`sableos-storage/src/main/resources/db/migration/sqlite/V12__work_orders.sql`

```sql
-- V12: 023-controlled-agent-delegation 受控子 Agent 委派工单表。
-- 手工维护脚本是表结构唯一权威（ddl-auto=none）；时间戳按 Epoch 毫秒 INTEGER 存储。

CREATE TABLE IF NOT EXISTS work_orders (
    work_order_id       TEXT    PRIMARY KEY,
    parent_run_id       TEXT    NOT NULL,
    parent_session_id   TEXT    NOT NULL,
    child_run_id        TEXT    NOT NULL UNIQUE,
    child_session_id    TEXT    NOT NULL UNIQUE,
    idempotency_key     TEXT    NOT NULL,
    request_fingerprint TEXT    NOT NULL,
    parent_profile_name TEXT    NOT NULL,
    target_profile_name TEXT    NOT NULL,
    mode                TEXT    NOT NULL DEFAULT 'SYNC',
    depth               INTEGER NOT NULL DEFAULT 1,
    owner_principal_id  TEXT,
    trace_id            TEXT,
    task_title          TEXT    NOT NULL,
    task_input_json     TEXT    NOT NULL,
    granted_tools_json  TEXT    NOT NULL,
    workspace_id        TEXT,
    budget_ms           INTEGER,
    status              TEXT    NOT NULL,
    result_summary      TEXT,
    error_message       TEXT,
    active_duration_ms  INTEGER NOT NULL DEFAULT 0,
    prompt_tokens       INTEGER,
    completion_tokens   INTEGER,
    total_tokens        INTEGER,
    created_at          INTEGER NOT NULL,
    started_at          INTEGER,
    finished_at         INTEGER,
    updated_at          INTEGER NOT NULL,
    CONSTRAINT uq_work_orders_parent_idempotency UNIQUE (parent_run_id, idempotency_key)
);

CREATE INDEX IF NOT EXISTS idx_work_orders_parent_run     ON work_orders (parent_run_id, created_at ASC);
CREATE INDEX IF NOT EXISTS idx_work_orders_parent_session ON work_orders (parent_session_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_work_orders_status         ON work_orders (status);
CREATE INDEX IF NOT EXISTS idx_work_orders_trace_id       ON work_orders (trace_id);
```

### 4.2 PostgreSQL：`sableos-storage/src/main/resources/db/migration/postgresql/V12__work_orders.sql`

```sql
-- V12: 023-controlled-agent-delegation 受控子 Agent 委派工单表。

CREATE TABLE IF NOT EXISTS work_orders (
    work_order_id       VARCHAR(64)  PRIMARY KEY,
    parent_run_id       VARCHAR(64)  NOT NULL,
    parent_session_id   VARCHAR(255) NOT NULL,
    child_run_id        VARCHAR(64)  NOT NULL UNIQUE,
    child_session_id    VARCHAR(255) NOT NULL UNIQUE,
    idempotency_key     VARCHAR(128) NOT NULL,
    request_fingerprint VARCHAR(64)  NOT NULL,
    parent_profile_name VARCHAR(255) NOT NULL,
    target_profile_name VARCHAR(255) NOT NULL,
    mode                VARCHAR(16)  NOT NULL DEFAULT 'SYNC',
    depth               INTEGER      NOT NULL DEFAULT 1,
    owner_principal_id  VARCHAR(128),
    trace_id            VARCHAR(64),
    task_title          VARCHAR(255) NOT NULL,
    task_input_json     TEXT         NOT NULL,
    granted_tools_json  TEXT         NOT NULL,
    workspace_id        VARCHAR(64),
    budget_ms           BIGINT,
    status              VARCHAR(24)  NOT NULL,
    result_summary      TEXT,
    error_message       TEXT,
    active_duration_ms  BIGINT       NOT NULL DEFAULT 0,
    prompt_tokens       INTEGER,
    completion_tokens   INTEGER,
    total_tokens        INTEGER,
    created_at          TIMESTAMPTZ  NOT NULL,
    started_at          TIMESTAMPTZ,
    finished_at         TIMESTAMPTZ,
    updated_at          TIMESTAMPTZ  NOT NULL,
    CONSTRAINT uq_work_orders_parent_idempotency UNIQUE (parent_run_id, idempotency_key)
);

CREATE INDEX IF NOT EXISTS idx_work_orders_parent_run     ON work_orders (parent_run_id, created_at ASC);
CREATE INDEX IF NOT EXISTS idx_work_orders_parent_session ON work_orders (parent_session_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_work_orders_status         ON work_orders (status);
CREATE INDEX IF NOT EXISTS idx_work_orders_trace_id       ON work_orders (trace_id);
```

---

## 5. `Profile` Frontmatter `delegation` 配置 Schema（`AGENT.md`）

遵循 SableOS 既有约束：`AGENT.md` frontmatter **不包含** `skills` 与 `notify_channels`；新增可选 `delegation` 段，由 `sableos-core` 的 `AgentLoader` 解析为 `Profile.DelegationConfig`（缺失时缺省为 `DelegationConfig.DISABLED`，对既有 `AGENT.md` 100% 向后兼容）。

### 5.1 YAML Schema 示例

```yaml
---
name: researcher
description: 资料调研主 Agent
provider:
  name: openai-local
  model: gpt-4o-mini
tools:
  - read_file
  - grep_search
  - write_file           # 父 Agent 自身可直接调用（directTools），但不会自动可委派
  - delegate_task        # 父 Agent 具备派工工具入口
  - query_work_order
delegation:
  enabled: true          # 默认 false；必须显式开启才具备委派权
  max_work_orders: 4     # 可选：进一步收窄单父运行工单上限（最终取 min(全局配额, profile 配置)）
  allow_interaction: true # 可选，默认 false：仅当父运行本身有人值守时，允许同步子运行经父会话发起 022 提问/审批
  delegatable_tools:     # 父方获准委派给同 Agent 子运行的工具集合（与上方 tools 直调权严格分离）
    - read_file
    - grep_search
  allowed_targets:       # 可选（仅当 sableos.delegation.cross-agent-enabled=true 时生效）
    - target: analyst
      allowed_tools:
        - read_file
        - grep_search
      allowed_data_fields:
        - topic
        - date_range
---
```

### 5.2 `AgentLoader` 解析与校验规则

1. **缺失容忍**：frontmatter 不含 `delegation` 段时，派生为 `DelegationConfig.DISABLED`（`enabled=false`、`delegatableTools=[]`、`allowedTargets=[]`、`allowInteraction=false`、`maxWorkOrders=null`）。
2. **合法性校验**（非法则抛 `IllegalArgumentException`，遵循 `AgentLoader` 既有单目录容错）：
   - `delegation.max_work_orders` 若提供，必须为正整数（`>= 1`）。
   - `delegation.delegatable_tools` 与 `allowed_targets[*].allowed_tools` 绝不允许包含 `"delegate_task"`（首版深度 1 硬防线，提前在加载期拒绝自委派配置）。
   - `allowed_targets[*]` 每项必须有非空 `target` 名，且同一父 Profile 内 `target` 不可重复。
   - 若 `delegation.delegatable_tools` 引用了未注册工具，沿用 `AgentLoader.warnUnknownTools` 惯例记录 WARN 日志（不阻断启动，因为 MCP 工具可能晚于 Agent 加载；运行期仍由 `ToolAuthorizationService` 按 `catalog.isAvailable` 实时拦截）。
3. **权限隔离不变量**：`Profile.tools()` 与 `Profile.delegation().delegatableTools()` 在内存模型和运行期 `ToolGrant` 中保持完全独立——前者进入 `ToolGrant.directTools`，后者进入 `ToolGrant.delegatableTools`。
