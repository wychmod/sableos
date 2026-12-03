# Data Model: 任务清单与团队协作（024-persistent-team-tasks）

> 表结构唯一权威是 Flyway 双轨迁移脚本（`sableos-storage/src/main/resources/db/migration/{sqlite,postgresql}/V13__todos_and_team_tasks.sql`），严禁 `ddl-auto` 改结构。
> 时间戳沿用项目既有映射规范：SQLite 使用 `INTEGER`（Epoch 毫秒，对应 `hibernate.type.preferred_instant_jdbc_type: TIMESTAMP`），PostgreSQL 使用 `TIMESTAMPTZ`。

## 1. 实体与关系概览

```mermaid
erDiagram
    sessions ||--o| session_todos : "1:0..1 (session_id, soft-archive keeps row)"
    team_tasks ||--o{ team_task_dependencies : "task_id (outgoing prereqs)"
    team_tasks ||--o{ team_task_dependencies : "depends_on_task_id (incoming dependents)"
    team_tasks ||--o{ team_task_audit : "task_id (immutable audit stream)"
    work_orders ||--o{ team_tasks : "logical ref (work_order_id, nullable)"
    runs ||--o{ team_tasks : "logical ref (child_run_id, nullable)"

    session_todos {
        string session_id PK
        text items_json
        int item_count
        instant updated_at
    }

    team_tasks {
        string task_id PK
        string scope_id
        string scope_type
        string work_order_id "nullable, 023 ref"
        string child_run_id "nullable, 018 ref"
        string session_id "nullable"
        string title
        text description
        string status
        string assignee_principal_id "nullable"
        string created_by_principal_id
        text blocked_reason "nullable"
        long version "optimistic CAS, starts at 1"
        instant created_at
        instant updated_at
        instant completed_at "nullable"
    }

    team_task_dependencies {
        string task_id PK
        string depends_on_task_id PK
        string scope_id
        instant created_at
    }

    team_task_audit {
        long id PK
        string task_id
        string scope_id
        string action
        string actor_principal_id
        string from_status "nullable"
        string to_status
        long from_version "nullable"
        long to_version
        text detail_json
        string idempotency_key "nullable, unique with scope_id"
        string request_fingerprint "nullable"
        string trace_id "nullable"
        instant created_at
    }
```

> **严格隔离说明**：`session_todos` 与 `team_tasks` 在物理表、JPA 实体与服务契约三层完全独立；`todo_write` 仅读写 `session_todos`，绝不触碰 `team_tasks` / `team_task_dependencies` / `team_task_audit`。

## 2. 实体定义与字段校验规则

### 2.1 `SessionTodoEntity` / `session_todos` 表

| 字段（Java） | 列名（SQL） | 类型（SQLite / PG） | 可空 | 约束与语义 |
| --- | --- | --- | --- | --- |
| `sessionId` | `session_id` | `TEXT` / `VARCHAR(255)` | NO | 主键，非自增；与 `sessions.session_id` 同源（`SessionManager.sessionId(...)`）。不设 `ON DELETE CASCADE`，确保会话软归档后清单永久保留供有权者回看 |
| `itemsJson` | `items_json` | `TEXT` / `TEXT` | NO | 有序 JSON 数组，元素结构与 `TodoItem` 完全一致：`[{"content":"...","status":"pending|in_progress|completed","activeForm":"...|null"}]` |
| `itemCount` | `item_count` | `INTEGER` / `INTEGER` | NO | 当前清单条数（`>= 0`），用于运维诊断与快速统计 |
| `updatedAt` | `updated_at` | `INTEGER` / `TIMESTAMPTZ` | NO | 最近一次全量替换时间 |

**写入不变量**：
- 校验规则 100% 沿用 `TodoTools`：`todos` 非 `null`；每项 `content` 非空白；`status` 仅允许 `pending` / `in_progress` / `completed`（区分大小写）；整份清单最多 `1` 个 `in_progress`。
- 空列表 `[]` 调用 `replace(sessionId, List.of())` 时，删除该 `session_id` 的行（仅影响当前 `sessionId`），`get(sessionId)` 返回 `List.of()`。

