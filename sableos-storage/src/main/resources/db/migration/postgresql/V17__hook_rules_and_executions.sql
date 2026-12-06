-- V17: 运行时生命周期 Hook 规则与执行审计（029-runtime-lifecycle-hooks）
-- 手工维护脚本是表结构唯一权威——禁止用 ddl-auto 改结构。
-- hook_rules：运行时生命周期 Hook 规则配置，排序键为 (priority ASC, created_at ASC, id ASC)。
-- hook_executions：生命周期 Hook 独立审计表与原子去重表；UNIQUE (hook_id, event_id) 保证重放或并发投递
--                 同一事件对同一 Hook 至多执行一次；故意不建 ON DELETE CASCADE 外键，保证历史审计永久留存。

CREATE TABLE IF NOT EXISTS hook_rules (
    id                         VARCHAR(64)  PRIMARY KEY,
    name                       VARCHAR(128) NOT NULL UNIQUE,
    description                TEXT,
    hook_point                 VARCHAR(32)  NOT NULL,
    priority                   INTEGER      NOT NULL DEFAULT 100,
    enabled                    BOOLEAN      NOT NULL DEFAULT TRUE,
    scope_profiles_json        TEXT         NOT NULL DEFAULT '[]',
    scope_tools_json           TEXT         NOT NULL DEFAULT '[]',
    allowed_input_fields_json  TEXT         NOT NULL DEFAULT '[]',
    action_type                VARCHAR(32)  NOT NULL,
    action_config_json         TEXT         NOT NULL DEFAULT '{}',
    allow_external_side_effect BOOLEAN      NOT NULL DEFAULT FALSE,
    timeout_ms                 INTEGER      NOT NULL DEFAULT 2000,
    created_by                 VARCHAR(128) NOT NULL,
    updated_by                 VARCHAR(128) NOT NULL,
    created_at                 TIMESTAMPTZ  NOT NULL,
    updated_at                 TIMESTAMPTZ  NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_hook_rules_point_enabled_priority
    ON hook_rules (hook_point, enabled, priority, created_at, id);

CREATE TABLE IF NOT EXISTS hook_executions (
    id                 BIGSERIAL    PRIMARY KEY,
    hook_id            VARCHAR(64)  NOT NULL,
    hook_name          VARCHAR(128) NOT NULL,
    hook_point         VARCHAR(32)  NOT NULL,
    action_type        VARCHAR(32)  NOT NULL,
    event_id           VARCHAR(128) NOT NULL,
    run_id             VARCHAR(64),
    session_id         VARCHAR(255) NOT NULL,
    tool_call_id       VARCHAR(128),
    tool_name          VARCHAR(128),
    profile_name       VARCHAR(128) NOT NULL,
    run_mode           VARCHAR(32)  NOT NULL DEFAULT 'NORMAL',
    execution_order    INTEGER      NOT NULL DEFAULT 0,
    decision           VARCHAR(32),
    status             VARCHAR(32)  NOT NULL,
    execution_mode     VARCHAR(32)  NOT NULL DEFAULT 'REAL',
    reason             TEXT,
    input_summary_json TEXT,
    duration_ms        BIGINT       NOT NULL DEFAULT 0,
    trace_id           VARCHAR(64),
    created_at         TIMESTAMPTZ  NOT NULL,
    finished_at        TIMESTAMPTZ,
    CONSTRAINT uq_hook_executions_hook_event UNIQUE (hook_id, event_id)
);

CREATE INDEX IF NOT EXISTS idx_hook_executions_run_id
    ON hook_executions (run_id, created_at, id);

CREATE INDEX IF NOT EXISTS idx_hook_executions_event_id
    ON hook_executions (event_id);

CREATE INDEX IF NOT EXISTS idx_hook_executions_session_id
    ON hook_executions (session_id, created_at);

CREATE INDEX IF NOT EXISTS idx_hook_executions_trace_id
    ON hook_executions (trace_id);
