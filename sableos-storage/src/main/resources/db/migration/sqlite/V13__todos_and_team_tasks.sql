-- V13: 024-persistent-team-tasks 会话任务清单持久化与共享团队任务底座。
-- 手工维护脚本是表结构唯一权威（ddl-auto=none）；时间戳按 Epoch 毫秒 INTEGER 存储。
-- session_todos 与 team_tasks 物理隔离：todo_write 只读写 session_todos，绝不触碰共享任务三张表。

CREATE TABLE IF NOT EXISTS session_todos (
    session_id  TEXT    PRIMARY KEY,
    items_json  TEXT    NOT NULL,
    item_count  INTEGER NOT NULL DEFAULT 0,
    updated_at  INTEGER NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_session_todos_updated_at ON session_todos (updated_at);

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

CREATE INDEX IF NOT EXISTS idx_team_tasks_scope_status ON team_tasks (scope_id, status, created_at);
CREATE INDEX IF NOT EXISTS idx_team_tasks_work_order   ON team_tasks (work_order_id);
CREATE INDEX IF NOT EXISTS idx_team_tasks_child_run    ON team_tasks (child_run_id);
CREATE INDEX IF NOT EXISTS idx_team_tasks_assignee     ON team_tasks (assignee_principal_id);

CREATE TABLE IF NOT EXISTS team_task_dependencies (
    task_id            TEXT    NOT NULL,
    depends_on_task_id TEXT    NOT NULL,
    scope_id           TEXT    NOT NULL,
    created_at         INTEGER NOT NULL,
    PRIMARY KEY (task_id, depends_on_task_id),
    CHECK (task_id <> depends_on_task_id)
);

CREATE INDEX IF NOT EXISTS idx_team_task_deps_scope      ON team_task_dependencies (scope_id);
CREATE INDEX IF NOT EXISTS idx_team_task_deps_depends_on ON team_task_dependencies (depends_on_task_id);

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

CREATE INDEX IF NOT EXISTS idx_team_task_audit_task  ON team_task_audit (task_id, id);
CREATE INDEX IF NOT EXISTS idx_team_task_audit_scope ON team_task_audit (scope_id, id);

-- SQLite 中 UNIQUE 索引将多个 NULL 视为互不相等，非空 idempotency_key 在同范围内严格唯一
CREATE UNIQUE INDEX IF NOT EXISTS uq_team_task_audit_scope_idem
    ON team_task_audit (scope_id, idempotency_key);
