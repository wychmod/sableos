# Data Model: 模型故障按原因恢复（032-provider-failure-recovery）

> 遵循跨功能基线第 2 节 Flyway 迁移分配，本规格占用 **`V19`**（文件名：`V19__llm_calls_recovery.sql`）。
> 表结构唯一权威是 Flyway 双轨迁移脚本（SQLite 与 PostgreSQL 同步提供），`ddl-auto=none`；SQLite 仅允许追加可空或常量默认值列，不执行 `DROP COLUMN` / `ADD CONSTRAINT`。

## 1. 数据库变更：Flyway `V19__llm_calls_recovery.sql`

### 1.1 新增列定义（作用于既有 `llm_calls` 表）

`llm_calls` 表按演进版本累计包含四段列定义：

| 来源版本 | 列名 | SQLite 类型 | PostgreSQL 类型 | 可空 | 语义与 032 协同口径 |
| --- | --- | --- | --- | --- | --- |
| `V1`（001） | `id`, `session_id`, `provider`, `model`, `prompt_tokens`, `completion_tokens`, `total_tokens`, `trace_id`, `success`, `error_message`, `duration_ms`, `created_at` | 既有 | 既有 | 既有 | 基础审计与用量字段（`duration_ms` 记单次上游物理调用耗时，不含限流等待耗时） |
| `V8`（018） | `run_id` | `TEXT` | `VARCHAR(64)` | 是 | 实际所属运行 ID；032 逐次尝试均写入当前 `RunContext.runId()`，重启后按 `run_id` 精确隔离历史同会话/同 `trace_id` 记录 |
| `V8`（018） | `attempt_index` | `INTEGER` | `INTEGER` | 是 | **单个模型步骤内**的第 N 次物理尝试（1-based）：原尝试恒为 `1`，第 1 次恢复尝试为 `2`；摘要辅助调用独立记 `1` |
| `V10`（020） | `cache_read_tokens`, `cache_write_tokens` | `INTEGER` | `INTEGER` | 是 | 缓存读写三态用量（`NULL` 不可用 / `0` 显式零 / `>0` 实测）；每次尝试各自独立记账，绝不跨尝试叠加 |
| `V10`（020） | `finish_reason` | `TEXT` | `VARCHAR(32)` | 是 | 归一化终止原因：`STOP` / `TOOL_CALLS` / `LENGTH` / `CONTENT_FILTER` / `ERROR` / `UNKNOWN` |
| **`V19`（032 新增）** | **`failure_category`** | **`TEXT`** | **`VARCHAR(32)`** | **是（`NULL`）** | 确定性故障分类枚举名：`RATE_LIMIT` / `CONTEXT_TOO_LONG` / `OUTPUT_TRUNCATED` / `UNRECOVERABLE`；正常成功且未截断时恒为 `NULL`；V19 前历史旧行为 `NULL` |
| **`V19`（032 新增）** | **`recovery_action`** | **`TEXT`** | **`VARCHAR(32)`** | **是（`NULL`）** | 触发本次模型尝试的角色/恢复动作枚举名：`NONE`（初始尝试） / `RETRY_AFTER_BACKOFF` / `COMPRESS_AND_RETRY` / `SUMMARY_COMPRESSION` / `CONTINUE_TRUNCATED`；V19 前历史旧行为 `NULL` |

> **为什么不额外建索引**：`V8` 已建立 `idx_llm_calls_run_id ON llm_calls (run_id)`，且单次运行内 `llm_calls` 行数极少（典型 1–20 行），按 `WHERE run_id = ? ORDER BY id ASC` 已完全命中索引且零额外写入开销。

### 1.2 SQLite 迁移脚本

路径：`sableos-storage/src/main/resources/db/migration/sqlite/V19__llm_calls_recovery.sql`

