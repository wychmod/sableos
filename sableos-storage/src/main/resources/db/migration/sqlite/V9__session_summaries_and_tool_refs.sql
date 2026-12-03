-- V9: 019-context-budget 上下文预算大结果引用与版本化会话摘要（SQLite 档）
-- 手工维护脚本是表结构唯一权威——禁止用 ddl-auto 改结构。
-- 时间戳列统一采用 INTEGER（Unix 毫秒），与 V1–V8 口径一致。

CREATE TABLE IF NOT EXISTS tool_result_refs (
    ref_id               TEXT    PRIMARY KEY,
    session_id           TEXT    NOT NULL,
    run_id               TEXT,
    tool_invocation_id   INTEGER,
    tool_call_id         TEXT,
    message_index        INTEGER NOT NULL,
    tool_name            TEXT    NOT NULL,
    original_chars       INTEGER NOT NULL,
    original_tokens_est  INTEGER NOT NULL,
    snippet_text         TEXT    NOT NULL,
    content_sha256       TEXT    NOT NULL,
    storage_kind         TEXT    NOT NULL,
    cached_content       TEXT,
    artifact_id          TEXT,
    status               TEXT    NOT NULL,
    created_at           INTEGER NOT NULL,
    expires_at           INTEGER,
    CONSTRAINT uq_tool_result_refs_session_msg UNIQUE (session_id, message_index)
);

CREATE INDEX IF NOT EXISTS idx_tool_result_refs_session_created
    ON tool_result_refs (session_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_tool_result_refs_run_id
    ON tool_result_refs (run_id);
CREATE INDEX IF NOT EXISTS idx_tool_result_refs_artifact_id
    ON tool_result_refs (artifact_id);

CREATE TABLE IF NOT EXISTS session_summaries (
    id                   INTEGER PRIMARY KEY AUTOINCREMENT,
    session_id           TEXT    NOT NULL,
    summary_version      INTEGER NOT NULL,
    history_version      INTEGER NOT NULL,
    covered_until_index  INTEGER NOT NULL,
    covered_digest       TEXT    NOT NULL,
    summary_text         TEXT,
    summary_tokens       INTEGER NOT NULL,
    status               TEXT    NOT NULL,
    run_id               TEXT,
    llm_call_id          INTEGER,
    error_message        TEXT,
    created_at           INTEGER NOT NULL,
    updated_at           INTEGER NOT NULL,
    CONSTRAINT uq_session_summaries_session_ver UNIQUE (session_id, summary_version)
);

CREATE INDEX IF NOT EXISTS idx_session_summaries_session_status
    ON session_summaries (session_id, status, summary_version DESC);
CREATE INDEX IF NOT EXISTS idx_session_summaries_run_id
    ON session_summaries (run_id);
