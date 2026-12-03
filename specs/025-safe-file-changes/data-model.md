# Data Model: 文件编辑保护、预览与回退（`025-safe-file-changes`）

> Flyway 迁移版本遵循跨规格基线分配：**`V14__file_change_records_and_workspaces.sql`**（双轨维护 `sqlite/` 与 `postgresql/`，`ddl-auto=none`）。

---

## 1. Flyway 双轨 DDL（`V14__file_change_records_and_workspaces.sql`）

### 1.1 SQLite（`sableos-storage/src/main/resources/db/migration/sqlite/V14__file_change_records_and_workspaces.sql`）

```sql
-- V14: 文件变更记录与任务隔离工作区（025-safe-file-changes）
-- 手工维护脚本是表结构唯一权威——禁止用 ddl-auto 改结构。

CREATE TABLE IF NOT EXISTS task_workspaces (
    workspace_id          TEXT    PRIMARY KEY,
    work_order_id         TEXT,
    run_id                TEXT,
    session_id            TEXT,
    owner_principal_id    TEXT,
    workspace_type        TEXT    NOT NULL,  -- DIRECTORY | GIT_WORKTREE
    root_path             TEXT    NOT NULL,  -- 规范真实路径（统一 / 分隔）
    source_repo_path      TEXT,              -- GIT_WORKTREE 时非空
    base_ref              TEXT,              -- GIT_WORKTREE 基线分支/提交
    branch_name           TEXT,              -- GIT_WORKTREE 独立分支名
    status                TEXT    NOT NULL,  -- ACTIVE | CLEANED | CLEANUP_FAILED
    cleanup_reason        TEXT,
    cleaned_by            TEXT,
    created_at            INTEGER NOT NULL,
    updated_at            INTEGER NOT NULL,
    cleaned_at            INTEGER
);

CREATE INDEX IF NOT EXISTS idx_task_workspaces_run_id
    ON task_workspaces (run_id);
CREATE INDEX IF NOT EXISTS idx_task_workspaces_work_order_id
    ON task_workspaces (work_order_id);
CREATE INDEX IF NOT EXISTS idx_task_workspaces_status
    ON task_workspaces (status);
CREATE UNIQUE INDEX IF NOT EXISTS uk_task_workspaces_active_root_path
    ON task_workspaces (root_path)
    WHERE status = 'ACTIVE';

CREATE TABLE IF NOT EXISTS file_change_records (
    change_id                TEXT    PRIMARY KEY,
    run_id                   TEXT    NOT NULL,
    session_id               TEXT    NOT NULL,
    workspace_id             TEXT,
    tool_call_id             TEXT,
    tool_name                TEXT    NOT NULL,  -- write_file | edit_file | multi_edit
    operation_type           TEXT    NOT NULL,  -- CREATE | WRITE | EDIT | MULTI_EDIT
    attribution              TEXT    NOT NULL,  -- CONFIRMED | UNCONFIRMED
    change_seq               INTEGER NOT NULL,  -- 同一 run_id 内单调递增序号（1-based）
    requested_path           TEXT    NOT NULL,
    resolved_real_path       TEXT    NOT NULL,
    pre_exists               INTEGER NOT NULL,  -- 0 | 1
    pre_version_hash         TEXT,              -- SHA-256 hex，新建前为 NULL
    pre_size_bytes           INTEGER,
    pre_mtime_epoch_ms       INTEGER,
    pre_file_key             TEXT,
    post_exists              INTEGER NOT NULL,  -- 0 | 1
    post_version_hash        TEXT,              -- SHA-256 hex
    post_size_bytes          INTEGER,
    post_mtime_epoch_ms      INTEGER,
    post_file_key            TEXT,
    diff_sha256              TEXT    NOT NULL,
    diff_preview             TEXT,              -- 脱敏且有界截断的统一 diff 预览
    approval_interaction_id  TEXT,              -- 022 关联的审批请求 ID（可选）
    snapshot_artifact_id     TEXT,              -- 034 temporary_artifacts.artifact_id（可选）
    snapshot_path            TEXT,              -- 写前快照相对/受控路径（可选）
    protection_level         TEXT    NOT NULL,  -- FULL_LOCAL_MANDATORY | FULL_LOCAL_COOPERATIVE
    rollback_status          TEXT    NOT NULL,  -- ACTIVE | ROLLED_BACK | ROLLBACK_CONFLICT | ROLLBACK_BLOCKED | SNAPSHOT_EXPIRED | NOT_APPLICABLE
    rollback_conflict_reason TEXT,
    rollback_actual_hash     TEXT,              -- 发生冲突时记录磁盘当前实际版本哈希
    rolled_back_by           TEXT,
    rolled_back_at           INTEGER,
    rollback_trace_id        TEXT,
    trace_id                 TEXT,
    created_at               INTEGER NOT NULL,
    updated_at               INTEGER NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_file_change_records_run_seq
    ON file_change_records (run_id, change_seq);
CREATE INDEX IF NOT EXISTS idx_file_change_records_session_id
    ON file_change_records (session_id);
CREATE INDEX IF NOT EXISTS idx_file_change_records_workspace_id
    ON file_change_records (workspace_id);
CREATE INDEX IF NOT EXISTS idx_file_change_records_real_path
    ON file_change_records (resolved_real_path);
CREATE INDEX IF NOT EXISTS idx_file_change_records_snapshot_artifact
    ON file_change_records (snapshot_artifact_id);
```

