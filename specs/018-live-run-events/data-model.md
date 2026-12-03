# Data Model: 流式输出与运行进度（018-live-run-events）

> 表结构唯一权威是 Flyway 双轨迁移脚本（`sableos-storage/src/main/resources/db/migration/{sqlite,postgresql}/V8__runs_and_audit_run_id.sql`），严禁 `ddl-auto` 改结构。
> 沿用既有时间戳映射规范：SQLite 使用 `INTEGER`（Epoch 毫秒，对应 `hibernate.type.preferred_instant_jdbc_type: TIMESTAMP`），PostgreSQL 使用 `TIMESTAMPTZ`。

## 1. 实体与关系概览

```mermaid
erDiagram
    sessions ||--o{ runs : "has runs (session_id)"
    runs ||--o{ runs : "parent_run_id (023 reserved)"
    runs ||--o{ llm_calls : "run_id"
    runs ||--o{ tool_invocations : "run_id"
    sessions ||--o{ llm_calls : "session_id"
    sessions ||--o{ tool_invocations : "session_id"

    sessions {
        string session_id PK
        string profile_name
        string channel
        string user_id
        text messages_json
        string status
        instant created_at
        instant last_active_at
        instant archived_at
        string owner_principal_id "V8 NEW"
        string visibility "V8 NEW (protected|unprotected)"
        long history_version "V8 NEW"
    }

    runs {
        string run_id PK
        string session_id
        string parent_run_id
        string profile_name
        string entry_point
        string mode
        string owner_principal_id
        string trace_id
        string status
        string terminal_reason
        text error_message
        boolean partial_output_incomplete
        long last_seq
        instant accepted_at
        instant started_at
        instant deadline_at
        instant finished_at
        instant updated_at
    }

    llm_calls {
        long id PK
        string session_id
        string run_id "V8 NEW"
        int attempt_index "V8 NEW"
        string provider
        string model
        int prompt_tokens
        int completion_tokens
        int total_tokens
        string trace_id
        boolean success
        text error_message
        long duration_ms
        instant created_at
    }

    tool_invocations {
        long id PK
        string session_id
        string run_id "V8 NEW"
        string tool_call_id "V8 NEW"
        string execution_mode "V8 NEW"
        string tool_name
        text input_json
        text result_json
        boolean success
        text error_message
        long duration_ms
        string trace_id
        instant created_at
    }
```

## 2. 核心实体定义与字段校验规则

### 2.1 `RunRecord` / `runs` 表（新增）