```sql
-- V19: 032-provider-failure-recovery 为 llm_calls 追加故障分类与恢复动作审计列（FR-005、SC-001）。
-- 仅追加可空列，100% 兼容 V1~V18 历史审计行（历史行保持 NULL）。
ALTER TABLE llm_calls ADD COLUMN failure_category TEXT;
ALTER TABLE llm_calls ADD COLUMN recovery_action  TEXT;
```

### 1.3 PostgreSQL 迁移脚本

路径：`sableos-storage/src/main/resources/db/migration/postgresql/V19__llm_calls_recovery.sql`

```sql
-- V19: 032-provider-failure-recovery 为 llm_calls 追加故障分类与恢复动作审计列（FR-005、SC-001）。
-- 仅追加可空列，100% 兼容 V1~V18 历史审计行（历史行保持 NULL）。
ALTER TABLE llm_calls ADD COLUMN failure_category VARCHAR(32);
ALTER TABLE llm_calls ADD COLUMN recovery_action  VARCHAR(32);
```

### 1.4 JPA 实体 `LlmCall` 增量映射

文件：`sableos-storage/src/main/java/com/sableos/storage/LlmCall.java`

- 新增两个可空字符串列映射及 getter/setter：
  - `@Column(name = "failure_category") private String failureCategory;`
  - `@Column(name = "recovery_action") private String recoveryAction;`
- 保持 `LlmCall` 仅做表映射（不改变既有字段类型、不启用 `ddl-auto`）。
- `JpaLlmCallAuditor.record(LlmCallAuditEntry)` 写入 `run_id`、`attempt_index`、`cache_read_tokens`、`cache_write_tokens`、`finish_reason`、`failure_category`（取枚举 `.name()` 或 `null`）、`recovery_action`（取枚举 `.name()` 或 `null`）。
- `JpaRunAuditReader.readByRunId(runId)` 仅按 `run_id = :runId` 查询（严禁回退 `trace_id` 或 `session_id`），按 `id ASC` 返回，完整回填 `attemptIndex`、`finishReason`、`failureCategory`、`recoveryAction`、`usage`、`durationMs`、`createdAt`。

## 2. 典型场景的 `llm_calls` 逐行对账矩阵

| 场景 | 行序 | `run_id` | `attempt_index` | `success` | `finish_reason` | `failure_category` | `recovery_action` | `usage` | 说明 |
| --- | :---: | --- | :---: | :---: | --- | --- | --- | --- | --- |
| 限流 2s 后成功（TC-032-01） | 1 | `run_cur` | `1` | `false` | `ERROR` | `RATE_LIMIT` | `NONE` | `NULL` | 原尝试遭 429 |
| 限流 2s 后成功（TC-032-01） | 2 | `run_cur` | `2` | `true` | `STOP` | `NULL` | `RETRY_AFTER_BACKOFF` | 实测值 | 等待后重试成功 |
| 鉴权错误 401（TC-032-02） | 1 | `run_cur` | `1` | `false` | `ERROR` | `UNRECOVERABLE` | `NONE` | `NULL` | 0 追加调用 |
| 等待超预算 / 禁用恢复 / 等待中取消（TC-032-02） | 1 | `run_cur` | `1` | `false` | `ERROR` | `RATE_LIMIT` | `NONE` | `NULL` | 0 追加调用 |
| 再次限流耗尽（TC-032-02） | 1 | `run_cur` | `1` | `false` | `ERROR` | `RATE_LIMIT` | `NONE` | `NULL` | 原尝试遭 429 |
| 再次限流耗尽（TC-032-02） | 2 | `run_cur` | `2` | `false` | `ERROR` | `RATE_LIMIT` | `RETRY_AFTER_BACKOFF` | `NULL` | 耗尽每步 1 次上限，不再重试 |
| 上下文超长压缩+摘要后成功（TC-032-03） | 1 | `run_cur` | `1` | `false` | `ERROR` | `CONTEXT_TOO_LONG` | `NONE` | `NULL` | 原尝试被上游拒收 |
| 上下文超长压缩+摘要后成功（TC-032-03） | 2 | `run_cur` | `1` | `true` | `STOP` | `NULL` | `SUMMARY_COMPRESSION` | 实测值 | 019 `SessionSummarizer` 辅助摘要调用（如触发） |
| 上下文超长压缩+摘要后成功（TC-032-03） | 3 | `run_cur` | `2` | `true` | `STOP` | `NULL` | `COMPRESS_AND_RETRY` | 实测值 | 压缩后回到窗口并成功 |
| 上下文超长且必需内容超限（TC-032-03） | 1 | `run_cur` | `1` | `false` | `ERROR` | `CONTEXT_TOO_LONG` | `NONE` | `NULL` | 本地二次组装报 `BudgetExceededException`，0 次重发超限输入 |
| 纯文本截断续写成功（TC-032-04） | 1 | `run_cur` | `1` | `true` | `LENGTH` | `OUTPUT_TRUNCATED` | `NONE` | 实测值 | 产出可安全续写的有效前缀 `P` |
| 纯文本截断续写成功（TC-032-04） | 2 | `run_cur` | `2` | `true` | `STOP` | `NULL` | `CONTINUE_TRUNCATED` | 实测值 | 续写补齐后半段并去重拼接 |
| 截断于残缺工具参数（TC-032-04） | 1 | `run_cur` | `1` | `false` | `LENGTH` | `OUTPUT_TRUNCATED` | `NONE` | 实测值或 `NULL` | 拒绝执行残缺工具，0 追加调用，前序工具保持各 1 次 |

