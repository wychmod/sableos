-- V13: 024-persistent-team-tasks 会话任务清单持久化与共享团队任务底座。
-- 手工维护脚本是表结构唯一权威（ddl-auto=none）；时间戳按 TIMESTAMPTZ 存储。
-- session_todos 与 team_tasks 物理隔离：todo_write 只读写 session_todos，绝不触碰共享任务三张表。

CREATE TABLE IF NOT EXISTS session_todos (
    session_id  VARCHAR(255) PRIMARY KEY,
    items_json  TEXT         NOT NULL,
    item_count  INTEGER      NOT NULL DEFAULT 0,
    updated_at  TIMESTAMPTZ  NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_session_todos_updated_at ON session_todos (updated_at);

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

CREATE INDEX IF NOT EXISTS idx_team_tasks_scope_status ON team_tasks (scope_id, status, created_at);
CREATE INDEX IF NOT EXISTS idx_team_tasks_work_order   ON team_tasks (work_order_id);
CREATE INDEX IF NOT EXISTS idx_team_tasks_child_run    ON team_tasks (child_run_id);
CREATE INDEX IF NOT EXISTS idx_team_tasks_assignee     ON team_tasks (assignee_principal_id);

CREATE TABLE IF NOT EXISTS team_task_dependencies (
    task_id            VARCHAR(64)  NOT NULL,
    depends_on_task_id VARCHAR(64)  NOT NULL,
    scope_id           VARCHAR(128) NOT NULL,
    created_at         TIMESTAMPTZ  NOT NULL,
    PRIMARY KEY (task_id, depends_on_task_id),
    CHECK (task_id <> depends_on_task_id)
);

CREATE INDEX IF NOT EXISTS idx_team_task_deps_scope      ON team_task_dependencies (scope_id);
CREATE INDEX IF NOT EXISTS idx_team_task_deps_depends_on ON team_task_dependencies (depends_on_task_id);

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

CREATE INDEX IF NOT EXISTS idx_team_task_audit_task  ON team_task_audit (task_id, id);
CREATE INDEX IF NOT EXISTS idx_team_task_audit_scope ON team_task_audit (scope_id, id);

-- PostgreSQL 中 UNIQUE 索引默认将多个 NULL 视为互不相等，与 SQLite 轨行为完全等价
CREATE UNIQUE INDEX IF NOT EXISTS uq_team_task_audit_scope_idem
    ON team_task_audit (scope_id, idempotency_key);
