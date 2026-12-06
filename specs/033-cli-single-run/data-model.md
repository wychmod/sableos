# Data Model: CLI 非交互单次执行（`033-cli-single-run`）

> 本特性**零新增数据库表、零新增 Flyway 迁移脚本**，完全复用既有 `V3__sessions.sql`（含 V8 扩展列）与 `V8__runs_and_audit_run_id.sql`（含 V10/V19 扩展列）的持久化模型。本文定义 `sableos-core` 侧的领域值对象、`--output json` / `--output jsonl` 序列化视图、五类退出码模型以及与既有审计表的映射关系。

---

## 1. 领域实体与值对象（`com.sableos.core.run`）

### 1.1 `SingleRunOutputFormat`（枚举）

| 值 | CLI 参数字面量 | `stdout` 语义 |
| --- | --- | --- |
| `TEXT` | `text`（默认） | 成功时输出最终答复纯文本（UTF-8）；失败/校验错误时 `stdout` 为空，可读错误写 `stderr` |
| `JSON` | `json` | 输出单个固定形状的 `SingleRunOutput` JSON 对象（末尾换行） |
| `JSONL` | `jsonl` | 逐行输出 018 统一 `RunEvent` JSON Lines（每行一个紧凑 JSON 对象）；最终结果仅在唯一 `RUN_TERMINAL` 行出现一次；前置校验失败（无 `runId`）时输出 0 行 |

### 1.2 `SingleRunExitCode`（枚举）

| 枚举名 | 整数码 | 对应 `RunStatus` | 含义 |
| --- | --- | --- | --- |
| `COMPLETED` | `0` | `COMPLETED` | 单次运行正常完成 |
| `FAILED` | `1` | `FAILED` | 执行失败、Provider 故障（含 032 恢复失败）、无人值守交互被拒（`ask_user` / 审批）、运行期异常 |
| `INPUT_ERROR` | `2` | *(无运行 / `REJECTED`)* | 参数/输入前置校验错误（未知 Agent、空/超长输入、互斥参数、非法选项、无效 `--session`） |
| `TIMED_OUT` | `124` | `TIMED_OUT` | 超过有界总执行预算（`--timeout` 或默认配置） |
| `CANCELLED` | `130` | `CANCELLED` | 收到 `SIGINT` / `SIGTERM` 主动取消 |

### 1.3 `SingleRunRequest`（`record`）

| 字段 | 类型 | 必填 | 约束与校验规则 |
| --- | --- | --- | --- |
| `agentName` | `String` | 是 | 非空白；阶段 B 校验必须命中 `ProfileRegistry.get(agentName)` |
| `message` | `String` | 是 | 来自 `--message` 或 `--stdin`；非空白且 `length() <= 32768`（与 `ApiConstraints.requireMessage` 一致） |
| `outputFormat` | `SingleRunOutputFormat` | 是 | 默认 `TEXT`；仅允许 `TEXT` / `JSON` / `JSONL` |
| `timeout` | `Duration` | 是 | 默认 `sableos.cli.run.default-timeout`（`60s`）；`1s <= timeout <= sableos.cli.run.max-timeout`（`3600s`） |
| `sessionId` | `String` | 否 | `null` 表示默认开全新独立会话（`OpenIntent.NEW`）；非空时必须已存在于 `SessionManager` 且 `profileName` 等于 `agentName` |
| `operatorId` | `String` | 是 | 本地操作者标识，默认取 `System.getProperty("user.name", "unknown")` |

### 1.4 `SingleRunUsage`（`record`，三态语义对齐 020）

| 字段 | Java 类型 | JSON 类型 | 语义 |
| --- | --- | --- | --- |
| `promptTokens` | `Integer` | `integer \| null` | 本次 `runId` 全部有效模型调用的输入 token 总和；任意一次缺失则为 `null`；绝不与缓存字段相加 |
| `completionTokens` | `Integer` | `integer \| null` | 本次 `runId` 全部有效模型调用的输出 token 总和；缺失为 `null`，显式零为 `0` |
| `totalTokens` | `Integer` | `integer \| null` | 本次 `runId` 全部有效模型调用的总 token；缺失为 `null`，显式零为 `0` |
| `cacheReadTokens` | `Integer` | `integer \| null` | 缓存命中读取 token 分解口径（020）；缺失为 `null`，显式零为 `0` |
| `cacheWriteTokens` | `Integer` | `integer \| null` | 缓存写入 token 分解口径（020）；缺失为 `null`，显式零为 `0` |
| `llmCallCount` | `int` | `integer` | 归属该 `runId` 的 `llm_calls` 记录条数（含 032 恢复前的失败尝试） |
| `missingFields` | `List<String>` | `string[]` | 值为 `null` 的 token 指标名列表（固定顺序：`promptTokens`, `completionTokens`, `totalTokens`, `cacheReadTokens`, `cacheWriteTokens`）；全部齐全时为 `[]` |

> **序列化不变量**：禁止 `@JsonInclude(Include.NON_NULL)`，所有 7 个字段始终输出，确保 `"completionTokens": null` 与 `"completionTokens": 0` 严格可辨。

