-- V21: 054-delegation-continuation 只读子会话续派。
-- 手工维护脚本是表结构唯一权威（ddl-auto=none）；时间戳按 TIMESTAMPTZ 存储。
--
-- 变更点：
--   1. 去掉 child_session_id 的 UNIQUE —— 同一子会话可以对应多张工单（首次 + 多次续派）；
--   2. 保留 child_run_id UNIQUE —— 每张工单的子运行标识仍然唯一；
--   3. 新增 source_work_order_id（可空）：续派工单指向它的来源工单，首次工单为 NULL（不回填历史行）。
--
-- V12 里 UNIQUE 是列内联约束，PostgreSQL 会按 <表>_<列>_key 命名，即
-- work_orders_child_session_id_key。IF EXISTS 只为让脚本在「约束名已被手工改过」的库上不炸；
-- 若该库的约束名不同，需先人工核对再执行——这是部署侧的唯一已知前提。

ALTER TABLE work_orders DROP CONSTRAINT IF EXISTS work_orders_child_session_id_key;

ALTER TABLE work_orders ADD COLUMN IF NOT EXISTS source_work_order_id VARCHAR(64);

CREATE INDEX IF NOT EXISTS idx_work_orders_parent_child_session
    ON work_orders (parent_session_id, child_session_id);

CREATE INDEX IF NOT EXISTS idx_work_orders_source
    ON work_orders (source_work_order_id);
