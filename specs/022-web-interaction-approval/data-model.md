# Data Model: Web 提问与审批（022-web-interaction-approval）

> 表结构唯一权威是 Flyway 双轨迁移脚本（`sableos-storage/src/main/resources/db/migration/{sqlite,postgresql}/V11__run_interactions.sql`），严禁 `ddl-auto` 改结构。
> 沿用既有时间戳规范：SQLite 使用 `INTEGER`（Epoch 毫秒，对应 `hibernate.type.preferred_instant_jdbc_type: TIMESTAMP`），PostgreSQL 使用 `TIMESTAMPTZ`。
> 遵循跨特性基线迁移号分配：本特性占用 **`V11`**（承接 018 `V8`、019 `V9`、020 `V10`）。

## 1. 实体与关系概览

```mermaid
erDiagram
    sessions ||--o{ runs : "session_id"
    runs ||--o{ run_interactions : "run_id"
    runs ||--o{ llm_calls : "run_id"
    runs ||--o{ tool_invocations : "run_id"
    run_interactions ||--o| tool_invocations : "execution_tool_invocation_id"

    runs {
        string run_id PK
        string session_id
        string profile_name
        string entry_point
        string owner_principal_id
        string trace_id
        string status "ACCEPTED|RUNNING|WAITING_INPUT|COMPLETED|FAILED|TIMED_OUT|CANCELLED"
        string terminal_reason
        text error_message
        long last_seq
        instant accepted_at
        instant deadline_at
        instant finished_at
        instant updated_at
        string waiting_request_id "V11 NEW"
        text suspended_state_json "V11 NEW"
    }

    run_interactions {
        string request_id PK
        string run_id
        string session_id
        string trace_id
        string interaction_type "QUESTION|APPROVAL"
        string status "PENDING|ANSWERED|APPROVED|DENIED|EXPIRED|CANCELLED"
        string initiator_principal_id
        text eligible_principals_json
        text eligible_roles_json
        string tool_call_id
        string tool_name
        string logical_target
        string resolved_target
        string target_version
        string params_hash
        text params_summary
        text prompt_payload_json
        string decided_by_principal_id
        text decision_payload_json
        text decision_note
        instant decided_at
        string execution_phase "NONE|PRE_EXEC|DISPATCHING|COMPLETED|RECONCILED|RECONCILED_UNKNOWN"
        string execution_outcome "NONE|CONFIRMED|UNKNOWN"
        long execution_tool_invocation_id
        string invalidation_reason
        long version "Optimistic Lock CAS"
        instant expires_at
        instant created_at
        instant updated_at
    }
```

## 2. 核心实体定义与字段校验规则

### 2.1 `runs` 扩列（V11）

| 字段（Java） | 列名（SQL） | 类型（SQLite / PG） | 可空 | 约束与语义 |
| --- | --- | --- | --- | --- |
| `waitingRequestId` | `waiting_request_id` | `TEXT` / `VARCHAR(64)` | YES | 当 `status = 'WAITING_INPUT'` 时指向当前挂起中的 `run_interactions.request_id`；恢复进入 `RUNNING` 或进入任一终态时清空为 `NULL` |
| `suspendedStateJson` | `suspended_state_json` | `TEXT` / `TEXT` | YES | 序列化后的 `SuspendedRunState` JSON（包含 `schemaVersion`、`iterationIndex`、`maxIterations`、`pendingToolCalls`、`currentToolCallIndex`、`completedToolResults`、`activeBudgetMs`、`activeElapsedMs`、`expectedSessionHistoryVersion`、`toolGrantSnapshot`）；运行进入终态后可保留为空或清为 `NULL`，**绝不存明文密钥** |

**新增索引**：
- `idx_runs_session_status ON runs (session_id, status)`：加速同会话忙碌守卫（`WHERE session_id = ? AND status = 'WAITING_INPUT'`）与启动期扫描。

### 2.2 `RunInteraction` / `run_interactions` 表（新增）