> **历史串账隔离不变量**：即使同一 `session_id` 且同一 `trace_id` 存在历史运行 `run_prev` 的 `llm_calls` 行，因 `run_prev != run_cur`，查询 `readByRunId("run_cur")` 恒只返回 `run_cur` 的记录。

## 3. 核心领域实体与关系

```mermaid
erDiagram
    runs ||--o{ llm_calls : "run_id (V8+V10+V19)"
    runs ||--o{ tool_invocations : "run_id (V8)"
    sessions ||--o{ runs : "session_id"

    llm_calls {
        long id PK
        string session_id
        string run_id "V8"
        int attempt_index "V8 (1-based per step)"
        string provider
        string model
        int prompt_tokens
        int completion_tokens
        int total_tokens
        int cache_read_tokens "V10"
        int cache_write_tokens "V10"
        string finish_reason "V10"
        string failure_category "V19 NEW"
        string recovery_action "V19 NEW"
        string trace_id
        boolean success
        text error_message
        long duration_ms
        instant created_at
    }
```

### 3.1 内存领域值对象（`com.sableos.core.recovery`）

| 实体 | 生命周期 | 核心字段 | 不变量与校验规则 |
| --- | --- | --- | --- |
| `ClassifiedProviderFailure` | 单次模型尝试失败/截断时产出 | `category`, `httpStatus`, `providerErrorCode`, `retryAfter`, `retryAfterPresent`, `reportedContextWindowTokens`, `safeToContinue`, `reasonCode`, `safeMessage` | 不可变、`Serializable`；`category` 与 `reasonCode` 恒非空；`safeMessage` 经脱敏与 CRLF 净化且 ≤ 256 字符 |
| `RecoveryPolicy` | 进程装配期不可变配置 | `enabled`, `maxRecoveriesPerStep`, `minRemainingBudget`, `fallbackStepBudget`, `rateLimit`, `contextTooLong`, `outputTruncated` | `maxRecoveriesPerStep` ∈ `[0, 3]`；`shrinkRatio` ∈ `[0.30, 0.95]`；`minRemainingBudget >= 0`；`defaultWait <= maxWait` |
| `RecoveryDecision` | 每次进入恢复评估时产出（用于事件与日志留证） | `turn`, `attemptIndex`, `recoveriesUsedBefore`, `maxRecoveriesPerStep`, `category`, `action`, `reasonCode`, `plannedWait`, `remainingBudget`, `shouldProceed`, `safeMessage` | `shouldProceed == true` 时 `action` 必为 `RETRY_AFTER_BACKOFF`/`COMPRESS_AND_RETRY`/`CONTINUE_TRUNCATED` 之一且 `recoveriesUsedBefore < maxRecoveriesPerStep`；`shouldProceed == false` 时 `action == ABORT` |

