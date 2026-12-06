-- V17: 运行时生命周期 Hook 规则与执行审计（029-runtime-lifecycle-hooks）
-- 手工维护脚本是表结构唯一权威——禁止用 ddl-auto 改结构。
-- hook_rules：运行时生命周期 Hook 规则配置。排序键为 (priority ASC, created_at ASC, id ASC)；
--             时间列采用 INTEGER 毫秒以兼容 sqlite-jdbc。
-- hook_executions：生命周期 Hook 独立审计表与原子去重表。
--             UNIQUE (hook_id, event_id) 保证重放或并发投递同一事件对同一 Hook 至多执行一次；
--             故意不建 ON DELETE CASCADE 外键，确保规则删除后历史审计永久留存。

CREATE TABLE IF NOT EXISTS hook_rules (
    id                         TEXT PRIMARY KEY,
    name                       TEXT NOT NULL UNIQUE,
    description                TEXT,
    hook_point                 TEXT NOT NULL,
    priority                   INTEGER NOT NULL DEFAULT 100,
    enabled                    INTEGER NOT NULL DEFAULT 1,
    scope_profiles_json        TEXT NOT NULL DEFAULT '[]',
    scope_tools_json           TEXT NOT NULL DEFAULT '[]',
    allowed_input_fields_json  TEXT NOT NULL DEFAULT '[]',
    action_type                TEXT NOT NULL,
    action_config_json         TEXT NOT NULL DEFAULT '{}',
    allow_external_side_effect INTEGER NOT NULL DEFAULT 0,
    timeout_ms                 INTEGER NOT NULL DEFAULT 2000,
    created_by                 TEXT NOT NULL,
    updated_by                 TEXT NOT NULL,
    created_at                 INTEGER NOT NULL,
    updated_at                 INTEGER NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_hook_rules_point_enabled_priority
    ON hook_rules (hook_point, enabled, priority, created_at, id);

CREATE TABLE IF NOT EXISTS hook_executions (
    id                 INTEGER PRIMARY KEY AUTOINCREMENT,
    hook_id            TEXT NOT NULL,
    hook_name          TEXT NOT NULL,
    hook_point         TEXT NOT NULL,
    action_type        TEXT NOT NULL,
    event_id           TEXT NOT NULL,
    run_id             TEXT,
    session_id         TEXT NOT NULL,
    tool_call_id       TEXT,
    tool_name          TEXT,
    profile_name       TEXT NOT NULL,
    run_mode           TEXT NOT NULL DEFAULT 'NORMAL',
    execution_order    INTEGER NOT NULL DEFAULT 0,
    decision           TEXT,
    status             TEXT NOT NULL,
    execution_mode     TEXT NOT NULL DEFAULT 'REAL',
    reason             TEXT,
    input_summary_json TEXT,
    duration_ms        INTEGER NOT NULL DEFAULT 0,
    trace_id           TEXT,
    created_at         INTEGER NOT NULL,
    finished_at        INTEGER,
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
