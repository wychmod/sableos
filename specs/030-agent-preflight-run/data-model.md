# Data Model — Agent 上线前试跑

## V18 试跑扩展记录

两档迁移均命名为 `sableos-storage/src/main/resources/db/migration/{sqlite,postgresql}/V18__preflight_runs.sql`。新增 `preflight_runs`，保持 `ddl-auto=none`。SQLite 的时刻按既有 Epoch 毫秒 `INTEGER` 映射，PostgreSQL 使用 `TIMESTAMPTZ`。文本和子结构采用两档共同支持的 `TEXT` 与有界 JSON 序列化。

| 列 | 约束 | 说明 |
| --- | --- | --- |
| `run_id` | 主键，引用 `runs.run_id`，无级联删除 | 与 018 运行一对一，`mode=PREFLIGHT`，`entry_point=web_preflight` |
| `config_version` | 非空字符串 | 对实际使用的已生效 Profile、静态上下文和对应安全版本标识生成的不透明修订号。输入中的密钥、URL 凭据及底层令牌不得保存或参与公开版本计算 |
| `config_observed_at` | 非空时刻 | 观察并捕获执行输入的时刻 |
| `config_source` | 非空字符串 | 首版仅 `REGISTERED` |
| `policy_revision` | 非空字符串 | 生效试跑策略标识，供对账。实际权限和敏感目标在动作开始前再次检查 |
| `preview_text` | 可空文本 | 脱敏后的首个有效通知正文。没有通知意图时回退到最终回复或最后可用的部分回复。大小有界，可区分截断 |
| `details_json` | 非空，默认 `{}` | 只存安全来源和计划渠道摘要及截断标志，不重复保存模型、工具及 Hook 审计。以工具调用 ID 标识步骤，设置容量上限 |
| `test_delivery_status` | 非空枚举字符串，默认 `NOT_REQUESTED` | 测试接收器状态。判断资格和首次尝试用事务性条件更新 |
| `test_delivery_call_id` | 可空字符串 | 首次取得投递资格的工具调用 ID |
| `test_delivery_target_alias` | 可空字符串 | 首次尝试采用的配置别名。报告显示该别名，禁止从变更后的映射反推历史目标 |
| `test_delivery_at` | 可空时刻 | 投递结果更新时间 |
| `test_delivery_reason` | 可空文本 | 受控错误码或安全摘要，避免落接收器密钥与地址 |
| `updated_at` | 非空时刻 | 报告扩展数据更新时间，用于显示当前观测位置 |

`runId`、`sessionId`、`traceId`、主体及运行阶段以 018 的记录为准。会话是隔离的受保护新会话，使用服务端身份，并通过 `SessionManager` 生成 ID。普通会话入口与列表排除试跑会话，受权的试跑报告入口可按归属查询，试跑会话仍按 017 软归档语义保留。试跑不登记正式调度任务。

工具和模型继续写 `tool_invocations`、`llm_calls`，Hook 继续写 `hook_executions`。查询使用 `run_id`，同一次工具执行同时依据 `tool_call_id` 匹配。一次投递的资格和结果由 V18 的条件更新对账。报告缓存和附件可将来登记为 034 `PREFLIGHT_ARTIFACT`，原始报告断面、关联和审计仍可查。过期状态由附件登记查询得出。

## 状态与事务

| 事件 | 运行状态与报告进度 |
| --- | --- |
| 提交授权并取得配额 | 创建新的受保护会话、018 运行记录与 V18 扩展行。三者成功提交才让执行器运行。事务回滚时没有已接受的试跑 |
| 开始执行 | 运行置 `RUNNING`。快照绑定运行上下文，读写和 Hook 按试跑策略记录 |
| 正常生成 | 018 单终态 `COMPLETED`。测试投递状态独立显示，不用运行成功代替实际投递成功 |
| Provider 失败、取消、到期、重启中断 | 018 写 `FAILED`、`CANCELLED` 或 `TIMED_OUT`。已取得的报告和审计仍可读，显示未完成的正文和步骤 |
| 终态后在途动作收尾 | 禁止开始新的外部动作。已获资格且在途的测试投递允许补真实结果，审计可以收敛，运行状态不得再次迁移 |

投递状态为 `NOT_REQUESTED`、`SIMULATED`、`IN_PROGRESS`、`DELIVERED`、`FAILED`、`UNKNOWN`。首个有效投递意图取得唯一槽位，模拟或明确配置失败同样落出最终结果。仅在 `IN_PROGRESS` 才能补 `DELIVERED`、`FAILED` 或 `UNKNOWN`。进程恢复时将未收敛的 `IN_PROGRESS` 记为 `UNKNOWN`，不会再次发请求。附件清理不会迁移这些状态。
