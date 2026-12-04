-- V11: 022-web-interaction-approval 人机交互等待表与运行挂起快照列。

CREATE TABLE IF NOT EXISTS run_interactions (
    request_id                   VARCHAR(128) PRIMARY KEY,
    run_id                       VARCHAR(64)  NOT NULL,
    session_id                   VARCHAR(255) NOT NULL,
    trace_id                     VARCHAR(64),
    interaction_type             VARCHAR(16)  NOT NULL,
    status                       VARCHAR(16)  NOT NULL,
    initiator_principal_id       VARCHAR(128),
    eligible_principals_json     TEXT,
    eligible_roles_json          TEXT,
    tool_call_id                 VARCHAR(128),
    tool_name                    VARCHAR(128),
    logical_target               VARCHAR(512),
    resolved_target              TEXT,
    target_version               VARCHAR(128),
    params_hash                  VARCHAR(128),
    params_summary               TEXT,
    prompt_payload_json          TEXT,
    decided_by_principal_id      VARCHAR(128),
    decision_payload_json        TEXT,
    decision_note                TEXT,
    decided_at                   TIMESTAMPTZ,
    execution_phase              VARCHAR(24)  NOT NULL DEFAULT 'NONE',
    execution_outcome            VARCHAR(16)  NOT NULL DEFAULT 'NONE',
    execution_tool_invocation_id BIGINT,
    invalidation_reason          VARCHAR(512),
    version                      BIGINT       NOT NULL DEFAULT 0,
    expires_at                   TIMESTAMPTZ  NOT NULL,
    created_at                   TIMESTAMPTZ  NOT NULL,
    updated_at                   TIMESTAMPTZ  NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_run_interactions_run      ON run_interactions (run_id, created_at);
CREATE INDEX IF NOT EXISTS idx_run_interactions_pending  ON run_interactions (status, expires_at);
CREATE INDEX IF NOT EXISTS idx_run_interactions_dispatch ON run_interactions (execution_phase, execution_outcome);

ALTER TABLE runs ADD COLUMN IF NOT EXISTS waiting_request_id VARCHAR(128);
ALTER TABLE runs ADD COLUMN IF NOT EXISTS suspended_state_json TEXT;
CREATE INDEX IF NOT EXISTS idx_runs_waiting_status ON runs (status, session_id);
