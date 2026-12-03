-- V8: 018-live-run-events 运行主表、审计 run_id/tool_call_id 关联与会话归属/可见性列。

CREATE TABLE IF NOT EXISTS runs (
    run_id                    VARCHAR(64)  PRIMARY KEY,
    session_id                VARCHAR(255) NOT NULL,
    parent_run_id             VARCHAR(64),
    profile_name              VARCHAR(255) NOT NULL,
    entry_point               VARCHAR(32)  NOT NULL,
    mode                      VARCHAR(16)  NOT NULL DEFAULT 'NORMAL',
    owner_principal_id        VARCHAR(128),
    trace_id                  VARCHAR(64),
    status                    VARCHAR(24)  NOT NULL,
    terminal_reason           VARCHAR(64),
    error_message             TEXT,
    partial_output_incomplete BOOLEAN      NOT NULL DEFAULT FALSE,
    last_seq                  BIGINT       NOT NULL DEFAULT 0,
    accepted_at               TIMESTAMPTZ  NOT NULL,
    started_at                TIMESTAMPTZ,
    deadline_at               TIMESTAMPTZ  NOT NULL,
    finished_at               TIMESTAMPTZ,
    updated_at                TIMESTAMPTZ  NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_runs_session_accepted ON runs (session_id, accepted_at DESC);
CREATE INDEX IF NOT EXISTS idx_runs_status           ON runs (status);
CREATE INDEX IF NOT EXISTS idx_runs_trace_id         ON runs (trace_id);
CREATE INDEX IF NOT EXISTS idx_runs_parent_run_id    ON runs (parent_run_id);

ALTER TABLE llm_calls ADD COLUMN IF NOT EXISTS run_id VARCHAR(64);
ALTER TABLE llm_calls ADD COLUMN IF NOT EXISTS attempt_index INTEGER;
CREATE INDEX IF NOT EXISTS idx_llm_calls_run_id ON llm_calls (run_id);

ALTER TABLE tool_invocations ADD COLUMN IF NOT EXISTS run_id VARCHAR(64);
ALTER TABLE tool_invocations ADD COLUMN IF NOT EXISTS tool_call_id VARCHAR(128);
ALTER TABLE tool_invocations ADD COLUMN IF NOT EXISTS execution_mode VARCHAR(16);
CREATE INDEX IF NOT EXISTS idx_tool_invocations_run_id        ON tool_invocations (run_id);
CREATE INDEX IF NOT EXISTS idx_tool_invocations_run_tool_call ON tool_invocations (run_id, tool_call_id);

ALTER TABLE sessions ADD COLUMN IF NOT EXISTS owner_principal_id VARCHAR(128);
ALTER TABLE sessions ADD COLUMN IF NOT EXISTS visibility VARCHAR(16) NOT NULL DEFAULT 'unprotected';
ALTER TABLE sessions ADD COLUMN IF NOT EXISTS history_version BIGINT NOT NULL DEFAULT 0;
CREATE INDEX IF NOT EXISTS idx_sessions_owner_profile_status_active
    ON sessions (owner_principal_id, profile_name, status, last_active_at DESC);