### 1.5 `SingleRunError`（`record`，公开脱敏错误）

| 字段 | Java 类型 | JSON 类型 | 说明 |
| --- | --- | --- | --- |
| `code` | `String` | `string` | 稳定机器错误码（见第 3 节错误码表） |
| `message` | `String` | `string` | 经 `SensitiveDataSanitizer.sanitize(...)` 脱敏的人类可读公开错误摘要；不含密钥、Token、原始凭据或 Java 堆栈 |

### 1.6 `SingleRunOutput`（`record`，`--output json` 最终结果视图）

| 字段 | Java 类型 | JSON 类型 | 说明 |
| --- | --- | --- | --- |
| `status` | `String` | `string` | `COMPLETED` \| `FAILED` \| `TIMED_OUT` \| `CANCELLED` \| `REJECTED`（前置校验失败） |
| `exitCode` | `int` | `integer` | 与 `SingleRunExitCode` 一致：`0` / `1` / `2` / `124` / `130` |
| `agent` | `String` | `string \| null` | 目标 Agent 名 |
| `runId` | `String` | `string \| null` | 018 运行标识；`REJECTED`（退出码 `2`）恒为 `null` |
| `sessionId` | `String` | `string \| null` | 017 会话标识；`REJECTED` 恒为 `null` |
| `traceId` | `String` | `string \| null` | W3C 32 位 hex 链路标识；与日志 MDC 及数据库三表 `trace_id` 一致 |
| `reply` | `String` | `string \| null` | `COMPLETED` 时为最终答复文本；非完成态或 `REJECTED` 为 `null` |
| `error` | `SingleRunError` | `object \| null` | 非完成态或 `REJECTED` 时非空；`COMPLETED` 时为 `null` |
| `usage` | `SingleRunUsage` | `object \| null` | 已受理运行返回非空三态用量对象；`REJECTED` 时为 `null` |
| `durationMs` | `long` | `integer` | 端到端执行耗时（毫秒，基于注入 `Clock` 计算，非负）；`REJECTED` 时为 `0` |
| `partialOutputIncomplete` | `boolean` | `boolean` | 非完成态且运行期间已产生过 `TEXT_DELTA` 时为 `true`，否则 `false` |
| `finishedAt` | `Instant` | `string (ISO-8601)` | 终态时间戳（UTC） |

### 1.7 `SingleRunEventLine`（`--output jsonl` 事件行视图）

直接复用 018 的 `RunEvent` 8 字段顶层结构：

| 字段 | Java 类型 | JSON 类型 | 说明 |
| --- | --- | --- | --- |
| `eventId` | `String` | `string` | 全局唯一事件 ID |
| `runId` | `String` | `string` | 与数据库 `runs.run_id` 一致 |
| `sessionId` | `String` | `string` | 与数据库 `sessions.session_id` 一致 |
| `traceId` | `String` | `string` | 与日志 MDC 及审计表 `trace_id` 一致 |
| `seq` | `long` | `integer` | 单次运行内严格从 `1` 单调递增 |
| `type` | `RunEventType` | `string` | `RUN_ACCEPTED` \| `TEXT_DELTA` \| `TOOL_STARTED` \| `TOOL_FINISHED` \| `RECOVERY_STAGE` \| `RUN_TERMINAL` |
| `timestamp` | `Instant` | `string (ISO-8601)` | 事件产生时间（UTC） |
| `payload` | `Map<String, Object>` | `object` | 遵循 018 载荷定义；`RUN_TERMINAL` 额外附带 `reply`、`usage`、`durationMs`、`exitCode`、`error` |

---

## 2. 既有持久化表复用映射（零新增 DDL）

> 033 不新增任何表或列（见 `cross-feature-baseline.md` §2：`033-cli-single-run` 对应迁移版本为 `— (none)`）。以下说明 `sableos run` 在既有 V3 / V8 / V10 / V19 表中的落库口径：

