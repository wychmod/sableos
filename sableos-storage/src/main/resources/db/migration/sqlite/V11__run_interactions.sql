-- V11: 022-web-interaction-approval 人机交互等待表与运行挂起快照列。
-- SQLite 仅新增表 / 可空列，不 DROP COLUMN / ADD CONSTRAINT。

CREATE TABLE IF NOT EXISTS run_interactions (
    request_id                   TEXT    PRIMARY KEY,
    run_id                       TEXT    NOT NULL,
    session_id                   TEXT    NOT NULL,
    trace_id                     TEXT,
    interaction_type             TEXT    NOT NULL,
    status                       TEXT    NOT NULL,
    initiator_principal_id       TEXT,
    eligible_principals_json     TEXT,
    eligible_roles_json          TEXT,
    tool_call_id                 TEXT,
    tool_name                    TEXT,
    logical_target               TEXT,
    resolved_target              TEXT,
    target_version               TEXT,
    params_hash                  TEXT,
    params_summary               TEXT,
    prompt_payload_json          TEXT,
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

CREATE INDEX IF NOT EXISTS idx_run_interactions_run      ON run_interactions (run_id, created_at);
CREATE INDEX IF NOT EXISTS idx_run_interactions_pending  ON run_interactions (status, expires_at);
CREATE INDEX IF NOT EXISTS idx_run_interactions_dispatch ON run_interactions (execution_phase, execution_outcome);

ALTER TABLE runs ADD COLUMN waiting_request_id TEXT;
ALTER TABLE runs ADD COLUMN suspended_state_json TEXT;
CREATE INDEX IF NOT EXISTS idx_runs_waiting_status ON runs (status, session_id);