### 2.2 `TeamTaskEntity` / `team_tasks` 表

| 字段（Java） | 列名（SQL） | 类型（SQLite / PG） | 可空 | 约束与语义 |
| --- | --- | --- | --- | --- |
| `taskId` | `task_id` | `TEXT` / `VARCHAR(64)` | NO | 稳定唯一任务主键，非自增；服务端生成 `tsk_` + 24 位小写 hex（基于 `ThreadLocalRandom`/时间戳，禁 `UUID.randomUUID()`） |
| `scopeId` | `scope_id` | `TEXT` / `VARCHAR(128)` | NO | 所属协作范围标识（工单范围通常为 `work_order_id`，团队范围为团队标识）；非空、长度 ≤ 128 |
| `scopeType` | `scope_type` | `TEXT` / `VARCHAR(16)` | NO | 范围类型：`WORK_ORDER` 或 `TEAM` |
| `workOrderId` | `work_order_id` | `TEXT` / `VARCHAR(64)` | YES | 关联 023 `work_orders.work_order_id`（`scopeType=WORK_ORDER` 时必填，`TEAM` 时可选） |
| `childRunId` | `child_run_id` | `TEXT` / `VARCHAR(64)` | YES | 关联 018/023 子运行 `runs.run_id`，用于对账视图展示执行终态与审计出处 |
| `sessionId` | `session_id` | `TEXT` / `VARCHAR(255)` | YES | 可选关联会话 ID（例如子运行对应的子会话 ID，仅作只读引用，绝不与 `session_todos` 混用） |
| `title` | `title` | `TEXT` / `VARCHAR(256)` | NO | 任务标题，非空白，长度 ≤ 256 |
| `description` | `description` | `TEXT` / `TEXT` | YES | 任务说明，长度 ≤ 8192 |
| `status` | `status` | `TEXT` / `VARCHAR(24)` | NO | 枚举值：`PENDING` / `CLAIMED` / `IN_PROGRESS` / `BLOCKED` / `COMPLETED` / `CANCELLED` |
| `assigneePrincipalId` | `assignee_principal_id` | `TEXT` / `VARCHAR(128)` | YES | 当前负责人/领取人主体 ID（018 `Principal.id()`）；未分派/未领取为 `NULL` |
| `createdByPrincipalId` | `created_by_principal_id` | `TEXT` / `VARCHAR(128)` | NO | 创建人主体 ID（来自 018 服务端验证后的 `Principal.id()`） |
| `blockedReason` | `blocked_reason` | `TEXT` / `TEXT` | YES | 手工声明的阻塞原因（或取消原因补充），长度 ≤ 1024；非空时对账视图直接展示 |
| `version` | `version` | `INTEGER` / `BIGINT` | NO | 乐观并发版本号，初始值 `1`，每次有效变更经条件 SQL 原子 `+1` |
| `createdAt` | `created_at` | `INTEGER` / `TIMESTAMPTZ` | NO | 任务创建时间（来自注入 `Clock`） |
| `updatedAt` | `updated_at` | `INTEGER` / `TIMESTAMPTZ` | NO | 最近一次状态或字段变更时间 |
| `completedAt` | `completed_at` | `INTEGER` / `TIMESTAMPTZ` | YES | 进入 `COMPLETED` 终态的时刻；其它状态为 `NULL` |

### 2.3 `TeamTaskDependencyEntity` / `team_task_dependencies` 表

| 字段（Java） | 列名（SQL） | 类型（SQLite / PG） | 可空 | 约束与语义 |
| --- | --- | --- | --- | --- |
| `taskId` | `task_id` | `TEXT` / `VARCHAR(64)` | NO | 联合主键之一；依赖方任务 ID（必须完成前置后才能进入 `IN_PROGRESS`） |
| `dependsOnTaskId` | `depends_on_task_id` | `TEXT` / `VARCHAR(64)` | NO | 联合主键之一；被依赖的前置任务 ID（`CHECK (task_id <> depends_on_task_id)`） |
| `scopeId` | `scope_id` | `TEXT` / `VARCHAR(128)` | NO | 冗余范围标识，用于按 `scope_id` 一次查出整张依赖图做三色 DFS 判环；必须与两端任务 `scope_id` 一致 |
| `createdAt` | `created_at` | `INTEGER` / `TIMESTAMPTZ` | NO | 依赖建立时间 |