| 字段（Java） | 列名（SQL） | 类型（SQLite / PG） | 可空 | 约束与语义 |
| --- | --- | --- | --- | --- |
| `requestId` | `request_id` | `TEXT` / `VARCHAR(64)` | NO | 主键，非自增；服务端生成（`req_` + 24 位小写 hex，基于 `ThreadLocalRandom`，禁 `UUID.randomUUID()`） |
| `runId` | `run_id` | `TEXT` / `VARCHAR(64)` | NO | 所属运行 `runs.run_id`；审计强关联，单次运行允许多次串行交互请求（1:N） |
| `sessionId` | `session_id` | `TEXT` / `VARCHAR(255)` | NO | 所属会话 ID |
| `traceId` | `trace_id` | `TEXT` / `VARCHAR(64)` | YES | 创建时的链路 `traceId` |
| `interactionType` | `interaction_type` | `TEXT` / `VARCHAR(16)` | NO | 枚举：`QUESTION` / `APPROVAL` |
| `status` | `status` | `TEXT` / `VARCHAR(16)` | NO | 枚举：`PENDING` / `ANSWERED` / `APPROVED` / `DENIED` / `EXPIRED` / `CANCELLED` |
| `initiatorPrincipalId` | `initiator_principal_id` | `TEXT` / `VARCHAR(128)` | NO | 发起本次交互运行的已验证 `Principal.id()` |
| `eligiblePrincipalsJson` | `eligible_principals_json` | `TEXT` / `TEXT` | NO | 默认 `'[]'`；明确获准答复/审批的 `Principal.id()` JSON 数组 |
| `eligibleRolesJson` | `eligible_roles_json` | `TEXT` / `TEXT` | NO | 默认 `'[]'`；获准答复/审批的角色名 JSON 数组（如 `["APPROVER","ADMIN"]`） |
| `toolCallId` | `tool_call_id` | `TEXT` / `VARCHAR(128)` | NO | 关联模型本轮的 `ToolCallRequest.id()`，与 `tool_invocations.tool_call_id` 严格对齐 |
| `toolName` | `tool_name` | `TEXT` / `VARCHAR(128)` | NO | 触发交互的工具名（如 `ask_user` / `notify` / `write_file` / `shell_exec`） |
| `logicalTarget` | `logical_target` | `TEXT` / `VARCHAR(255)` | YES | 模型入参中的逻辑目标（如渠道名 `ops`）；`QUESTION` 为 `NULL` |
| `resolvedTarget` | `resolved_target` | `TEXT` / `TEXT` | YES | 经 `TargetVersionResolver` 实时解析并脱敏的实际目标（如 `https://hooks.a.example/alert`）；`QUESTION` 为 `NULL` |
| `targetVersion` | `target_version` | `TEXT` / `VARCHAR(128)` | YES | 实际目标的配置/资源版本指纹（SHA-256 hex，如 `notify` 含 `url + config + updatedAt`）；`APPROVAL` 必填 |
| `paramsHash` | `params_hash` | `TEXT` / `VARCHAR(128)` | YES | 规范化工具入参 JSON 的 SHA-256 hex；`APPROVAL` 必填 |
| `paramsSummary` | `params_summary` | `TEXT` / `TEXT` | YES | 经 `SensitiveDataSanitizer` 脱敏且截断（≤ 512 字符）的无密参数摘要；`APPROVAL` 必填 |
| `promptPayloadJson` | `prompt_payload_json` | `TEXT` / `TEXT` | NO | 结构化展示载荷 JSON（`QUESTION` 存问题文本/选项/补充说明配置；`APPROVAL` 存动作标题/意图描述/安全摘要，绝不含原始凭据） |
| `decidedByPrincipalId` | `decided_by_principal_id` | `TEXT` / `VARCHAR(128)` | YES | 做出生效决定的已验证 `Principal.id()`；系统超时或取消可为 `NULL` 或取消者 ID |
| `decisionPayloadJson` | `decision_payload_json` | `TEXT` / `TEXT` | YES | 生效决定的规范化 JSON（`QUESTION` 存 `selectedOption` / `answerText`；`APPROVAL` 存 `decision` / 绑定回执）；用于幂等重放精确比对 |
| `decisionNote` | `decision_note` | `TEXT` / `TEXT` | YES | 用户/审批人可选补充说明（已做长度限制 ≤ 2000 字符与脱敏） |
| `decidedAt` | `decided_at` | `INTEGER` / `TIMESTAMPTZ` | YES | 离开 `PENDING` 的精确时刻 |
| `executionPhase` | `execution_phase` | `TEXT` / `VARCHAR(32)` | NO | 默认 `'NONE'`；枚举：`NONE` / `PRE_EXEC` / `DISPATCHING` / `COMPLETED` / `RECONCILED` / `RECONCILED_UNKNOWN` |
| `executionOutcome` | `execution_outcome` | `TEXT` / `VARCHAR(16)` | NO | 默认 `'NONE'`；枚举：`NONE` / `CONFIRMED` / `UNKNOWN` |
| `executionToolInvocationId` | `execution_tool_invocation_id` | `INTEGER` / `BIGINT` | YES | 工具真实执行并落 `tool_invocations` 后的主键 ID，用于双向审计对账 |
| `invalidationReason` | `invalidation_reason` | `TEXT` / `VARCHAR(64)` | YES | 原审批失效或未执行原因码：`TARGET_VERSION_CHANGED` / `PARAM_HASH_MISMATCH` / `TARGET_NOT_FOUND` / `AUTHZ_REVOKED` / `SANDBOX_DENIED` / `CANCELLED_BEFORE_EXECUTION` / `RESUME_STATE_INVALID` |
| `version` | `version` | `INTEGER` / `BIGINT` | NO | 默认 `0`；乐观锁版本号，每次状态/执行阶段更新均严格 `+1` |
| `expiresAt` | `expires_at` | `INTEGER` / `TIMESTAMPTZ` | NO | 独立交互等待截止时刻（`createdAt + waitTimeout`） |
| `createdAt` | `created_at` | `INTEGER` / `TIMESTAMPTZ` | NO | 请求创建时刻 |
| `updatedAt` | `updated_at` | `INTEGER` / `TIMESTAMPTZ` | NO | 最后更新时刻 |

