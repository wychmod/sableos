-- V19: 032-provider-failure-recovery 为 llm_calls 追加故障分类与恢复动作审计列（FR-005、SC-001）。
-- 仅追加可空列，100% 兼容 V1~V18 历史审计行（历史行保持 NULL）。
ALTER TABLE llm_calls ADD COLUMN failure_category VARCHAR(32);
ALTER TABLE llm_calls ADD COLUMN recovery_action  VARCHAR(32);