### 2.4 `TeamTaskAuditEntity` / `team_task_audit` 表

| 字段（Java） | 列名（SQL） | 类型（SQLite / PG） | 可空 | 约束与语义 |
| --- | --- | --- | --- | --- |
| `id` | `id` | `INTEGER PRIMARY KEY AUTOINCREMENT` / `BIGSERIAL PRIMARY KEY` | NO | 自增审计流水号，决定同一时间戳下的严格时序 |
| `taskId` | `task_id` | `TEXT` / `VARCHAR(64)` | NO | 目标共享任务 ID |
| `scopeId` | `scope_id` | `TEXT` / `VARCHAR(128)` | NO | 所属范围 ID（便于对账按范围读取与幂等唯一索引） |
| `action` | `action` | `TEXT` / `VARCHAR(32)` | NO | 动作枚举：`CREATED` / `ASSIGNED` / `CLAIMED` / `UPDATED` / `STATUS_CHANGED` / `DEPENDENCIES_UPDATED` / `CANCELLED` |
| `actorPrincipalId` | `actor_principal_id` | `TEXT` / `VARCHAR(128)` | NO | 实际操作者主体 ID（来自 018 服务端已验证 `Principal.id()`，绝不取客户端自报字段） |
| `fromStatus` | `from_status` | `TEXT` / `VARCHAR(24)` | YES | 变更前状态（`CREATED` 时为 `NULL`） |
| `toStatus` | `to_status` | `TEXT` / `VARCHAR(24)` | NO | 变更后状态 |
| `fromVersion` | `from_version` | `INTEGER` / `BIGINT` | YES | 变更前版本号（`CREATED` 时为 `NULL`） |
| `toVersion` | `to_version` | `INTEGER` / `BIGINT` | NO | 变更后版本号 |
| `detailJson` | `detail_json` | `TEXT` / `TEXT` | NO | 结构化变更明细 JSON（如新旧负责人、阻塞原因、增删依赖列表、关联子运行 ID），默认 `'{}'` |
| `idempotencyKey` | `idempotency_key` | `TEXT` / `VARCHAR(128)` | YES | 调用方传入的幂等键；与 `scope_id` 联合唯一，支持安全重试不产生重复状态变化 |
| `requestFingerprint` | `request_fingerprint` | `TEXT` / `VARCHAR(64)` | YES | 规范化请求体的 SHA-256 hex 摘要（仅 `idempotency_key` 非空时写入），防同一键复用于不同载荷 |
| `traceId` | `trace_id` | `TEXT` / `VARCHAR(64)` | YES | 当前链路 `TraceContext.traceId()` |
| `createdAt` | `created_at` | `INTEGER` / `TIMESTAMPTZ` | NO | 变更落库时间（来自注入 `Clock`） |

## 3. 共享任务状态机

```mermaid
stateDiagram-v2
    [*] --> PENDING : create

    PENDING --> CLAIMED : claim (authorized member)
    PENDING --> IN_PROGRESS : start (deps all COMPLETED)
    PENDING --> BLOCKED : mark blocked (with reason)
    PENDING --> CANCELLED : cancel (LEAD/ADMIN)

    CLAIMED --> PENDING : unclaim / release
    CLAIMED --> IN_PROGRESS : start (deps all COMPLETED)
    CLAIMED --> BLOCKED : mark blocked
    CLAIMED --> CANCELLED : cancel (LEAD/ADMIN)

    IN_PROGRESS --> BLOCKED : mark blocked
    IN_PROGRESS --> COMPLETED : complete (sets completed_at)
    IN_PROGRESS --> CANCELLED : cancel (LEAD/ADMIN)

    BLOCKED --> PENDING : unblock (unassigned)
    BLOCKED --> CLAIMED : unblock (assigned)
    BLOCKED --> IN_PROGRESS : resume (deps all COMPLETED)
    BLOCKED --> CANCELLED : cancel (LEAD/ADMIN)

    COMPLETED --> [*]
    CANCELLED --> [*]
```

