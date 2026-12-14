-- V22: 057-run-checkpoint-resume 普通任务的断点续执行：带版本的运行快照（SQLite 档）。
-- 手工维护脚本是表结构唯一权威——禁止用 ddl-auto 改结构。
-- 同一 run 的 version 单调递增，由 (run_id, version) 唯一索引兜底；终态快照 status=COMPLETE 后不再接受 RUNNING 写入。
-- payload_json 一律脱敏、无密钥：用户消息只留长度 + SHA-256 + 短预览，工具参数复用 048 的最小化口径。

CREATE TABLE IF NOT EXISTS run_checkpoints (
    checkpoint_id   TEXT    PRIMARY KEY,   -- ckp_ + 24 hex，服务端分配、不可复用
    run_id          TEXT    NOT NULL,      -- 关联 runs.run_id（非级联：历史快照不随运行行删除）
    session_id      TEXT    NOT NULL,      -- 冗余存储，供「按会话列可恢复运行」直接查询
    version         INTEGER NOT NULL,      -- 同一 run 内单调递增，从 1 开始
    kind            TEXT    NOT NULL,      -- TASK_START | PRE_TOOL | POST_TOOL_RESULT | TERMINAL | CANCEL
    status          TEXT    NOT NULL,      -- RUNNING | COMPLETE
    terminal_phase  TEXT,                  -- CANCELLED | FAILED | COMPLETED，非终态快照为空
    payload_json    TEXT    NOT NULL,      -- 已脱敏的快照正文
    created_at      INTEGER NOT NULL       -- Unix 毫秒
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_run_checkpoints_run_version
    ON run_checkpoints (run_id, version);
CREATE INDEX IF NOT EXISTS idx_run_checkpoints_session_created
    ON run_checkpoints (session_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_run_checkpoints_run_version_desc
    ON run_checkpoints (run_id, version DESC);
CREATE INDEX IF NOT EXISTS idx_run_checkpoints_run_created
    ON run_checkpoints (run_id, created_at DESC);