| 既有表（迁移版本） | 写入时机 | 关键列取值（`sableos run`） | 对账用途 |
| --- | --- | --- | --- |
| `sessions`（V3 + V8） | 阶段 B 校验通过后、进入 `RunCoordinator` 前 | `session_id = "cli-run:<user>:<agent>:<instance>"`（由 `SessionManager.sessionId` 生成，或复用显式 `--session`）；`channel = "cli-run"`；`user_id = <operatorId>`；`profile_name = <agent>`；`owner_principal_id = "local:<operatorId>"`；`visibility = "unprotected"`；`status = "active"` | 独立会话不覆盖 `chat` 的 `cli:<user>:<agent>` 粘性行；`COMPLETED` 后保存完整消息历史 |
| `runs`（V8） | `RunCoordinator.accept(...)` 时插入；终态时单次 CAS 更新 | `run_id = "run_..."`；`session_id`；`profile_name = <agent>`；`entry_point = "cli_run"`；`mode = "NORMAL"`；`owner_principal_id = "local:<operatorId>"`；`trace_id`；`status ∈ {COMPLETED, FAILED, TIMED_OUT, CANCELLED}`；`terminal_reason`；`error_message`（脱敏）；`partial_output_incomplete`；`last_seq`；`deadline_at`；`finished_at` | 与 `stdout` 输出的 `runId` / `status` / `exitCode` 100% 对账 |
| `llm_calls`（V1 + V8 + V10 + V19） | 每次模型调用结束（成功或失败，含 032 恢复尝试） | `session_id`；`run_id = <runId>`；`attempt_index = 1, 2, ...`；`provider`；`model`；`prompt_tokens` / `completion_tokens` / `total_tokens` / `cache_read_tokens` / `cache_write_tokens`（保留 `NULL` vs `0`）；`finish_reason`；`failure_category`；`recovery_action`；`trace_id`；`success`；`duration_ms` | `SingleRunUsage` 的唯一事实源；验证限流恢复、三态缺失与单次运行隔离 |
| `tool_invocations`（V2 + V8） | 每次工具执行结束（含 `ask_user` 无人值守失败记录） | `session_id`；`run_id = <runId>`；`tool_call_id`；`execution_mode = "REAL"`（或策略拒绝 `"DENIED"`）；`tool_name`；`success`；`error_message`（脱敏）；`duration_ms`；`trace_id` | 验证超时/取消后新启动工具数为 `0`，且此前已执行工具全部留证关联该 `runId` |

**前置校验拒绝（退出码 `2`）不变量**：
- `sessions` 表新增行数 = `0`
- `runs` 表新增行数 = `0`
- `llm_calls` 表新增行数 = `0`
- `tool_invocations` 表新增行数 = `0`

---

## 3. 状态流转与错误码字典

### 3.1 单次运行状态机

```mermaid
stateDiagram-v2
    [*] --> PRE_VALIDATION : 解析 CLI 参数与读取输入
    PRE_VALIDATION --> REJECTED : 参数错误 / 空输入 / 互斥标志 / 未知 Agent / 无效 Session
    REJECTED --> [*] : exitCode = 2 (无 runId / 无 Session)

    PRE_VALIDATION --> ACCEPTED : 校验通过 -> open(NEW) + RunCoordinator.accept()
    ACCEPTED --> RUNNING : 开始 ReActLoop (entryPoint=cli_run)
    ACCEPTED --> TIMED_OUT : 到达 deadlineAt
    ACCEPTED --> CANCELLED : SIGINT / SIGTERM

    RUNNING --> COMPLETED : 无待执行工具且 sessionStore.save() 成功
    RUNNING --> FAILED : Provider 失败(032耗尽) / 无人值守拒绝 / 工具或内部异常
    RUNNING --> TIMED_OUT : 到达 deadlineAt (停止新步骤)
    RUNNING --> CANCELLED : SIGINT / SIGTERM (停止新步骤)

    COMPLETED --> [*] : exitCode = 0
    FAILED --> [*] : exitCode = 1
    TIMED_OUT --> [*] : exitCode = 124
    CANCELLED --> [*] : exitCode = 130
```

> **禁止进入 `WAITING_INPUT`**：在 `sableos run` 无人值守模式下，`ask_user` 与工具审批检查点均立即失败，状态机**绝不**迁移到 `WAITING_INPUT`。

### 3.2 公开错误码表（`SingleRunError.code`）

| 错误码 | 退出码 | 触发原因 |
| --- | --- | --- |
| `INVALID_ARGUMENT` | `2` | CLI 参数语法错误、互斥选项（`--message` 与 `--stdin` 同时提供或均未提供）、非法 `--output` / `--timeout` |
| `EMPTY_INPUT` | `2` | 消息为空字符串或纯空白 |
| `INPUT_TOO_LARGE` | `2` | 消息超过 `32768` 字符上限 |
| `AGENT_NOT_FOUND` | `2` | `--agent` 未在 `ProfileRegistry` 注册 |
| `SESSION_NOT_FOUND` | `2` | `--session` 指定的会话不存在 |
| `SESSION_AGENT_MISMATCH` | `2` | `--session` 所属 Agent 与 `--agent` 不一致 |
| `SESSION_BUSY` | `2` | `--session` 当前被 `WAITING_INPUT` 运行占用，暂不可受理新运行 |
| `UNATTENDED_INTERACTION_UNSUPPORTED` | `1` | Agent 调用 `ask_user` 或命中需要人工审批的工具动作 |
| `PROVIDER_FAILURE` | `1` | Provider 调用失败（032 恢复耗尽或不可恢复故障，如鉴权失败/配置错误） |
| `MODEL_CAPABILITY_VIOLATION` | `1` | 模型不支持必需能力（如原生工具调用，来自 020） |
| `EXECUTION_FAILED` | `1` | 工具或运行时内部未恢复异常 |
| `RUN_TIMED_OUT` | `124` | 超过 `--timeout` / 默认执行预算 |
| `RUN_CANCELLED` | `130` | 收到 `SIGINT` / `SIGTERM` 信号取消 |