### 状态流转与前置守卫表

| 当前状态 | 允许目标状态 | 前置守卫条件 | 越界/不满足时异常 |
| --- | --- | --- | --- |
| `PENDING` | `CLAIMED` | 主体具备 `CLAIM` 权；若任务已指定 `assigneePrincipalId`，仅该指定人或 `LEAD` 可领；**允许在依赖未满足前先占坑认领**，或按 `startImmediately=true` 校验前置 | 越权 → `ForbiddenException(403)`；`startImmediately=true` 且前置未完成 → `TaskDependencyException(409)` |
| `PENDING` / `CLAIMED` / `BLOCKED` | `IN_PROGRESS` | **所有前置依赖任务状态必须全部为 `COMPLETED`**；若任务未指定负责人且由 `MEMBER` 发起，自动绑定 `assigneePrincipalId = principal.id()` | 存在任意前置非 `COMPLETED` → `TaskDependencyException(409)`（点名每个未满足前置与状态） |
| `PENDING` / `CLAIMED` / `IN_PROGRESS` | `BLOCKED` | 必须提供非空 `blockedReason`（或由既有 `blockedReason` 保留） | 缺少阻塞原因 → `IllegalArgumentException(400)` |
| `CLAIMED` | `PENDING` | 当前负责人释放或 `LEAD` 收回（可清空或保留 `assigneePrincipalId`） | 越权 → `ForbiddenException(403)` |
| `IN_PROGRESS` | `COMPLETED` | 当前负责人或 `LEAD`；自动写入 `completed_at = now` 并清空临时 `blockedReason`（保留审计轨迹） | 越权 → `ForbiddenException(403)` |
| 非终态任意状态 | `CANCELLED` | 仅 `LEAD` / `ADMIN`；可附 `blockedReason` 记录取消说明 | 非 `LEAD` → `ForbiddenException(403)` |
| `COMPLETED` / `CANCELLED` | 任意状态 | **终态不可逆**（任何状态流转或编辑均拒绝；仅允许查看与对账） | `TaskDependencyException(409)`（说明任务已处终态） |

> **同状态字段更新**：在非终态（`PENDING` / `CLAIMED` / `IN_PROGRESS` / `BLOCKED`）下允许不改 `status` 而仅更新 `title`、`description`、`assigneePrincipalId`（需 `ASSIGN` 权）、`blockedReason`、`childRunId` 或 `dependsOnTaskIds`（需 `ADJUST_DEPENDENCIES` 权）；仍须满足 `version` CAS 并递增 `version + 1`、写一条 `team_task_audit`。

## 4. 并发版本号与幂等约束规则

1. **版本 CAS 原子性**：
   - 更新 `team_tasks` 一律使用条件 SQL：`WHERE task_id = :taskId AND version = :expectedVersion`，命中行数必须等于 `1`，否则抛 `TaskConflictException(taskId, expectedVersion, actualVersion)`。
   - 若请求同时变更依赖边（`dependsOnTaskIds`）：先获取按 `scopeId` 分条的 `ReentrantLock` → 事务内跑三色 DFS 判环 → 执行 `team_tasks` 版本 CAS（`version = version + 1`）→ 替换该 `task_id` 的 `team_task_dependencies` 边 → 写 `team_task_audit` → 提交事务并释放分条锁。若 CAS 失败，整个事务回滚，依赖边不会被脏写。
2. **幂等键约束**：
   - `UNIQUE INDEX uq_team_task_audit_scope_idem ON team_task_audit (scope_id, idempotency_key)` 保证同一范围内同一个非空 `idempotency_key` 最多落库一条审计。
   - 重试请求携带相同 `(scope_id, idempotency_key)`：
     - 指纹与目标 `task_id` 相同 → 幂等返回对应任务快照，不递增 `version`、不再插入审计；
     - 指纹或目标 `task_id` 不同 → 抛 `TaskConflictException`（HTTP `409`）。