**新增索引**：
- `idx_run_interactions_run_created ON run_interactions (run_id, created_at ASC)`：按 `runId` 查全部交互与审计。
- `idx_run_interactions_session_status ON run_interactions (session_id, status)`：按会话查等待请求。
- `idx_run_interactions_status_expires ON run_interactions (status, expires_at ASC)`：到期清扫器高效拉取过期 `PENDING` 行。
- `idx_run_interactions_phase_outcome ON run_interactions (execution_phase, execution_outcome)`：重启恢复扫描 `DISPATCHING` / `UNKNOWN` 动作。

### 2.3 `SuspendedRunState` JSON Schema（存于 `runs.suspended_state_json`）

```json
{
  "schemaVersion": 1,
  "iterationIndex": 0,
  "maxIterations": 10,
  "pendingUserMessageAppended": true,
  "pendingToolCalls": [
    {
      "id": "call_1",
      "name": "notify",
      "argumentsJson": "{\"channel\":\"ops\",\"content\":\"发布完成\"}"
    }
  ],
  "currentToolCallIndex": 0,
  "completedToolResults": [],
  "waitingRequestId": "req_01j8a9...",
  "expectedSessionHistoryVersion": 2,
  "activeBudgetMs": 60000,
  "activeElapsedMs": 10000,
  "suspendedAtEpochMs": 1796292930000,
  "toolGrant": {
    "directTools": ["ask_user", "notify"],
    "delegatableTools": [],
    "discoverableCatalog": [],
    "revokedTools": []
  }
}
```

