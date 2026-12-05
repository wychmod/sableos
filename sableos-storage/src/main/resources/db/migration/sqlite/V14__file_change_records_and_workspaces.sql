-- V14: 文件变更记录与任务隔离工作区（025-safe-file-changes）
-- 手工维护脚本是表结构唯一权威——禁止用 ddl-auto 改结构。

CREATE TABLE IF NOT EXISTS task_workspaces (
    workspace_id          TEXT    PRIMARY KEY,
    work_order_id         TEXT,
    run_id                TEXT,
    session_id            TEXT,
    owner_principal_id    TEXT,
    workspace_type        TEXT    NOT NULL,  -- DIRECTORY | GIT_WORKTREE
    root_path             TEXT    NOT NULL,  -- 规范真实路径（统一 / 分隔）
    source_repo_path      TEXT,              -- GIT_WORKTREE 时非空
    base_ref              TEXT,              -- GIT_WORKTREE 基线分支/提交
    branch_name           TEXT,              -- GIT_WORKTREE 独立分支名
    status                TEXT    NOT NULL,  -- ACTIVE | CLEANED | CLEANUP_FAILED
    cleanup_reason        TEXT,
    cleaned_by            TEXT,
    created_at            INTEGER NOT NULL,
    updated_at            INTEGER NOT NULL,
    cleaned_at            INTEGER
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
    change_id                TEXT    PRIMARY KEY,
    run_id                   TEXT    NOT NULL,
    session_id               TEXT    NOT NULL,
    workspace_id             TEXT,
    tool_call_id             TEXT,
    tool_name                TEXT    NOT NULL,  -- write_file | edit_file | multi_edit | file_change_rollback
    operation_type           TEXT    NOT NULL,  -- CREATE | WRITE | EDIT | MULTI_EDIT | ROLLBACK_RESTORE | ROLLBACK_DELETE
    attribution              TEXT    NOT NULL,  -- CONFIRMED | UNCONFIRMED
    change_seq               INTEGER NOT NULL,  -- 同一 run_id 内单调递增序号（1-based）
    requested_path           TEXT    NOT NULL,
    resolved_real_path       TEXT    NOT NULL,
    pre_exists               INTEGER NOT NULL,  -- 0 | 1
    pre_version_hash         TEXT,              -- SHA-256 hex，新建前为 NULL
    pre_size_bytes           INTEGER,
    pre_mtime_epoch_ms       INTEGER,
    pre_file_key             TEXT,
    post_exists              INTEGER NOT NULL,  -- 0 | 1
    post_version_hash        TEXT,              -- SHA-256 hex
    post_size_bytes          INTEGER,
    post_mtime_epoch_ms      INTEGER,
    post_file_key            TEXT,
    diff_sha256              TEXT    NOT NULL,
    diff_preview             TEXT,              -- 脱敏且有界截断的统一 diff 预览
    approval_interaction_id  TEXT,              -- 022 关联的审批请求 ID（可选）
    snapshot_artifact_id     TEXT,              -- 034 temporary_artifacts.artifact_id（可选）
    snapshot_path            TEXT,              -- 写前快照受控路径（可选）
    protection_level         TEXT    NOT NULL,  -- FULL_LOCAL_MANDATORY | FULL_LOCAL_COOPERATIVE | UNPROTECTED
    rollback_status          TEXT    NOT NULL,  -- ACTIVE | ROLLED_BACK | ROLLBACK_CONFLICT | ROLLBACK_BLOCKED | SNAPSHOT_EXPIRED | NOT_APPLICABLE
    rollback_conflict_reason TEXT,
    rollback_actual_hash     TEXT,              -- 发生冲突时记录磁盘当前实际版本哈希
    rolled_back_by           TEXT,
    rolled_back_at           INTEGER,
    rollback_trace_id        TEXT,
    trace_id                 TEXT,
    created_at               INTEGER NOT NULL,
    updated_at               INTEGER NOT NULL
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
