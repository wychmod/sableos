-- 020: llm_calls 增加缓存读写用量分解列与归一化终止原因（FR-005、SC-002）。
-- 三态语义：正整数 = 实测值，0 = 上游明确返回零，NULL = 上游未提供（不可用）。
-- 严禁将 cache_read_tokens / cache_write_tokens 重复加回 prompt_tokens / total_tokens。
ALTER TABLE llm_calls ADD COLUMN cache_read_tokens  INTEGER;
ALTER TABLE llm_calls ADD COLUMN cache_write_tokens INTEGER;
ALTER TABLE llm_calls ADD COLUMN finish_reason      VARCHAR(32);