> 安全说明：`pendingToolCalls[*].argumentsJson` 仅存在于服务端受控数据库列 `runs.suspended_state_json` 用于恢复执行，**绝不**通过 `GET /api/v1/runs/{runId}` 或 `GET /api/v1/runs/{runId}/interactions` 对外回显；对外视图一律只输出 `paramsSummary`（已脱敏）与 `paramsHash`。

## 3. 状态机与合法迁移表

### 3.1 `InteractionStatus` 状态机（唯一一次离开 `PENDING`）

```mermaid
stateDiagram-v2
    [*] --> PENDING : 挂起建单 (version=0)
    PENDING --> ANSWERED : 合法答复 (QUESTION, CAS version)
    PENDING --> APPROVED : 合法批准 (APPROVAL, CAS version)
    PENDING --> DENIED : 合法拒绝 (APPROVAL, CAS version)
    PENDING --> EXPIRED : now >= expiresAt (CAS version)
    PENDING --> CANCELLED : 主动取消 / 恢复状态损坏 (CAS version)

    ANSWERED --> [*]
    APPROVED --> [*]
    DENIED --> [*]
    EXPIRED --> [*]
    CANCELLED --> [*]
```

| 当前状态 | 触发事件 | 目标状态 | CAS 条件 | 副产物与幂等/冲突规则 |
| --- | --- | --- | --- | --- |
| *(无)* | `createPending()` | `PENDING` | 新建主键 `request_id`，`version = 0` | 同步 `runs` 进入 `WAITING_INPUT` 并写 `waiting_request_id` |
| `PENDING` | `respond(ANSWER)` | `ANSWERED` | `type='QUESTION'`、`now < expires_at`、`status='PENDING' AND version=?` | `version+1`；写 `decided_by` / `decision_payload_json` / `decided_at`；触发 `runs` `WAITING_INPUT → RUNNING` 恢复 |
| `PENDING` | `respond(APPROVE)` | `APPROVED` | `type='APPROVAL'`、`now < expires_at`、`status='PENDING' AND version=?` | `version+1`；`execution_phase='PRE_EXEC'`；触发 `runs` `WAITING_INPUT → RUNNING` 恢复 |
| `PENDING` | `respond(DENY)` | `DENIED` | `type='APPROVAL'`、`now < expires_at`、`status='PENDING' AND version=?` | `version+1`；`execution_outcome='NONE'`；触发 `runs` 恢复并将拒绝回填给模型 |
| `PENDING` | `expire()` | `EXPIRED` | `now >= expires_at`、`status='PENDING' AND version=?` | `version+1`；`runs` 单终态 CAS → `TIMED_OUT(INTERACTION_WAIT_EXPIRED)` |
| `PENDING` | `cancel()` | `CANCELLED` | 授权取消或恢复状态损坏、`status='PENDING' AND version=?` | `version+1`；`runs` 单终态 CAS → `CANCELLED(USER_CANCELLED)` 或 `FAILED(RESUME_STATE_INVALID)` |
| `ANSWERED`/`APPROVED`/`DENIED` | 相同主体 + 相同规范决定重放 | *(不变)* | CAS 影响 0 行 + 重读精确匹配 | **幂等返回 `200 OK`（`idempotentReplay=true`），不再次恢复、不再次执行** |
| 非 `PENDING` | 不同决定 / 过期后或取消后提交 | *(不变)* | CAS 影响 0 行 + 不匹配 | **返回 `409 Conflict`（`InteractionConflictException`），绝不覆盖已生效决定** |

### 3.2 `RunStatus` 扩展迁移（衔接 018 唯一终态契约）

```mermaid
stateDiagram-v2
    RUNNING --> WAITING_INPUT : 挂起 (存 suspended_state_json + waiting_request_id, 释锁与线程)
    WAITING_INPUT --> RUNNING : 合法决定赢得 CAS (清 waiting_request_id, 续算剩余活动预算)
    WAITING_INPUT --> TIMED_OUT : 等待到期 (INTERACTION_WAIT_EXPIRED)
    WAITING_INPUT --> CANCELLED : 主动取消 (USER_CANCELLED)
    WAITING_INPUT --> FAILED : 恢复状态无效 (RESUME_STATE_INVALID)
    RUNNING --> TIMED_OUT : 累计活跃预算超限 (ACTIVE_BUDGET_EXCEEDED)
    RUNNING --> FAILED : 重启对账外部结果未知 (EXTERNAL_ACTION_OUTCOME_UNKNOWN)
```

