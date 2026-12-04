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
