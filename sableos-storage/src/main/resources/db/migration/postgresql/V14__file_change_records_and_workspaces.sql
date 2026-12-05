-- V14: 文件变更记录与任务隔离工作区（025-safe-file-changes）
-- 手工维护脚本是表结构唯一权威——禁止用 ddl-auto 改结构。

CREATE TABLE IF NOT EXISTS task_workspaces (
    workspace_id          VARCHAR(64)   PRIMARY KEY,
    work_order_id         VARCHAR(128),
    run_id                VARCHAR(128),
    session_id            VARCHAR(255),
    owner_principal_id    VARCHAR(128),
    workspace_type        VARCHAR(32)   NOT NULL,
    root_path             TEXT          NOT NULL,
    source_repo_path      TEXT,
    base_ref              VARCHAR(255),
    branch_name           VARCHAR(255),
    status                VARCHAR(32)   NOT NULL,
    cleanup_reason        TEXT,
    cleaned_by            VARCHAR(128),
    created_at            TIMESTAMPTZ   NOT NULL,
    updated_at            TIMESTAMPTZ   NOT NULL,
    cleaned_at            TIMESTAMPTZ
);

CREATE INDEX IF NOT EXISTS idx_task_workspaces_run_id
    ON task_workspaces (run_id);
CREATE INDEX IF NOT EXISTS idx_task_workspaces_work_order_id
    ON task_workspaces (work_order_id);
CREATE INDEX IF NOT EXISTS idx_task_workspaces_status
    ON task_workspaces (status);
CREATE UNIQUE INDEX IF NOT EXISTS uk_task_workspaces_active_root_path
    ON task_workspaces (root_path)
    WHERE status = 'ACTIVE';

CREATE TABLE IF NOT EXISTS file_change_records (
    change_id                VARCHAR(64)   PRIMARY KEY,
    run_id                   VARCHAR(128)  NOT NULL,
    session_id               VARCHAR(255)  NOT NULL,
    workspace_id             VARCHAR(64),
    tool_call_id             VARCHAR(128),
    tool_name                VARCHAR(64)   NOT NULL,
    operation_type           VARCHAR(32)   NOT NULL,
    attribution              VARCHAR(32)   NOT NULL,
    change_seq               INTEGER       NOT NULL,
    requested_path           TEXT          NOT NULL,
    resolved_real_path       TEXT          NOT NULL,
    pre_exists               BOOLEAN       NOT NULL,
    pre_version_hash         VARCHAR(64),
    pre_size_bytes           BIGINT,
    pre_mtime_epoch_ms       BIGINT,
    pre_file_key             VARCHAR(255),
    post_exists              BOOLEAN       NOT NULL,
    post_version_hash        VARCHAR(64),
    post_size_bytes          BIGINT,
    post_mtime_epoch_ms      BIGINT,
    post_file_key            VARCHAR(255),
    diff_sha256              VARCHAR(64)   NOT NULL,
    diff_preview             TEXT,
    approval_interaction_id  VARCHAR(128),
    snapshot_artifact_id     VARCHAR(128),
    snapshot_path            TEXT,
    protection_level         VARCHAR(32)   NOT NULL,
    rollback_status          VARCHAR(32)   NOT NULL,
    rollback_conflict_reason TEXT,
    rollback_actual_hash     VARCHAR(64),
    rolled_back_by           VARCHAR(128),
    rolled_back_at           TIMESTAMPTZ,
    rollback_trace_id        VARCHAR(64),
    trace_id                 VARCHAR(64),
    created_at               TIMESTAMPTZ   NOT NULL,
    updated_at               TIMESTAMPTZ   NOT NULL
);

-- 序号在同一 run 内必须唯一：同 run 的并发提交落不同条带，重复 seq 会让逆序回退顺序不确定
CREATE UNIQUE INDEX IF NOT EXISTS uk_file_change_records_run_seq
    ON file_change_records (run_id, change_seq);
CREATE INDEX IF NOT EXISTS idx_file_change_records_session_id
    ON file_change_records (session_id);
CREATE INDEX IF NOT EXISTS idx_file_change_records_workspace_id
    ON file_change_records (workspace_id);
CREATE INDEX IF NOT EXISTS idx_file_change_records_real_path
    ON file_change_records (resolved_real_path);
CREATE INDEX IF NOT EXISTS idx_file_change_records_snapshot_artifact
    ON file_change_records (snapshot_artifact_id);