- **018 唯一终态不变量零破坏**：`WAITING_INPUT` 是非终态，不发布 `RUN_TERMINAL`；一次运行从受理到结束（无论中间挂起恢复多少次）始终只拥有同一 `runId`，且最终**有且仅有一条 `RUN_TERMINAL`**。
- **批准执行阶段迁移**（仅 `APPROVED`）：`PRE_EXEC → DISPATCHING(outcome=UNKNOWN) → COMPLETED(outcome=CONFIRMED)`；若门禁拦截或执行前取消则 `PRE_EXEC → NONE(outcome=NONE, invalidation_reason=...)`；若崩溃在 `DISPATCHING` 后重启对账，收敛为 `RECONCILED(outcome=CONFIRMED)` 或 `RECONCILED_UNKNOWN(outcome=UNKNOWN)`。

## 4. Flyway V11 双轨迁移脚本

### 4.1 SQLite：`sableos-storage/src/main/resources/db/migration/sqlite/V11__run_interactions.sql`

```sql
-- V11: 022-web-interaction-approval 交互等待与审批持久化表 + runs 挂起状态扩展列。
-- SQLite 严格遵守「仅 ADD COLUMN（可空）、不 DROP COLUMN / ADD CONSTRAINT」。

CREATE TABLE IF NOT EXISTS run_interactions (
    request_id                   TEXT    PRIMARY KEY,
    run_id                       TEXT    NOT NULL,
    session_id                   TEXT    NOT NULL,
    trace_id                     TEXT,
    interaction_type             TEXT    NOT NULL,
    status                       TEXT    NOT NULL,
    initiator_principal_id       TEXT    NOT NULL,
    eligible_principals_json     TEXT    NOT NULL DEFAULT '[]',
    eligible_roles_json          TEXT    NOT NULL DEFAULT '[]',
    tool_call_id                 TEXT    NOT NULL,
    tool_name                    TEXT    NOT NULL,
    logical_target               TEXT,
    resolved_target              TEXT,
    target_version               TEXT,
    params_hash                  TEXT,
    params_summary               TEXT,
    prompt_payload_json          TEXT    NOT NULL,
    decided_by_principal_id      TEXT,
    decision_payload_json        TEXT,
    decision_note                TEXT,
    decided_at                   INTEGER,
    execution_phase              TEXT    NOT NULL DEFAULT 'NONE',
    execution_outcome            TEXT    NOT NULL DEFAULT 'NONE',
    execution_tool_invocation_id INTEGER,
    invalidation_reason          TEXT,
    version                      INTEGER NOT NULL DEFAULT 0,
    expires_at                   INTEGER NOT NULL,
    created_at                   INTEGER NOT NULL,
    updated_at                   INTEGER NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_run_interactions_run_created
    ON run_interactions (run_id, created_at ASC);
CREATE INDEX IF NOT EXISTS idx_run_interactions_session_status
    ON run_interactions (session_id, status);
CREATE INDEX IF NOT EXISTS idx_run_interactions_status_expires
    ON run_interactions (status, expires_at ASC);
CREATE INDEX IF NOT EXISTS idx_run_interactions_phase_outcome
    ON run_interactions (execution_phase, execution_outcome);

ALTER TABLE runs ADD COLUMN waiting_request_id TEXT;
ALTER TABLE runs ADD COLUMN suspended_state_json TEXT;

CREATE INDEX IF NOT EXISTS idx_runs_session_status
    ON runs (session_id, status);
```

### 4.2 PostgreSQL：`sableos-storage/src/main/resources/db/migration/postgresql/V11__run_interactions.sql`

