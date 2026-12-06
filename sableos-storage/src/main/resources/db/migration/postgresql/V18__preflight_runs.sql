-- V18: 030-agent-preflight-run 试跑报告扩展行。
-- 手工维护脚本是表结构唯一权威——禁止用 ddl-auto 改结构。
-- preflight_runs：与 018 runs 一对一的试跑扩展数据（mode=PREFLIGHT、entry_point=web_preflight）。
--                 run_id 主键引用 runs.run_id，且故意不建 ON DELETE CASCADE：运行记录是审计基线，不允许被级联删除。
--                 时间列使用 TIMESTAMPTZ；test_delivery_status 由事务性条件更新收敛。
--                 只存脱敏正文、安全来源与计划渠道摘要；密钥、真实地址与模型/工具/Hook 审计不落本表。

CREATE TABLE IF NOT EXISTS preflight_runs (
    run_id                     VARCHAR(64)  PRIMARY KEY,
    config_version             VARCHAR(128) NOT NULL,
    config_observed_at         TIMESTAMPTZ  NOT NULL,
    config_source              VARCHAR(32)  NOT NULL,
    policy_revision            VARCHAR(128) NOT NULL,
    preview_text               TEXT,
    preview_truncated          BOOLEAN      NOT NULL DEFAULT FALSE,
    details_json               TEXT         NOT NULL DEFAULT '{}',
    test_delivery_status       VARCHAR(32)  NOT NULL DEFAULT 'NOT_REQUESTED',
    test_delivery_call_id      VARCHAR(128),
    test_delivery_target_alias VARCHAR(128),
    test_delivery_at           TIMESTAMPTZ,
    test_delivery_reason       TEXT,
    updated_at                 TIMESTAMPTZ  NOT NULL,
    CONSTRAINT fk_preflight_runs_run FOREIGN KEY (run_id) REFERENCES runs (run_id)
);

-- 启动对账与「未收敛投递」清单都按状态加时间扫描；run_id 查询由主键覆盖。
CREATE INDEX IF NOT EXISTS idx_preflight_runs_delivery_status
    ON preflight_runs (test_delivery_status, updated_at);