| 字段（Java） | 列名（SQL） | 类型（SQLite / PG） | 可空 | 约束与语义 |
| --- | --- | --- | --- | --- |
| `runId` | `run_id` | `TEXT` / `VARCHAR(64)` | NO | 主键，非自增；由服务端生成（`run_` + 24~32 位小写 hex/时间序 ID，基于 `ThreadLocalRandom`/时间戳，禁 `UUID.randomUUID()`） |
| `sessionId` | `session_id` | `TEXT` / `VARCHAR(255)` | NO | 所属会话 ID（由 `SessionManager.sessionId(...)` 生成） |
| `parentRunId` | `parent_run_id` | `TEXT` / `VARCHAR(64)` | YES | 父运行 ID；顶层运行为 `NULL`，预留给 023 子运行 |
| `profileName` | `profile_name` | `TEXT` / `VARCHAR(255)` | NO | 本次运行使用的 Agent Profile 名称 |
| `entryPoint` | `entry_point` | `TEXT` / `VARCHAR(32)` | NO | 触发入口：`web_stream` / `web_sync` / `web_admin_stream` / `web_admin_sync` / `cli` / `scheduler` |
| `mode` | `mode` | `TEXT` / `VARCHAR(16)` | NO | 默认 `NORMAL`；预留 `PREFLIGHT`（030） |
| `ownerPrincipalId` | `owner_principal_id` | `TEXT` / `VARCHAR(128)` | YES | 已验证主体 `Principal.id()`；受保护/流式运行必填，旧无认证本地同步运行可为 `NULL` |
| `traceId` | `trace_id` | `TEXT` / `VARCHAR(64)` | YES | 所属链路 `traceId`（来自 `TraceContext.traceId()`） |
| `status` | `status` | `TEXT` / `VARCHAR(24)` | NO | 枚举值：`ACCEPTED` / `RUNNING` / `WAITING_INPUT` / `COMPLETED` / `FAILED` / `TIMED_OUT` / `CANCELLED` |
| `terminalReason` | `terminal_reason` | `TEXT` / `VARCHAR(64)` | YES | 终态原因码（非终态为 `NULL`）：`COMPLETED` / `PROVIDER_ERROR` / `INTERNAL_ERROR` / `DEADLINE_EXCEEDED` / `USER_CANCELLED` / `RESTART_INTERRUPTED` |
| `errorMessage` | `error_message` | `TEXT` / `TEXT` | YES | 经 `SensitiveDataSanitizer` 脱敏且截断（≤ 512 字符）的对外安全错误摘要；成功时恒 `NULL` |
| `partialOutputIncomplete` | `partial_output_incomplete` | `INTEGER` / `BOOLEAN` | NO | 默认 `0`/`FALSE`；若在失败/超时/取消前已推送过至少一条 `TEXT_DELTA`，置为 `1`/`TRUE`（FR-003） |
| `lastSeq` | `last_seq` | `INTEGER` / `BIGINT` | NO | 默认 `0`；单次运行内单调递增事件序号高水位（从 `1` 起，`RUN_ACCEPTED` 固定为 `1`） |
| `acceptedAt` | `accepted_at` | `INTEGER` / `TIMESTAMPTZ` | NO | 运行受理时间（由注入 `Clock` 生成，总时限起点） |
| `startedAt` | `started_at` | `INTEGER` / `TIMESTAMPTZ` | YES | 拿到会话锁进入 ReAct 循环的时刻；排队期取消或超时可为 `NULL` |
| `deadlineAt` | `deadline_at` | `INTEGER` / `TIMESTAMPTZ` | NO | 受理时固化的截止时刻（普通 Web 流式默认 `acceptedAt + 60s`，含排队与断线，不重置） |
| `finishedAt` | `finished_at` | `INTEGER` / `TIMESTAMPTZ` | YES | 进入唯一终态的时刻；非终态为 `NULL` |
| `updatedAt` | `updated_at` | `INTEGER` / `TIMESTAMPTZ` | NO | 最后一次状态更新时间 |

### 2.2 `llm_calls` 扩列（V8）

| 字段（Java） | 列名（SQL） | 类型（SQLite / PG） | 可空 | 约束与语义 |
| --- | --- | --- | --- | --- |
| `runId` | `run_id` | `TEXT` / `VARCHAR(64)` | YES | 实际所属运行 ID（子运行写自身 `runId`）；V8 前历史行为 `NULL`，对账视图标明 `runAssociationAvailable = false` |
| `attemptIndex` | `attempt_index` | `INTEGER` / `INTEGER` | YES | 同一次模型调用的第 N 次尝试（从 `1` 起，首版单次为 `1`，预留给 032 重试恢复）；历史行为 `NULL` |

### 2.3 `tool_invocations` 扩列（V8）

| 字段（Java） | 列名（SQL） | 类型（SQLite / PG） | 可空 | 约束与语义 |
| --- | --- | --- | --- | --- |
| `runId` | `run_id` | `TEXT` / `VARCHAR(64)` | YES | 实际所属运行 ID；历史行为 `NULL` |
| `toolCallId` | `tool_call_id` | `TEXT` / `VARCHAR(128)` | YES | 工具调用唯一标识，与 `TOOL_STARTED` / `TOOL_FINISHED` 事件的 `payload.toolCallId` 严格一致，支撑逐条对账；历史行为 `NULL` |
| `executionMode` | `execution_mode` | `TEXT` / `VARCHAR(16)` | YES | 本版写入 `'REAL'`；预留 `SIMULATED` / `SKIPPED` / `DENIED`（021/030）；历史行为 `NULL` |

### 2.4 `sessions` 扩列（V8）