## 4. 单模型步骤恢复生命周期状态机

```mermaid
stateDiagram-v2
    [*] --> BuildContext : "进入 ReAct 第 i 轮模型步骤"
    BuildContext --> AbortBudget : "本地必需内容超窗 (BudgetExceededException, 0 LLM 调用)"
    BuildContext --> Attempt1 : "attemptIndex=1, recoveryAction=NONE"

    Attempt1 --> StepSucceeded : "STOP 或完整合法 TOOL_CALLS"
    Attempt1 --> ClassifyFailure : "抛出 ProviderFailureException 或返回 FinishReason.LENGTH"

    ClassifyFailure --> EvaluatePolicy : "输出 ClassifiedProviderFailure"
    EvaluatePolicy --> AbortNoRetry : "禁用 / 耗尽 / UNRECOVERABLE / 残缺工具 / 已取消 / 等待超预算"
    EvaluatePolicy --> RateLimitWait : "RATE_LIMIT 且等待在预算内"
    EvaluatePolicy --> CompressContext : "CONTEXT_TOO_LONG"
    EvaluatePolicy --> PrepareContinuation : "OUTPUT_TRUNCATED 且纯文本可安全续写"

    RateLimitWait --> AbortCancelled : "等待期间收到取消或越过 deadlineAt (0 追加调用)"
    RateLimitWait --> Attempt2 : "等满且未取消: attemptIndex=2, RETRY_AFTER_BACKOFF"

    CompressContext --> AbortBudget : "必需内容超窗或压缩未严格缩小 (0 重复超限请求)"
    CompressContext --> Attempt2 : "回到窗口: attemptIndex=2, COMPRESS_AND_RETRY"

    PrepareContinuation --> AbortBudget : "续写请求超窗或无剩余预算 (0 追加调用)"
    PrepareContinuation --> Attempt2 : "attemptIndex=2, CONTINUE_TRUNCATED (带去重流过滤器)"

    Attempt2 --> StepSucceeded : "恢复成功 -> 发 RECOVERY_STAGE(RECOVERED)"
    Attempt2 --> AbortExhausted : "再次失败/截断且步骤恢复次数耗尽 -> 发 RECOVERY_STAGE(ABORTED)"

    StepSucceeded --> [*] : "返回完整有效 ProviderResponse (由 ReActLoop 推进)"
    AbortBudget --> [*] : "抛 BudgetExceededException -> RunCoordinator 单终态 FAILED"
    AbortNoRetry --> [*] : "抛 ProviderRecoveryAbortException -> RunCoordinator 单终态 FAILED/CANCELLED/TIMED_OUT"
    AbortCancelled --> [*] : "抛 RunCancelledException/RunTimedOutException -> 单终态 CANCELLED/TIMED_OUT"
    AbortExhausted --> [*] : "抛 ProviderRecoveryAbortException -> 单终态 FAILED (保留 partialOutputIncomplete)"
```

### 4.1 关键状态迁移不变量

1. **单终态归属**：本状态机内所有 `Abort*` 出口均只发布非终态 `RECOVERY_STAGE(stage=ABORTED)` 后抛出类型化异常，由 018 `RunCoordinator` 通过数据库条件 CAS 写出整次运行唯一的 `RUN_TERMINAL`。
2. **前序副作用零回放**：状态机入口与出口均严格局限于单次 `ReActLoop` 迭代；任何 `Abort*` 分支都不修改 `Session` 既有前序轮次，也不触发 `ToolExecutor`。
3. **残缺流式终态保真**：若 `Attempt1` 已发出至少一条 `TEXT_DELTA`（`RunContext.hasEmittedText() == true`），其后任何 `Abort*` 分支都会使最终 `RUN_TERMINAL` 携带 `partialOutputIncomplete = true`。
