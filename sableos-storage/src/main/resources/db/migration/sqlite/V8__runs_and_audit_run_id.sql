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