```sql
-- V11: 022-web-interaction-approval 交互等待与审批持久化表 + runs 挂起状态扩展列。

CREATE TABLE IF NOT EXISTS run_interactions (
    request_id                   VARCHAR(64)  PRIMARY KEY,
    run_id                       VARCHAR(64)  NOT NULL,
    session_id                   VARCHAR(255) NOT NULL,
    trace_id                     VARCHAR(64),
    interaction_type             VARCHAR(16)  NOT NULL,
    status                       VARCHAR(16)  NOT NULL,
    initiator_principal_id       VARCHAR(128) NOT NULL,
    eligible_principals_json     TEXT         NOT NULL DEFAULT '[]',
    eligible_roles_json          TEXT         NOT NULL DEFAULT '[]',
    tool_call_id                 VARCHAR(128) NOT NULL,
    tool_name                    VARCHAR(128) NOT NULL,
    logical_target               VARCHAR(255),
    resolved_target              TEXT,
    target_version               VARCHAR(128),
    params_hash                  VARCHAR(128),
    params_summary               TEXT,
    prompt_payload_json          TEXT         NOT NULL,
    decided_by_principal_id      VARCHAR(128),
    decision_payload_json        TEXT,
    decision_note                TEXT,
    decided_at                   TIMESTAMPTZ,
    execution_phase              VARCHAR(32)  NOT NULL DEFAULT 'NONE',
    execution_outcome            VARCHAR(16)  NOT NULL DEFAULT 'NONE',
    execution_tool_invocation_id BIGINT,
    invalidation_reason          VARCHAR(64),
    version                      BIGINT       NOT NULL DEFAULT 0,
    expires_at                   TIMESTAMPTZ  NOT NULL,
    created_at                   TIMESTAMPTZ  NOT NULL,
    updated_at                   TIMESTAMPTZ  NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_run_interactions_run_created
    ON run_interactions (run_id, created_at ASC);
CREATE INDEX IF NOT EXISTS idx_run_interactions_session_status
    ON run_interactions (session_id, status);
CREATE INDEX IF NOT EXISTS idx_run_interactions_status_expires
    ON run_interactions (status, expires_at ASC);
CREATE INDEX IF NOT EXISTS idx_run_interactions_phase_outcome
    ON run_interactions (execution_phase, execution_outcome);

ALTER TABLE runs ADD COLUMN IF NOT EXISTS waiting_request_id VARCHAR(64);
ALTER TABLE runs ADD COLUMN IF NOT EXISTS suspended_state_json TEXT;

CREATE INDEX IF NOT EXISTS idx_runs_session_status
    ON runs (session_id, status);
```

## 5. 审计关联与数据完整性不变量

1. **按原 `run_id` 全链路贯通**：
   - `run_interactions.run_id` 固定指向产生该请求的原 `runs.run_id`；
   - 恢复执行后的所有后续模型调用（`llm_calls.run_id`）与工具执行/拒绝/未知对账审计（`tool_invocations.run_id` + `tool_call_id`）全部归属同一原 `run_id`；
   - `run_interactions.execution_tool_invocation_id` 精确指向该次已批准动作对应的 `tool_invocations.id`，可双向对账执行次数（至多 1 次）。
2. **乐观锁防并发覆写**：`RunInteractionEntity` 同样实现 `Persistable<String>`（对齐 `RunEntity`/`SessionEntity`）；所有状态变更必须通过 Repository 的条件 JPQL/SQL `UPDATE ... WHERE request_id = ? AND status = ? AND version = ?` 完成，绝不做先读后全量 `save` 覆盖。
3. **单会话单活跃等待**：`SessionBusyGuard` 在创建新运行前拒绝同会话的新请求；同一 `run_id` 在同一时刻至多只有一条 `PENDING` 的 `run_interactions` 记录。
4. **敏感信息零落明文摘要**：`params_summary`、`prompt_payload_json`、`resolved_target` 在落库前一律经 `SensitiveDataSanitizer` 脱敏，保证任何查询接口、SSE 事件与审计对账均不泄露凭据。