| 字段（Java） | 列名（SQL） | 类型（SQLite / PG） | 可空 | 约束与语义 |
| --- | --- | --- | --- | --- |
| `ownerPrincipalId` | `owner_principal_id` | `TEXT` / `VARCHAR(128)` | YES | 已认证创建者的 `Principal.id()`；受保护会话必非空；旧无认证本地会话可为 `NULL` |
| `visibility` | `visibility` | `TEXT` / `VARCHAR(16)` | NO | 默认 `'unprotected'`（保证 V8 前历史行兼容无认证本地工作区）；经已认证主体新建的会话固定写入 `'protected'` |
| `historyVersion` | `history_version` | `INTEGER` / `BIGINT` | NO | 默认 `0`；每次 `save(session)` 成功持久化对话变更时单调递增 `+1`（为 022/025 乐观校验预留） |

**新增组合索引**：`idx_sessions_owner_profile_status_active ON sessions (owner_principal_id, profile_name, status, last_active_at DESC)`。

## 3. 运行状态机与合法迁移表

```mermaid
stateDiagram-v2
    [*] --> ACCEPTED : accept() 落库 + 发 RUN_ACCEPTED(seq=1)
    ACCEPTED --> RUNNING : 获取 sessionLock 进入 ReAct
    ACCEPTED --> CANCELLED : 排队期主动取消 (CAS)
    ACCEPTED --> TIMED_OUT : 排队期越过 deadlineAt (CAS)
    ACCEPTED --> FAILED : 受理后异常 / 服务重启收敛 (CAS)

    RUNNING --> WAITING_INPUT : 022 预留：等待人工审批/问答
    WAITING_INPUT --> RUNNING : 022 预留：人工恢复继续
    WAITING_INPUT --> CANCELLED : 022 预留：等待期取消
    WAITING_INPUT --> TIMED_OUT : 022 预留：等待期超时

    RUNNING --> COMPLETED : sessionStore.save() 成功后 CAS + 发 RUN_TERMINAL
    RUNNING --> FAILED : Provider/内部异常 / 服务重启收敛 (CAS)
    RUNNING --> TIMED_OUT : 执行期越过 deadlineAt (CAS)
    RUNNING --> CANCELLED : 执行期主动取消 (CAS)

    COMPLETED --> [*]
    FAILED --> [*]
    TIMED_OUT --> [*]
    CANCELLED --> [*]
```

| 当前状态 | 触发事件 | 目标状态 | 条件 / 不变量 | 副产物 |
| --- | --- | --- | --- | --- |
| *(无)* | `accept()` | `ACCEPTED` | 鉴权通过、消息合法（1~32768 字符）、`deadlineAt = acceptedAt + timeout` | 插入 `runs` 行；发布 `RUN_ACCEPTED` (`seq=1`) |
| `ACCEPTED` | `markRunning()` | `RUNNING` | 持有 `sessionLock` 且未取消、未超 `deadlineAt` | 更新 `status='RUNNING'`, `started_at=now` |
| `ACCEPTED` / `RUNNING` | `complete()` | `COMPLETED` | `sessionStore.save(session)` 已提交且条件 UPDATE 影响行数 = 1 | 写 `finished_at`、`terminal_reason='COMPLETED'`、`partial_output_incomplete=false`；发布唯一 `RUN_TERMINAL` |
| `ACCEPTED` / `RUNNING` | `fail()` | `FAILED` | 条件 UPDATE 影响行数 = 1 | 脱敏写 `error_message`、`partial_output_incomplete`；发布唯一 `RUN_TERMINAL` |
| `ACCEPTED` / `RUNNING` | `timeout()` | `TIMED_OUT` | `clock.instant() >= deadlineAt` 且条件 UPDATE 影响行数 = 1 | 触发 `CancellationToken`；写 `terminal_reason='DEADLINE_EXCEEDED'`；发布唯一 `RUN_TERMINAL` |
| `ACCEPTED` / `RUNNING` | `cancel()` | `CANCELLED` | 授权主体显式请求且条件 UPDATE 影响行数 = 1 | 触发 `CancellationToken`；写 `terminal_reason='USER_CANCELLED'`；发布唯一 `RUN_TERMINAL` |
| `ACCEPTED` / `RUNNING` | 启动期孤儿收敛 | `FAILED` | 进程重启后内存中无此运行且条件 UPDATE 影响行数 = 1 | 写 `terminal_reason='RESTART_INTERRUPTED'`、`finished_at=now`（无在线订阅者，查询可见） |
| 任一终态 | 任何迁移 / 重复 `cancel()` / 迟到 `timeout()` | *(保持原终态)* | 条件 UPDATE 影响行数 = 0 | 幂等返回原终态，**严禁**再发第二个 `RUN_TERMINAL` |