### 1.2 PostgreSQL（`sableos-storage/src/main/resources/db/migration/postgresql/V14__file_change_records_and_workspaces.sql`）

```sql
-- V14: 文件变更记录与任务隔离工作区（025-safe-file-changes）

CREATE TABLE IF NOT EXISTS task_workspaces (
    workspace_id          VARCHAR(64)   PRIMARY KEY,
    work_order_id         VARCHAR(128),
    run_id                VARCHAR(128),
    session_id            VARCHAR(255),
    owner_principal_id    VARCHAR(128),
    workspace_type        VARCHAR(32)   NOT NULL,
    root_path             TEXT          NOT NULL,
    source_repo_path      TEXT,
    base_ref              VARCHAR(255),
    branch_name           VARCHAR(255),
    status                VARCHAR(32)   NOT NULL,
    cleanup_reason        TEXT,
    cleaned_by            VARCHAR(128),
    created_at            TIMESTAMPTZ   NOT NULL,
    updated_at            TIMESTAMPTZ   NOT NULL,
    cleaned_at            TIMESTAMPTZ
);

CREATE INDEX IF NOT EXISTS idx_task_workspaces_run_id
    ON task_workspaces (run_id);
CREATE INDEX IF NOT EXISTS idx_task_workspaces_work_order_id
    ON task_workspaces (work_order_id);
CREATE INDEX IF NOT EXISTS idx_task_workspaces_status
    ON task_workspaces (status);
CREATE UNIQUE INDEX IF NOT EXISTS uk_task_workspaces_active_root_path
    ON task_workspaces (root_path)
    WHERE status = 'ACTIVE';

CREATE TABLE IF NOT EXISTS file_change_records (
    change_id                VARCHAR(64)   PRIMARY KEY,
    run_id                   VARCHAR(128)  NOT NULL,
    session_id               VARCHAR(255)  NOT NULL,
    workspace_id             VARCHAR(64),
    tool_call_id             VARCHAR(128),
    tool_name                VARCHAR(64)   NOT NULL,
    operation_type           VARCHAR(32)   NOT NULL,
    attribution              VARCHAR(32)   NOT NULL,
    change_seq               INTEGER       NOT NULL,
    requested_path           TEXT          NOT NULL,
    resolved_real_path       TEXT          NOT NULL,
    pre_exists               BOOLEAN       NOT NULL,
    pre_version_hash         VARCHAR(64),
    pre_size_bytes           BIGINT,
    pre_mtime_epoch_ms       BIGINT,
    pre_file_key             VARCHAR(255),
    post_exists              BOOLEAN       NOT NULL,
    post_version_hash        VARCHAR(64),
    post_size_bytes          BIGINT,
    post_mtime_epoch_ms      BIGINT,
    post_file_key            VARCHAR(255),
    diff_sha256              VARCHAR(64)   NOT NULL,
    diff_preview             TEXT,
    approval_interaction_id  VARCHAR(128),
    snapshot_artifact_id     VARCHAR(128),
    snapshot_path            TEXT,
    protection_level         VARCHAR(32)   NOT NULL,
    rollback_status          VARCHAR(32)   NOT NULL,
    rollback_conflict_reason TEXT,
    rollback_actual_hash     VARCHAR(64),
    rolled_back_by           VARCHAR(128),
    rolled_back_at           TIMESTAMPTZ,
    rollback_trace_id        VARCHAR(64),
    trace_id                 VARCHAR(64),
    created_at               TIMESTAMPTZ   NOT NULL,
    updated_at               TIMESTAMPTZ   NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_file_change_records_run_seq
    ON file_change_records (run_id, change_seq);
CREATE INDEX IF NOT EXISTS idx_file_change_records_session_id
    ON file_change_records (session_id);
CREATE INDEX IF NOT EXISTS idx_file_change_records_workspace_id
    ON file_change_records (workspace_id);
CREATE INDEX IF NOT EXISTS idx_file_change_records_real_path
    ON file_change_records (resolved_real_path);
CREATE INDEX IF NOT EXISTS idx_file_change_records_snapshot_artifact
    ON file_change_records (snapshot_artifact_id);
```

