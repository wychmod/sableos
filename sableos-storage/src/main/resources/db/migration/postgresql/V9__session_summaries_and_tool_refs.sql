-- V9: 019-context-budget 上下文预算大结果引用与版本化会话摘要（PostgreSQL 档）
-- 手工维护脚本是表结构唯一权威——禁止用 ddl-auto 改结构。

CREATE TABLE IF NOT EXISTS tool_result_refs (
    ref_id               VARCHAR(64)  PRIMARY KEY,
    session_id           VARCHAR(255) NOT NULL,
    run_id               VARCHAR(64),
    tool_invocation_id   BIGINT,
    tool_call_id         VARCHAR(128),
    message_index        INTEGER      NOT NULL,
    tool_name            VARCHAR(128) NOT NULL,
    original_chars       INTEGER      NOT NULL,
    original_tokens_est  INTEGER      NOT NULL,
    snippet_text         TEXT         NOT NULL,
    content_sha256       VARCHAR(64)  NOT NULL,
    storage_kind         VARCHAR(32)  NOT NULL,
    cached_content       TEXT,
    artifact_id          VARCHAR(64),
    status               VARCHAR(32)  NOT NULL,
    created_at           TIMESTAMPTZ  NOT NULL,
    expires_at           TIMESTAMPTZ,
    CONSTRAINT uq_tool_result_refs_session_msg UNIQUE (session_id, message_index)
);

CREATE INDEX IF NOT EXISTS idx_tool_result_refs_session_created
    ON tool_result_refs (session_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_tool_result_refs_run_id
    ON tool_result_refs (run_id);
CREATE INDEX IF NOT EXISTS idx_tool_result_refs_artifact_id
    ON tool_result_refs (artifact_id);

CREATE TABLE IF NOT EXISTS session_summaries (
    id                   BIGSERIAL    PRIMARY KEY,
    session_id           VARCHAR(255) NOT NULL,
    summary_version      INTEGER      NOT NULL,
    history_version      BIGINT       NOT NULL,
    covered_until_index  INTEGER      NOT NULL,
    covered_digest       VARCHAR(64)  NOT NULL,
    summary_text         TEXT,
    summary_tokens       INTEGER      NOT NULL,
    status               VARCHAR(32)  NOT NULL,
    run_id               VARCHAR(64),
    llm_call_id          BIGINT,
    error_message        TEXT,
    created_at           TIMESTAMPTZ  NOT NULL,
    updated_at           TIMESTAMPTZ  NOT NULL,
    CONSTRAINT uq_session_summaries_session_ver UNIQUE (session_id, summary_version)
);

CREATE INDEX IF NOT EXISTS idx_session_summaries_session_status
    ON session_summaries (session_id, status, summary_version DESC);
CREATE INDEX IF NOT EXISTS idx_session_summaries_run_id
    ON session_summaries (run_id);
