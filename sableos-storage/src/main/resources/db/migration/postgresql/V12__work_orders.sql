-- V12: 023-controlled-agent-delegation 受控子 Agent 委派工单表。
-- 手工维护脚本是表结构唯一权威（ddl-auto=none）；时间戳按 TIMESTAMPTZ 存储。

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
