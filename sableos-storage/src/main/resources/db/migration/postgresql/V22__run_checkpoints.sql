-- V22: 057-run-checkpoint-resume 普通任务的断点续执行：带版本的运行快照（PostgreSQL 档）。
-- 手工维护脚本是表结构唯一权威——禁止用 ddl-auto 改结构。
-- 同一 run 的 version 单调递增，由 (run_id, version) 唯一索引兜底；终态快照 status=COMPLETE 后不再接受 RUNNING 写入。
-- payload_json 一律脱敏、无密钥：用户消息只留长度 + SHA-256 + 短预览，工具参数复用 048 的最小化口径。

CREATE TABLE IF NOT EXISTS run_checkpoints (
    checkpoint_id   VARCHAR(64)   PRIMARY KEY,
    run_id          VARCHAR(64)   NOT NULL,
    session_id      VARCHAR(255)  NOT NULL,
    version         BIGINT        NOT NULL,
    kind            VARCHAR(32)   NOT NULL,
    status          VARCHAR(16)   NOT NULL,
    terminal_phase  VARCHAR(16),
    payload_json    TEXT          NOT NULL,
    created_at      TIMESTAMPTZ   NOT NULL
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_run_checkpoints_run_version
    ON run_checkpoints (run_id, version);
CREATE INDEX IF NOT EXISTS idx_run_checkpoints_session_created
    ON run_checkpoints (session_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_run_checkpoints_run_version_desc
    ON run_checkpoints (run_id, version DESC);
CREATE INDEX IF NOT EXISTS idx_run_checkpoints_run_created
    ON run_checkpoints (run_id, created_at DESC);
