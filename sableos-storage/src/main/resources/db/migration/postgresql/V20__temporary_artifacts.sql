-- V20: 034-temporary-artifact-retention 临时产物登记、有效引用与清理流水（PostgreSQL 档）
-- 手工维护脚本是表结构唯一权威——禁止用 ddl-auto 改结构。
-- 历史行永不级联删除：已清理产物保留登记与原 ID，供原运行 / 会话回查。

CREATE TABLE IF NOT EXISTS temporary_artifacts (
    artifact_id          VARCHAR(64)   PRIMARY KEY,
    workspace_key        VARCHAR(128)  NOT NULL,
    category             VARCHAR(32)   NOT NULL,
    storage_key          TEXT          NOT NULL,
    source_run_id        VARCHAR(128)  NOT NULL,
    source_object_id     VARCHAR(128)  NOT NULL,
    source_session_id    VARCHAR(255),
    size_bytes           BIGINT        NOT NULL,
    content_sha256       VARCHAR(64)   NOT NULL,
    storage_fingerprint  VARCHAR(255)  NOT NULL,
    published_at         TIMESTAMPTZ   NOT NULL,
    retain_until         TIMESTAMPTZ,
    retention_reason     VARCHAR(64),
    status               VARCHAR(32)   NOT NULL,
    object_state         VARCHAR(32)   NOT NULL,
    version              BIGINT        NOT NULL,
    claim_token          VARCHAR(64),
    cleanup_run_id       VARCHAR(64),
    claimed_at           TIMESTAMPTZ,
    updated_at           TIMESTAMPTZ   NOT NULL,
    deleted_at           TIMESTAMPTZ,
    last_failure_code    VARCHAR(64)
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_temporary_artifacts_scope
    ON temporary_artifacts (workspace_key, artifact_id);
CREATE UNIQUE INDEX IF NOT EXISTS uk_temporary_artifacts_storage
    ON temporary_artifacts (workspace_key, category, storage_key);
CREATE INDEX IF NOT EXISTS idx_temporary_artifacts_preview
    ON temporary_artifacts (workspace_key, category, published_at, artifact_id);
CREATE INDEX IF NOT EXISTS idx_temporary_artifacts_status
    ON temporary_artifacts (workspace_key, status, claimed_at);
CREATE INDEX IF NOT EXISTS idx_temporary_artifacts_source_run
    ON temporary_artifacts (workspace_key, source_run_id);

CREATE TABLE IF NOT EXISTS artifact_protected_references (
    workspace_key        VARCHAR(128)  NOT NULL,
    artifact_id          VARCHAR(64)   NOT NULL,
    reference_id         VARCHAR(128)  NOT NULL,
    kind                 VARCHAR(32)   NOT NULL,
    owner_id             VARCHAR(128),
    created_at           TIMESTAMPTZ   NOT NULL,
    runtime_instance_id  VARCHAR(128),
    PRIMARY KEY (workspace_key, artifact_id, reference_id),
    FOREIGN KEY (workspace_key, artifact_id)
        REFERENCES temporary_artifacts (workspace_key, artifact_id)
);

CREATE INDEX IF NOT EXISTS idx_artifact_refs_owner
    ON artifact_protected_references (workspace_key, kind, owner_id);

CREATE TABLE IF NOT EXISTS artifact_cleanup_runs (
    cleanup_run_id       VARCHAR(64)   PRIMARY KEY,
    workspace_key        VARCHAR(128)  NOT NULL,
    status               VARCHAR(32)   NOT NULL,
    executed_by          VARCHAR(128)  NOT NULL,
    idempotency_key      VARCHAR(128)  NOT NULL,
    selection_digest     VARCHAR(64)   NOT NULL,
    trace_id             VARCHAR(64),
    runtime_instance_id  VARCHAR(128),
    requested_at         TIMESTAMPTZ   NOT NULL,
    started_at           TIMESTAMPTZ,
    finished_at          TIMESTAMPTZ
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_artifact_cleanup_runs_scope
    ON artifact_cleanup_runs (workspace_key, cleanup_run_id);
CREATE UNIQUE INDEX IF NOT EXISTS uk_artifact_cleanup_runs_idempotency
    ON artifact_cleanup_runs (workspace_key, executed_by, idempotency_key);
CREATE INDEX IF NOT EXISTS idx_artifact_cleanup_runs_status
    ON artifact_cleanup_runs (workspace_key, status, requested_at);

CREATE TABLE IF NOT EXISTS artifact_cleanup_items (
    workspace_key        VARCHAR(128)  NOT NULL,
    cleanup_run_id       VARCHAR(64)   NOT NULL,
    artifact_id          VARCHAR(64)   NOT NULL,
    category             VARCHAR(32)   NOT NULL,
    requested_size_bytes BIGINT        NOT NULL,
    state                VARCHAR(32)   NOT NULL,
    claim_token          VARCHAR(64),
    reason_code          VARCHAR(64),
    released_bytes       BIGINT        NOT NULL,
    finalized_at         TIMESTAMPTZ,
    PRIMARY KEY (workspace_key, cleanup_run_id, artifact_id),
    FOREIGN KEY (workspace_key, cleanup_run_id)
        REFERENCES artifact_cleanup_runs (workspace_key, cleanup_run_id),
    FOREIGN KEY (workspace_key, artifact_id)
        REFERENCES temporary_artifacts (workspace_key, artifact_id)
);

CREATE INDEX IF NOT EXISTS idx_artifact_cleanup_items_artifact
    ON artifact_cleanup_items (workspace_key, artifact_id);