## 4. Flyway V8 双轨迁移脚本草案

### 4.1 SQLite：`sableos-storage/src/main/resources/db/migration/sqlite/V8__runs_and_audit_run_id.sql`

```sql
-- V8: 018-live-run-events 运行主表、审计 run_id/tool_call_id 关联与会话归属/可见性列。
-- SQLite 严格遵守「仅 ADD COLUMN（可空或带常量默认值）、不 DROP COLUMN / ADD CONSTRAINT」。

CREATE TABLE IF NOT EXISTS runs (
    run_id                    TEXT    PRIMARY KEY,
    session_id                TEXT    NOT NULL,
    parent_run_id             TEXT,
    profile_name              TEXT    NOT NULL,
    entry_point               TEXT    NOT NULL,
    mode                      TEXT    NOT NULL DEFAULT 'NORMAL',
    owner_principal_id        TEXT,
    trace_id                  TEXT,
    status                    TEXT    NOT NULL,
    terminal_reason           TEXT,
    error_message             TEXT,
    partial_output_incomplete INTEGER NOT NULL DEFAULT 0,
    last_seq                  INTEGER NOT NULL DEFAULT 0,
    accepted_at               INTEGER NOT NULL,
    started_at                INTEGER,
    deadline_at               INTEGER NOT NULL,
    finished_at               INTEGER,
    updated_at                INTEGER NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_runs_session_accepted ON runs (session_id, accepted_at DESC);
CREATE INDEX IF NOT EXISTS idx_runs_status           ON runs (status);
CREATE INDEX IF NOT EXISTS idx_runs_trace_id         ON runs (trace_id);
CREATE INDEX IF NOT EXISTS idx_runs_parent_run_id    ON runs (parent_run_id);

ALTER TABLE llm_calls ADD COLUMN run_id TEXT;
ALTER TABLE llm_calls ADD COLUMN attempt_index INTEGER;
CREATE INDEX IF NOT EXISTS idx_llm_calls_run_id ON llm_calls (run_id);

ALTER TABLE tool_invocations ADD COLUMN run_id TEXT;
ALTER TABLE tool_invocations ADD COLUMN tool_call_id TEXT;
ALTER TABLE tool_invocations ADD COLUMN execution_mode TEXT;
CREATE INDEX IF NOT EXISTS idx_tool_invocations_run_id        ON tool_invocations (run_id);
CREATE INDEX IF NOT EXISTS idx_tool_invocations_run_tool_call ON tool_invocations (run_id, tool_call_id);

ALTER TABLE sessions ADD COLUMN owner_principal_id TEXT;
ALTER TABLE sessions ADD COLUMN visibility TEXT NOT NULL DEFAULT 'unprotected';
ALTER TABLE sessions ADD COLUMN history_version INTEGER NOT NULL DEFAULT 0;
CREATE INDEX IF NOT EXISTS idx_sessions_owner_profile_status_active
    ON sessions (owner_principal_id, profile_name, status, last_active_at DESC);
```

### 4.2 PostgreSQL：`sableos-storage/src/main/resources/db/migration/postgresql/V8__runs_and_audit_run_id.sql`