3. **无外键跨表耦合原则**：
   - `team_tasks.work_order_id` 与 `team_tasks.child_run_id` 为逻辑外键（带索引、无硬 `FOREIGN KEY`），允许独立 `TEAM` 范围任务与 023 工单任务共存；对账视图按需读取 `WorkOrderStore` / `RunStore`。

## 5. Flyway 双轨迁移脚本（`V13__todos_and_team_tasks.sql`）

### 5.1 SQLite 轨（`sableos-storage/src/main/resources/db/migration/sqlite/V13__todos_and_team_tasks.sql`）

```sql
-- V13：会话任务清单持久化（session_todos）与共享团队任务底座（team_tasks / dependencies / audit）
-- 归属规格：specs/024-persistent-team-tasks（FR-001 ~ FR-006）

CREATE TABLE IF NOT EXISTS session_todos (
    session_id  TEXT    PRIMARY KEY,
    items_json  TEXT    NOT NULL,
    item_count  INTEGER NOT NULL DEFAULT 0,
    updated_at  INTEGER NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_session_todos_updated_at
    ON session_todos (updated_at);

CREATE TABLE IF NOT EXISTS team_tasks (
    task_id                 TEXT    PRIMARY KEY,
    scope_id                TEXT    NOT NULL,
    scope_type              TEXT    NOT NULL,
    work_order_id           TEXT,
    child_run_id            TEXT,
    session_id              TEXT,
    title                   TEXT    NOT NULL,
    description             TEXT,
    status                  TEXT    NOT NULL,
    assignee_principal_id   TEXT,
    created_by_principal_id TEXT    NOT NULL,
    blocked_reason          TEXT,
    version                 INTEGER NOT NULL DEFAULT 1,
    created_at              INTEGER NOT NULL,
    updated_at              INTEGER NOT NULL,
    completed_at            INTEGER
);

CREATE INDEX IF NOT EXISTS idx_team_tasks_scope_status
    ON team_tasks (scope_id, status, created_at);

CREATE INDEX IF NOT EXISTS idx_team_tasks_work_order
    ON team_tasks (work_order_id);

CREATE INDEX IF NOT EXISTS idx_team_tasks_child_run
    ON team_tasks (child_run_id);

CREATE INDEX IF NOT EXISTS idx_team_tasks_assignee
    ON team_tasks (assignee_principal_id);

CREATE TABLE IF NOT EXISTS team_task_dependencies (
    task_id            TEXT    NOT NULL,
    depends_on_task_id TEXT    NOT NULL,
    scope_id           TEXT    NOT NULL,
    created_at         INTEGER NOT NULL,
    PRIMARY KEY (task_id, depends_on_task_id),
    CHECK (task_id <> depends_on_task_id)
);

CREATE INDEX IF NOT EXISTS idx_team_task_deps_scope
    ON team_task_dependencies (scope_id);

CREATE INDEX IF NOT EXISTS idx_team_task_deps_depends_on
    ON team_task_dependencies (depends_on_task_id);

CREATE TABLE IF NOT EXISTS team_task_audit (
    id                  INTEGER PRIMARY KEY AUTOINCREMENT,
    task_id             TEXT    NOT NULL,
    scope_id            TEXT    NOT NULL,
    action              TEXT    NOT NULL,
    actor_principal_id  TEXT    NOT NULL,
    from_status         TEXT,
    to_status           TEXT    NOT NULL,
    from_version        INTEGER,
    to_version          INTEGER NOT NULL,
    detail_json         TEXT    NOT NULL DEFAULT '{}',
    idempotency_key     TEXT,
    request_fingerprint TEXT,
    trace_id            TEXT,
    created_at          INTEGER NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_team_task_audit_task
    ON team_task_audit (task_id, id);

CREATE INDEX IF NOT EXISTS idx_team_task_audit_scope
    ON team_task_audit (scope_id, id);

-- SQLite 中 UNIQUE 索引将多个 NULL 视为互不相等，非空 idempotency_key 在同范围内严格唯一
CREATE UNIQUE INDEX IF NOT EXISTS uq_team_task_audit_scope_idem
    ON team_task_audit (scope_id, idempotency_key);
```

