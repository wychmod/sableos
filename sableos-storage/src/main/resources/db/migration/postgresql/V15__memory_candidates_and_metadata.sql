-- V15: 自动记忆候选表与 memory_entries 元信息扩列（027-memory-candidates-recall）
-- 手工维护脚本是表结构唯一权威——禁止用 ddl-auto 改结构。

ALTER TABLE memory_entries ADD COLUMN IF NOT EXISTS source_run_id     VARCHAR(64);
ALTER TABLE memory_entries ADD COLUMN IF NOT EXISTS source_session_id TEXT;
ALTER TABLE memory_entries ADD COLUMN IF NOT EXISTS category          VARCHAR(32);
ALTER TABLE memory_entries ADD COLUMN IF NOT EXISTS expires_at        TIMESTAMPTZ;
ALTER TABLE memory_entries ADD COLUMN IF NOT EXISTS invalidated_at    TIMESTAMPTZ;
ALTER TABLE memory_entries ADD COLUMN IF NOT EXISTS invalidated_by    TEXT;
ALTER TABLE memory_entries ADD COLUMN IF NOT EXISTS correlation_id    VARCHAR(64);

CREATE UNIQUE INDEX IF NOT EXISTS uq_memory_entries_correlation_id
    ON memory_entries (correlation_id)
    WHERE correlation_id IS NOT NULL;

CREATE INDEX IF NOT EXISTS idx_memory_entries_profile_active
    ON memory_entries (profile_name, scope, invalidated_at, expires_at);

CREATE TABLE IF NOT EXISTS memory_candidates (
    id                        VARCHAR(64) PRIMARY KEY,
    profile_name              TEXT        NOT NULL,
    source_run_id             VARCHAR(64),
    source_session_id         TEXT        NOT NULL,
    source_owner_principal_id TEXT,
    source_visibility         VARCHAR(16) NOT NULL DEFAULT 'protected',
    extraction_llm_call_id    BIGINT,
    extraction_trace_id       VARCHAR(64),
    fact_summary              TEXT        NOT NULL,
    approved_content          TEXT,
    category                  VARCHAR(32) NOT NULL DEFAULT 'FACT',
    suggested_scope           VARCHAR(16) NOT NULL DEFAULT 'ARCHIVAL',
    target_scope              VARCHAR(16),
    fact_fingerprint          VARCHAR(64) NOT NULL,
    correlation_id            VARCHAR(64),
    status                    VARCHAR(32) NOT NULL DEFAULT 'PENDING',
    write_stage               VARCHAR(32) NOT NULL DEFAULT 'NONE',
    written_entry_id          VARCHAR(128),
    sensitive_flagged         BOOLEAN     NOT NULL DEFAULT FALSE,
    status_reason             TEXT,
    attempt_count             INTEGER     NOT NULL DEFAULT 0,
    suggested_expires_at      TIMESTAMPTZ,
    expires_at                TIMESTAMPTZ,
    reviewed_by               TEXT,
    reviewed_at               TIMESTAMPTZ,
    created_at                TIMESTAMPTZ NOT NULL,
    updated_at                TIMESTAMPTZ NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_memory_candidates_profile_status
    ON memory_candidates (profile_name, status, created_at);

CREATE INDEX IF NOT EXISTS idx_memory_candidates_source_run
    ON memory_candidates (source_run_id);

CREATE INDEX IF NOT EXISTS idx_memory_candidates_profile_fp
    ON memory_candidates (profile_name, fact_fingerprint);

CREATE UNIQUE INDEX IF NOT EXISTS uq_memory_candidates_correlation_id
    ON memory_candidates (correlation_id)
    WHERE correlation_id IS NOT NULL;

CREATE INDEX IF NOT EXISTS idx_memory_candidates_status_stage
    ON memory_candidates (status, write_stage);