---

## 2. 实体说明与跨表关联

### 2.1 `file_change_records`（`FileChangeRecordEntity`）

| 字段 | 类型（Java / DB） | 约束与语义 |
| --- | --- | --- |
| `changeId` | `String` / `PK` | 稳定唯一标识（如 `chg_<ulid/hex>`） |
| `runId` | `String` / `NOT NULL` | 关联 018 `runs.run_id`（无活动运行时由独立上下文生成或回退 `standalone`） |
| `sessionId` | `String` / `NOT NULL` | 关联 `sessions.id` |
| `workspaceId` | `String` / nullable | 若在活动 `TaskWorkspace` 中写入，记录归属 `task_workspaces.workspace_id` |
| `toolCallId` | `String` / nullable | 关联 018/021 `tool_invocations.tool_call_id` |
| `toolName` | `String` / `NOT NULL` | `write_file` / `edit_file` / `multi_edit` |
| `operationType` | `FileOperationType` | `CREATE` / `WRITE` / `EDIT` / `MULTI_EDIT` |
| `attribution` | `FileChangeAttribution` | `CONFIRMED`（经 `FileTools` + `ProtectedFileCommitter` 提交）或 `UNCONFIRMED`（仅用于诊断标记，绝不自动回退） |
| `changeSeq` | `int` / `NOT NULL` | 同一 `runId` 内 1 起算单调递增，回退默认按 `changeSeq DESC` 逆序执行 |
| `requestedPath` | `String` / `NOT NULL` | 工具调用原始路径参数（经控制字符净化） |
| `resolvedRealPath` | `String` / `NOT NULL` | 临界区内解析的规范真实路径，作为回退与 022 审批对账锚点 |
| `pre*` / `post*` | 标量列组 | 写前与写后 `FileVersion` 全部字段（`exists`、`sha256`、`sizeBytes`、`mtimeEpochMs`、`fileKey`） |
| `diffSha256` | `String(64)` / `NOT NULL` | 规范统一 diff + 变更后字节指纹的 SHA-256，与 022 审批绑定值严格一致 |
| `diffPreview` | `String` / nullable | 经 018 `SensitiveDataSanitizer` 脱敏并截断至配置上限（默认 8 KB）的统一 diff 文本 |
| `approvalInteractionId` | `String` / nullable | 关联 022 `run_interactions.interaction_id`（若本次变更经过审批） |
| `snapshotArtifactId` | `String` / nullable | **关联 034 `temporary_artifacts.artifact_id`**（类别 `TASK_SNAPSHOT`）；新建文件为 `null` |
| `snapshotPath` | `String` / nullable | 写前快照文件在 `.sableos/snapshots/` 下的路径；超大文件跳过快照时为 `null` |
| `protectionLevel` | `CommitProtectionLevel` | 本次提交实际达成的保护级别（`FULL_LOCAL_MANDATORY` / `FULL_LOCAL_COOPERATIVE`） |
| `rollbackStatus` | `RollbackStatus` | 当前可回退/已回退状态（见第 3 节状态机） |
| `rollbackConflictReason` / `rollbackActualHash` | `String` / nullable | 回退发生冲突或阻断时的可追溯诊断信息 |
| `rolledBackBy` / `rolledBackAt` / `rollbackTraceId` | 标量列 | 执行回退的已验证主体 `Principal.id`、时间与链路 `traceId` |

### 2.2 `task_workspaces`（`TaskWorkspaceEntity`）

| 字段 | 类型（Java / DB） | 约束与语义 |
| --- | --- | --- |
| `workspaceId` | `String(64)` / `PK` | 安全目录段 `[A-Za-z0-9][A-Za-z0-9_.-]{0,63}`（禁止 `.`/`..`/分隔符） |
| `workOrderId` | `String` / nullable | 关联 023 `work_orders.work_order_id` |
| `runId` | `String` / nullable | 关联 018 `runs.run_id` |
| `sessionId` | `String` / nullable | 关联 `sessions.id` |
| `ownerPrincipalId` | `String` / nullable | 创建并拥有该工作区的可信主体 ID（供 018 授权校验） |
| `workspaceType` | `TaskWorkspaceType` | `DIRECTORY` 或 `GIT_WORKTREE` |
| `rootPath` | `String` / `NOT NULL` | 规范真实路径；`ACTIVE` 状态在表内唯一（`uk_task_workspaces_active_root_path`），确保不同活跃任务绝不复用同一目录 |
| `sourceRepoPath` / `baseRef` / `branchName` | `String` / nullable | 仅 `GIT_WORKTREE` 模式填充 |
| `status` | `TaskWorkspaceStatus` | `ACTIVE` / `CLEANED` / `CLEANUP_FAILED` |
| `cleanupReason` / `cleanedBy` / `cleanedAt` | 标量列 | 清理完成或失败的审计留痕 |

