-- V21: 054-delegation-continuation 只读子会话续派。
-- 手工维护脚本是表结构唯一权威（ddl-auto=none）；时间戳按 Epoch 毫秒 INTEGER 存储。
--
-- 变更点：
--   1. 去掉 child_session_id 的 UNIQUE —— 同一子会话可以对应多张工单（首次 + 多次续派）；
--   2. 保留 child_run_id UNIQUE —— 每张工单的子运行标识仍然唯一；
--   3. 新增 source_work_order_id（可空）：续派工单指向它的来源工单，首次工单为 NULL（不回填历史行）。
--
-- SQLite 不支持 DROP CONSTRAINT，用「建新表 + INSERT ... SELECT + 改名」重建。整个过程在 Flyway
-- 的单个事务里执行；重建前先 DROP TABLE IF EXISTS 临时表，脚本重跑也不会因为残留临时表而失败。

DROP TABLE IF EXISTS work_orders_v21;

CREATE TABLE work_orders_v21 (
    work_order_id       TEXT    PRIMARY KEY,
    parent_run_id       TEXT    NOT NULL,
    parent_session_id   TEXT    NOT NULL,
    child_run_id        TEXT    NOT NULL UNIQUE,
    child_session_id    TEXT    NOT NULL,
    source_work_order_id TEXT,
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

INSERT INTO work_orders_v21 (
    work_order_id, parent_run_id, parent_session_id, child_run_id, child_session_id,
    source_work_order_id, idempotency_key, request_fingerprint, parent_profile_name,
    target_profile_name, mode, depth, owner_principal_id, trace_id, task_title,
    task_input_json, granted_tools_json, workspace_id, budget_ms, status, result_summary,
    error_message, active_duration_ms, prompt_tokens, completion_tokens, total_tokens,
    created_at, started_at, finished_at, updated_at)
SELECT
    work_order_id, parent_run_id, parent_session_id, child_run_id, child_session_id,
    NULL, idempotency_key, request_fingerprint, parent_profile_name,
    target_profile_name, mode, depth, owner_principal_id, trace_id, task_title,
    task_input_json, granted_tools_json, workspace_id, budget_ms, status, result_summary,
    error_message, active_duration_ms, prompt_tokens, completion_tokens, total_tokens,
    created_at, started_at, finished_at, updated_at
FROM work_orders;

DROP TABLE work_orders;

ALTER TABLE work_orders_v21 RENAME TO work_orders;

CREATE INDEX IF NOT EXISTS idx_work_orders_parent_run     ON work_orders (parent_run_id, created_at ASC);
CREATE INDEX IF NOT EXISTS idx_work_orders_parent_session ON work_orders (parent_session_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_work_orders_status         ON work_orders (status);
CREATE INDEX IF NOT EXISTS idx_work_orders_parent_child_session
    ON work_orders (parent_session_id, child_session_id);
CREATE INDEX IF NOT EXISTS idx_work_orders_source
    ON work_orders (source_work_order_id);