```sql
-- V8: 018-live-run-events 运行主表、审计 run_id/tool_call_id 关联与会话归属/可见性列。

CREATE TABLE IF NOT EXISTS runs (
    run_id                    VARCHAR(64)  PRIMARY KEY,
    session_id                VARCHAR(255) NOT NULL,
    parent_run_id             VARCHAR(64),
    profile_name              VARCHAR(255) NOT NULL,
    entry_point               VARCHAR(32)  NOT NULL,
    mode                      VARCHAR(16)  NOT NULL DEFAULT 'NORMAL',
    owner_principal_id        VARCHAR(128),
    trace_id                  VARCHAR(64),
    status                    VARCHAR(24)  NOT NULL,
    terminal_reason           VARCHAR(64),
    error_message             TEXT,
    partial_output_incomplete BOOLEAN      NOT NULL DEFAULT FALSE,
    last_seq                  BIGINT       NOT NULL DEFAULT 0,
    accepted_at               TIMESTAMPTZ  NOT NULL,
    started_at                TIMESTAMPTZ,
    deadline_at               TIMESTAMPTZ  NOT NULL,
    finished_at               TIMESTAMPTZ,
    updated_at                TIMESTAMPTZ  NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_runs_session_accepted ON runs (session_id, accepted_at DESC);
CREATE INDEX IF NOT EXISTS idx_runs_status           ON runs (status);
CREATE INDEX IF NOT EXISTS idx_runs_trace_id         ON runs (trace_id);
CREATE INDEX IF NOT EXISTS idx_runs_parent_run_id    ON runs (parent_run_id);

ALTER TABLE llm_calls ADD COLUMN IF NOT EXISTS run_id VARCHAR(64);
ALTER TABLE llm_calls ADD COLUMN IF NOT EXISTS attempt_index INTEGER;
CREATE INDEX IF NOT EXISTS idx_llm_calls_run_id ON llm_calls (run_id);

ALTER TABLE tool_invocations ADD COLUMN IF NOT EXISTS run_id VARCHAR(64);
ALTER TABLE tool_invocations ADD COLUMN IF NOT EXISTS tool_call_id VARCHAR(128);
ALTER TABLE tool_invocations ADD COLUMN IF NOT EXISTS execution_mode VARCHAR(16);
CREATE INDEX IF NOT EXISTS idx_tool_invocations_run_id        ON tool_invocations (run_id);
CREATE INDEX IF NOT EXISTS idx_tool_invocations_run_tool_call ON tool_invocations (run_id, tool_call_id);

ALTER TABLE sessions ADD COLUMN IF NOT EXISTS owner_principal_id VARCHAR(128);
ALTER TABLE sessions ADD COLUMN IF NOT EXISTS visibility VARCHAR(16) NOT NULL DEFAULT 'unprotected';
ALTER TABLE sessions ADD COLUMN IF NOT EXISTS history_version BIGINT NOT NULL DEFAULT 0;
CREATE INDEX IF NOT EXISTS idx_sessions_owner_profile_status_active
    ON sessions (owner_principal_id, profile_name, status, last_active_at DESC);
```

## 5. 数据完整性与校验不变量

1. **`visibility` 约束**：仅允许 `'protected'` 或 `'unprotected'`；当 `visibility = 'protected'` 时，`owner_principal_id` 必非空且必须来自服务端可信 `Principal.id()`。
2. **`last_seq` 单调性**：同一 `run_id` 内事件序号从 `1` 严格单调递增（`1, 2, 3, ...`），无重复、无倒退；终态落库时同步写入最终 `last_seq`。
3. **审计零串账**：`llm_calls` 与 `tool_invocations` 的 `run_id` 永远取当前执行帧 `RunContext.current().runId()`，不复用 `trace_id` 推断；`tool_invocations.tool_call_id` 与工具事件 `payload.toolCallId` 逐条一致。
4. **旧行无损迁移**：V8 执行后，已有 `sessions` 行默认 `visibility='unprotected'`、`history_version=0`、`owner_principal_id=NULL`；已有 `llm_calls` / `tool_invocations` 行新列为 `NULL`，查询时明确标示 `runAssociationAvailable=false`。
5. **SQLite 并发写保护**：沿用 `application.yaml` 的 `transaction_mode=IMMEDIATE`、`journal_mode=WAL`、`busy_timeout=5000`；`RunEntity` 实现 `Persistable<String>`（同 `SessionEntity` 范式）避免 `merge` 误覆盖。