### 5.2 PostgreSQL 轨（`sableos-storage/src/main/resources/db/migration/postgresql/V13__todos_and_team_tasks.sql`）

```sql
-- V13：会话任务清单持久化（session_todos）与共享团队任务底座（team_tasks / dependencies / audit）
-- 归属规格：specs/024-persistent-team-tasks（FR-001 ~ FR-006）

CREATE TABLE IF NOT EXISTS session_todos (
    session_id  VARCHAR(255) PRIMARY KEY,
    items_json  TEXT         NOT NULL,
    item_count  INTEGER      NOT NULL DEFAULT 0,
    updated_at  TIMESTAMPTZ  NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_session_todos_updated_at
    ON session_todos (updated_at);

CREATE TABLE IF NOT EXISTS team_tasks (
    task_id                 VARCHAR(64)  PRIMARY KEY,
    scope_id                VARCHAR(128) NOT NULL,
    scope_type              VARCHAR(16)  NOT NULL,
    work_order_id           VARCHAR(64),
    child_run_id            VARCHAR(64),
    session_id              VARCHAR(255),
    title                   VARCHAR(256) NOT NULL,
    description             TEXT,
    status                  VARCHAR(24)  NOT NULL,
    assignee_principal_id   VARCHAR(128),
    created_by_principal_id VARCHAR(128) NOT NULL,
    blocked_reason          TEXT,
    version                 BIGINT       NOT NULL DEFAULT 1,
    created_at              TIMESTAMPTZ  NOT NULL,
    updated_at              TIMESTAMPTZ  NOT NULL,
    completed_at            TIMESTAMPTZ
);

CREATE INDEX IF NOT EXISTS idx_team_tasks_scope_status
    ON team_tasks (scope_id, status, created_at);

CREATE INDEX IF NOT EXISTS idx_team_tasks_work_order
    ON team_tasks (work_order_id);

CREATE INDEX IF NOT EXISTS idx_team_tasks_child_run
    ON team_tasks (child_run_id);

CREATE INDEX IF NOT EXISTS idx_team_tasks_assignee
    ON team_tasks (assignee_principal_id);

CREATE TABLE IF NOT EXISTS team_task_dependencies (
    task_id            VARCHAR(64)  NOT NULL,
    depends_on_task_id VARCHAR(64)  NOT NULL,
    scope_id           VARCHAR(128) NOT NULL,
    created_at         TIMESTAMPTZ  NOT NULL,
    PRIMARY KEY (task_id, depends_on_task_id),
    CHECK (task_id <> depends_on_task_id)
);

CREATE INDEX IF NOT EXISTS idx_team_task_deps_scope
    ON team_task_dependencies (scope_id);

CREATE INDEX IF NOT EXISTS idx_team_task_deps_depends_on
    ON team_task_dependencies (depends_on_task_id);

CREATE TABLE IF NOT EXISTS team_task_audit (
    id                  BIGSERIAL    PRIMARY KEY,
    task_id             VARCHAR(64)  NOT NULL,
    scope_id            VARCHAR(128) NOT NULL,
    action              VARCHAR(32)  NOT NULL,
    actor_principal_id  VARCHAR(128) NOT NULL,
    from_status         VARCHAR(24),
    to_status           VARCHAR(24)  NOT NULL,
    from_version        BIGINT,
    to_version          BIGINT       NOT NULL,
    detail_json         TEXT         NOT NULL DEFAULT '{}',
    idempotency_key     VARCHAR(128),
    request_fingerprint VARCHAR(64),
    trace_id            VARCHAR(64),
    created_at          TIMESTAMPTZ  NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_team_task_audit_task
    ON team_task_audit (task_id, id);

CREATE INDEX IF NOT EXISTS idx_team_task_audit_scope
    ON team_task_audit (scope_id, id);

-- PostgreSQL 中 UNIQUE 索引默认将多个 NULL 视为互不相等，与 SQLite 轨行为完全等价
CREATE UNIQUE INDEX IF NOT EXISTS uq_team_task_audit_scope_idem
    ON team_task_audit (scope_id, idempotency_key);
```