### 2.3 与 034 `temporary_artifacts` 的衔接契约

- 每次对已存在文件执行受保护写入前，`FileSnapshotManager` 落盘快照并调用 `TemporaryArtifactRegistry.register(...)`：
  - `category = ArtifactCategory.TASK_SNAPSHOT`
  - `runId = record.runId()`、`sessionId = record.sessionId()`
  - `storagePath = snapshotPath`、`sizeBytes = preVersion.sizeBytes()`
  - 获得的 `artifactId` 持久化至 `file_change_records.snapshot_artifact_id`。
- 034 清理扫描 `TASK_SNAPSHOT` 时：
  - 活跃运行（`runs.status IN ('ACCEPTED','RUNNING','WAITING_INPUT')`）或活跃回退引用持有的快照受保护不可删除。
  - 若快照已被 034 合法过期清理（状态进入 `CLAIMING_DELETE` 或 `DELETED`），`FileRollbackService` 在回退尝试获取保护引用时收到过期信号，将对应记录置为 `SNAPSHOT_EXPIRED`，**保留原变更记录与审计可查**（不删除 `file_change_records`）。

---

## 3. 状态机

### 3.1 `FileChangeRecord.rollbackStatus` 状态流转

```mermaid
stateDiagram-v2
    [*] --> ACTIVE: 受保护提交成功(CONFIRMED 且具备快照或为 CREATE)
    [*] --> NOT_APPLICABLE: 超大文件跳过快照 或 UNCONFIRMED 记录

    ACTIVE --> ROLLED_BACK: 锁内验证 postVersionHash 匹配且恢复/删除成功
    ACTIVE --> ROLLBACK_CONFLICT: 锁内验证当前磁盘版本不匹配 postVersionHash(外部改动保留)
    ACTIVE --> ROLLBACK_BLOCKED: 沙箱撤销 / 软链越界 / 不受保护文件系统
    ACTIVE --> SNAPSHOT_EXPIRED: 034 快照已被清理或处于 CLAIMING_DELETE

    ROLLBACK_CONFLICT --> ROLLED_BACK: 用户自行复原磁盘至 postVersionHash 后重试回退
    ROLLBACK_BLOCKED --> ROLLED_BACK: 恢复合法沙箱与路径后重试回退
    ROLLED_BACK --> [*]
    SNAPSHOT_EXPIRED --> [*]
    NOT_APPLICABLE --> [*]
```

**状态流转不变量**：
- `ROLLED_BACK` 为终态，重复回退同一已恢复记录幂等返回 `ALREADY_ROLLED_BACK` 且零磁盘写入。
- `attribution == UNCONFIRMED` 绝不允许进入 `ROLLED_BACK`。
- `ROLLBACK_CONFLICT` 绝不修改目标文件，必须原样保留外部改动并在 `rollback_actual_hash` 记录当时实盘哈希。

### 3.2 `TaskWorkspace.status` 状态流转

```mermaid
stateDiagram-v2
    [*] --> ACTIVE: 创建独立目录或 Git worktree 成功
    ACTIVE --> ACTIVE: 清理请求被拒绝(存在活动引用或未提交改动且 force=false)
    ACTIVE --> CLEANED: 引用=0 且 (无未提交改动 或 force=true 确认) 且清理成功
    ACTIVE --> CLEANUP_FAILED: 引用/改动核查通过但 OS/Git 物理移除失败
    CLEANUP_FAILED --> CLEANED: 排障后重新执行清理成功
    CLEANED --> [*]
```

---

## 4. 校验与数据完整性规则

1. **规范路径一致性**：入库前 `resolved_real_path` 与 `task_workspaces.root_path` 统一以规范真实路径存储（分隔符归一为 `/` 用于跨平台展示与唯一索引，运行期转回 `Path.of(...)` 后再 `toRealPath()` 复核）。
2. **禁止 `FileChangeRecord` 物理删除**：即使 034 清理了 `TASK_SNAPSHOT` 快照文件，`file_change_records` 行永久按正式审计策略保留，确保历史变更与回退记录可追溯。
3. **JPA 映射约定**：与既有 `NotifyChannelEntity` / `ToolInvocation` 保持一致——Java 侧时间统一 `Instant`（SQLite 自动映射为 `INTEGER` epoch ms，PostgreSQL 映射为 `TIMESTAMPTZ`）；`FileChangeRecordEntity` 与 `TaskWorkspaceEntity` 置于 `com.sableos.storage.filechange`，由 `SableOsRuntime` 的唯一 `@EntityScan("com.sableos.storage")` 与 `@EnableJpaRepositories("com.sableos.storage")` 自动纳入，不重复声明扫描注解。
