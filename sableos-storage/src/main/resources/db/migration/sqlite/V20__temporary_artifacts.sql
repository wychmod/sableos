-- V20: 034-temporary-artifact-retention 临时产物登记、有效引用与清理流水（SQLite 档）
-- 手工维护脚本是表结构唯一权威——禁止用 ddl-auto 改结构。
-- 历史行永不级联删除：已清理产物保留登记与原 ID，供原运行 / 会话回查。

CREATE TABLE IF NOT EXISTS temporary_artifacts (
    artifact_id          TEXT    PRIMARY KEY,   -- art_ + 20 hex，服务端分配、不可复用
    workspace_key        TEXT    NOT NULL,
    category             TEXT    NOT NULL,      -- TOOL_RESULT_CACHE | TASK_SNAPSHOT | PREFLIGHT_ARTIFACT
    storage_key          TEXT    NOT NULL,      -- 类别受管根内的相对键
    source_run_id        TEXT    NOT NULL,
    source_object_id     TEXT    NOT NULL,
    source_session_id    TEXT,
    size_bytes           INTEGER NOT NULL,      -- 非负逻辑字节数
    content_sha256       TEXT    NOT NULL,
    storage_fingerprint  TEXT    NOT NULL,      -- 内部根 + 物理对象身份
    published_at         INTEGER NOT NULL,      -- Unix 毫秒
    retain_until         INTEGER,               -- 单件延长的到期时刻（可空）
    retention_reason     TEXT,
    status               TEXT    NOT NULL,      -- ACTIVE | CLAIMING_DELETE | DELETED | FAILED
    object_state         TEXT    NOT NULL,      -- PRESENT | ABSENT | UNKNOWN
    version              INTEGER NOT NULL,      -- 递增版本，竞争写入的复核条件
    claim_token          TEXT,                  -- 仅 CLAIMING_DELETE 有值
    cleanup_run_id       TEXT,
    claimed_at           INTEGER,
    updated_at           INTEGER NOT NULL,
    deleted_at           INTEGER,
    last_failure_code    TEXT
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
    workspace_key        TEXT    NOT NULL,
    artifact_id          TEXT    NOT NULL,
    reference_id         TEXT    NOT NULL,
    kind                 TEXT    NOT NULL,      -- ACTIVE_RUN | SESSION_USE | ROLLBACK | READ
    owner_id             TEXT,
    created_at           INTEGER NOT NULL,
    runtime_instance_id  TEXT,                  -- 进程内引用记录当前实例；持久业务引用为空
    PRIMARY KEY (workspace_key, artifact_id, reference_id),
    FOREIGN KEY (workspace_key, artifact_id)
        REFERENCES temporary_artifacts (workspace_key, artifact_id)
);

CREATE INDEX IF NOT EXISTS idx_artifact_refs_owner
    ON artifact_protected_references (workspace_key, kind, owner_id);

CREATE TABLE IF NOT EXISTS artifact_cleanup_runs (
    cleanup_run_id       TEXT    PRIMARY KEY,   -- cln_ + 20 hex
    workspace_key        TEXT    NOT NULL,
    status               TEXT    NOT NULL,      -- QUEUED | RUNNING | COMPLETED | PARTIAL_FAILED | FAILED
    executed_by          TEXT    NOT NULL,
    idempotency_key      TEXT    NOT NULL,
    selection_digest     TEXT    NOT NULL,      -- 按排序 ID 计算的摘要
    trace_id             TEXT,
    runtime_instance_id  TEXT,
    requested_at         INTEGER NOT NULL,
    started_at           INTEGER,
    finished_at          INTEGER
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_artifact_cleanup_runs_scope
    ON artifact_cleanup_runs (workspace_key, cleanup_run_id);
CREATE UNIQUE INDEX IF NOT EXISTS uk_artifact_cleanup_runs_idempotency
    ON artifact_cleanup_runs (workspace_key, executed_by, idempotency_key);
CREATE INDEX IF NOT EXISTS idx_artifact_cleanup_runs_status
    ON artifact_cleanup_runs (workspace_key, status, requested_at);

CREATE TABLE IF NOT EXISTS artifact_cleanup_items (
    workspace_key        TEXT    NOT NULL,
    cleanup_run_id       TEXT    NOT NULL,
    artifact_id          TEXT    NOT NULL,
    category             TEXT    NOT NULL,
    requested_size_bytes INTEGER NOT NULL,
    state                TEXT    NOT NULL,      -- PENDING | CLAIMED | DELETED | ALREADY_ABSENT | RETAINED | FAILED
    claim_token          TEXT,
    reason_code          TEXT,
    released_bytes       INTEGER NOT NULL,
    finalized_at         INTEGER,
    PRIMARY KEY (workspace_key, cleanup_run_id, artifact_id),
    FOREIGN KEY (workspace_key, cleanup_run_id)
        REFERENCES artifact_cleanup_runs (workspace_key, cleanup_run_id),
    FOREIGN KEY (workspace_key, artifact_id)
        REFERENCES temporary_artifacts (workspace_key, artifact_id)
);

CREATE INDEX IF NOT EXISTS idx_artifact_cleanup_items_artifact
    ON artifact_cleanup_items (workspace_key, artifact_id);
