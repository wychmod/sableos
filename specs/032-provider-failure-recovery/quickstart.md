# Quickstart & Verification Guide: 模型故障按原因恢复（032-provider-failure-recovery）

> 本指南提供与 `spec.md` 全部 4 项必验验收用例（`TC-032-01` ~ `TC-032-04`）、H2 跨功能回归及 H4 全局不变量一一对应的可执行验证路径。所有自动化测试均运行在隔离工作区、临时 SQLite 数据库、可控测试时钟与受控协议桩上，不依赖真实外网 LLM Key。

## 1. 环境前置与 Maven 门禁命令

```powershell
# 确认 JDK 21 与 Maven
java -version
mvn -v

# 格式化 + 全模块编译、单测、Spotless / Checkstyle / PMD(P3C) / SpotBugs 质量门禁
mvn spotless:apply
mvn -B clean verify
```

### 专项单元测试命令（快速迭代）

```powershell
mvn -B test -pl sableos-core,sableos-provider,sableos-storage `
  -Dtest="ProviderRecoveryCoordinatorTest,InterruptibleRecoverySleeperTest,ContinuationDeltaDeduplicatorTest,SpringAiProviderErrorClassifierTest,ToolCallCompletenessValidatorTest"
```

### H5 必验集成测试专项命令（`pom.xml` 默认排除 `@Tag("integration")`）

```powershell
mvn -B test -pl sableos-provider,sableos-storage,sableos-boot `
  -DexcludedGroups= -Dgroups=integration `
  -Dtest="ProviderFailureRecoveryHttpIT,LlmCallRecoveryMigrationIT,ProviderFailureRecoveryAcceptanceIT"
```

> 实跑完成后，核对 Surefire 报告中的 `Tests run` 与实际用例数一致、`Skipped == 0`、`Failures == 0`、`Errors == 0`，并将命令、环境、提交哈希和结果录入 `specs/032-provider-failure-recovery/acceptance-report.md`（H6）。

## 2. 本地启用配置示例

默认配置 `sableos.provider.recovery.enabled=false`（显式 opt-in，确保历史用例零回归）。在本地或测试环境按需开启：

```yaml
sableos:
  provider:
    recovery:
      enabled: true
      max-recoveries-per-step: 1
      min-remaining-budget-ms: 500
      rate-limit:
        enabled: true
        missing-hint-strategy: BOUNDED_WAIT
        default-wait-ms: 1000
        max-wait-ms: 10000
      context-too-long:
        enabled: true
        shrink-ratio: 0.75
        allow-summary: true
      output-truncated:
        enabled: true
        max-overlap-chars: 128
        min-overlap-chars: 4
```

## 3. 逐条验收场景映射（`TC-032-01` ~ `TC-032-04`）

### TC-032-01 · 限流成功与独立审计（P1 / 故障、审计 — FR-001、FR-002、FR-005、SC-001）

- **测试类落点**：`ProviderRecoveryCoordinatorTest`（核心编排）、`LlmCallRecoveryMigrationIT`（V19 迁移 + 重启隔离）、`ProviderFailureRecoveryAcceptanceIT`（端到端）。
- **前置与测试数据**：
  - 隔离 SQLite 文件库，先完成一次历史运行 `run_hist`（与本次运行共享**同一个 `sessionId`** 和**同一个 `traceId`**），落库 `llm_calls(run_id='run_hist', ...)`。
  - 配置 `sableos.provider.recovery.enabled=true`、`max-recoveries-per-step=1`，注入可控 `MutableClock`（初始 `t0`）与 `ClockAdvancingRecoverySleeper`。
  - 受理本次运行 `run_cur` 时设置剩余活动预算为 **5 秒**（`deadlineAt = t0 + 5s`）。
  - 受控本地 HTTP 协议桩（OpenAI 兼容）：
    - 第 1 次请求返回 HTTP `429`，响应头 `Retry-After: 2`，错误体 `{"error":{"code":"rate_limit_exceeded","message":"Rate limit reached"}}`；
    - 第 2 次请求返回 HTTP `200`，`finish_reason: "stop"`，正常正文与非空 `usage`。
- **执行步骤**：
  1. 启动 `run_cur` 执行对话，观测事件流与 `MutableClock` 推进（`t0 -> t0 + 2s`）。
  2. 待 `run_cur` 收敛后，**关闭并重启 Spring 应用上下文**（指向同一 SQLite 文件，触发 Flyway 校验与启动核查）。
  3. 重启后调用 `RunStore.findById("run_cur")` 与 `RunAuditReader.readByRunId("run_cur")`。
- **通过判据**：
  - 上游总请求数 == **2**，且第 2 次请求严格发生在时钟推进 `2s` 之后；
  - 事件流包含 `RECOVERY_STAGE(stage=WAITING, failureCategory=RATE_LIMIT, waitMs=2000)` 与 `RECOVERY_STAGE(stage=RECOVERED)`，且整次运行有且仅有 **1 条** `RUN_TERMINAL(status=COMPLETED)`；
  - 重启后按 `run_cur` 查出的 `llm_calls` 恰好为 **2 条**（按 `id ASC`）：
    - 第 1 条：`runId="run_cur"`, `attemptIndex=1`, `success=false`, `finishReason=ERROR`, `failureCategory=RATE_LIMIT`, `recoveryAction=NONE`；
    - 第 2 条：`runId="run_cur"`, `attemptIndex=2`, `success=true`, `finishReason=STOP`, `failureCategory=null`, `recoveryAction=RETRY_AFTER_BACKOFF`, `usage != null`；
  - 两条记录严格独立可区分，且**绝不包含** `run_hist` 的任何记录（无同会话/同 `traceId` 历史串账）。

### TC-032-02 · 无预算、不可恢复和取消（P1 / 边界、状态 — FR-001、FR-002、FR-005、SC-001）

- **测试类落点**：`ProviderRecoveryCoordinatorTest`、`InterruptibleRecoverySleeperTest`、`SpringAiProviderErrorClassifierTest`、`ProviderFailureRecoveryAcceptanceIT`。
- **前置与五组测试数据**（每组独立 `runId`，剩余活动预算 `5s`）：
  1. **等待超预算组**：上游返回 `429` + `Retry-After: 6`（`6s > 5s` 剩余预算）；
  2. **鉴权错误组**：上游返回 `401` + `invalid_api_key`（同步验证 `403`、`400` 非法 Schema、`429 insufficient_quota`、`503` 与未知错误同样归 `UNRECOVERABLE`）；
  3. **禁用恢复组**：`sableos.provider.recovery.enabled=false`，上游返回 `429` + `Retry-After: 1`；
  4. **等待中取消组**：启用恢复，上游返回 `429` + `Retry-After: 2`；当等待器进入 `await` 门闩后触发 `CancellationToken.cancel(USER_CANCELLED)`；
  5. **再次限流组**：启用恢复（`max-recoveries-per-step=1`），上游连续两次返回 `429` + `Retry-After: 1`。
- **执行步骤**：
  1. 依次运行 5 组样本；
  2. 分别统计每组的上游物理请求次数、`llm_calls` 审计行数、`RECOVERY_STAGE` 事件及 `RUN_TERMINAL` 数量与状态。
- **通过判据**：
  - 组 1（等待超预算）：上游请求数 == **1**（0 等待、0 追加调用），阶段事件 `ABORTED(WAIT_EXCEEDS_BUDGET)`，唯一终态 `FAILED`；
  - 组 2（鉴权错误）：上游请求数 == **1**（0 追加调用），`failure_category=UNRECOVERABLE`，阶段事件 `ABORTED(AUTH_OR_PERMISSION_ERROR)`，唯一终态 `FAILED`（且错误摘要经脱敏不含密钥）；
  - 组 3（禁用恢复）：上游请求数 == **1**（0 追加调用），`failure_category=RATE_LIMIT`，唯一终态 `FAILED`；
  - 组 4（等待中取消）：等待立即唤醒中止，上游请求数 == **1**（0 追加调用），阶段事件 `WAITING` → `ABORTED(CANCELLED_DURING_WAIT)`，唯一终态 `CANCELLED`；
  - 组 5（再次限流）：上游请求数 == **2**（至多 1 次恢复，第 2 次仍 429 后立即停止），`llm_calls` 含 2 条可区分记录（`attempt_index=1` 与 `2`），阶段事件 `WAITING` → `ABORTED(RECOVERY_EXHAUSTED)`，唯一终态 `FAILED`；
  - 全部 5 组每个 `runId` 严格只有 **1 条** `RUN_TERMINAL`。

### TC-032-03 · 上下文超长后的恢复（P1 / 契约、边界 — FR-003、SC-002）

- **测试类落点**：`ProviderRecoveryCoordinatorTest`、`ProviderFailureRecoveryAcceptanceIT`。
- **前置与两组测试数据**（启用恢复 + 019 `PromptBuilder` + `ToolResultRefStore` + `SessionSummaryStore` + 受控 `SessionSummarizer`）：
  - **组 A（可裁结果 + 可摘要）**：会话包含多轮历史与大块工具返回（含完整 `ASSISTANT(toolCalls)` + `TOOL_RESULT(toolCallId)` 配对）以及当前用户任务。Mock 上游第 1 次尝试返回 `400 context_length_exceeded`（触发 `CONTEXT_TOO_LONG`），第 2 次尝试校验输入已缩回窗口内后返回正常答复。
  - **组 B（必需内容超限）**：系统提示词 + 核心记忆 + 当前任务（必需不可截断段）本身已超出目标模型窗口上限。Mock 上游第 1 次尝试返回 `400 context_length_exceeded`（或本地预算预检即拦截）。
- **执行步骤**：
  1. 捕获发往上游的每次 `ProviderRequest` 以及 019 `SessionSummarizer` 的调用记录；
  2. 记录恢复后的消息列表、估算预算、摘要调用审计及下游请求次数。
- **通过判据**：
  - 组 A：
    - 触发 `RECOVERY_STAGE(stage=COMPRESSING, failureCategory=CONTEXT_TOO_LONG, recoveryAction=COMPRESS_AND_RETRY)`；
    - 恢复后的 `ProviderRequest` 估算 token 严格小于失败请求且回到目标窗口内；
    - 保留当前用户任务目标、核心记忆与完整的 `ASSISTANT(toolCalls) + TOOL_RESULT(toolCallId)` 配对（无孤立 `TOOL_RESULT`）；
    - 如触发摘要，摘要调用写入 `llm_calls(run_id=当前runId, recovery_action=SUMMARY_COMPRESSION)` 且长期记忆存储写入次数 == **0**；
    - 第 2 次主模型尝试带 `attempt_index=2, recovery_action=COMPRESS_AND_RETRY` 并最终收敛为唯一 `COMPLETED`。
  - 组 B：
    - 必需内容无法容纳时，019 `PromptBuilder.buildWithBudget` 抛出 `BudgetExceededException`（或严格缩减校验不通过）；
    - **重复发送超限输入的次数严格 == 0**；
    - 产出可读的预算不足失败原因（`CONTEXT_BUDGET_EXCEEDED` / `MANDATORY_CONTENT_EXCEEDS_BUDGET`），唯一终态 `FAILED`。

### TC-032-04 · 截断续写与副作用边界（P1 / 流式、回归 — FR-004、FR-006、SC-002）

- **测试类落点**：`ProviderRecoveryCoordinatorTest`、`ContinuationDeltaDeduplicatorTest`、`ToolCallCompletenessValidatorTest`、`ProviderFailureRecoveryHttpIT`、`ProviderFailureRecoveryAcceptanceIT`。
- **前置与测试数据**：
  - 注册两个可计数副作用测试工具（均走真实 `ToolExecutor` + `Sandbox` 白名单）：`notify`（计数 `notifyCount`）与 `write_file`（计数 `writeCount`）。
  - 两个样本的第 1 轮 ReAct（Iteration 1）均由模型请求调用 `notify` 与 `write_file`，两者真实执行完毕并写入 `Session` 与 `tool_invocations`（此时 `notifyCount == 1`, `writeCount == 1`）。
  - 第 2 轮 ReAct（Iteration 2）拆分为两组流式协议桩：
    - **样本 1（纯文本截断续写）**：Attempt 1 流式推送 `"巡检已完成，结果摘要：第一部分"` 后以 `finish_reason: "length"` 结束（`toolCalls` 空）；Attempt 2 流式返回 `"结果摘要：第一部分，第二部分已归档。"`（含尾部重叠片段）并以 `finish_reason: "stop"` 结束。
    - **样本 2（截断残缺工具调用）**：Attempt 1 返回 `finish_reason: "length"` 且携带不闭合 JSON 工具参数（如 `write_file` 参数 `{"path":"a.txt","content":"半截`）或半截 `tool_calls` 流分片。
- **执行步骤**：
  1. 分别流式执行样本 1 与样本 2，收集全部 SSE `TEXT_DELTA`、`RECOVERY_STAGE`、`RUN_TERMINAL` 事件；
  2. 核对 `notifyCount`、`writeCount`、`tool_invocations` 与 `llm_calls`。
- **通过判据**：
  - **样本 1（纯文本截断）**：
    - 客户端收到的所有 `TEXT_DELTA` 按 `seq` 拼接结果严格等于 `"巡检已完成，结果摘要：第一部分，第二部分已归档。"`（顺序保持、**重叠段 `"结果摘要：第一部分"` 零重复展示**）；
    - `llm_calls` 包含 Iteration 1（1 条）+ Iteration 2 Attempt 1（`attempt_index=1, finish_reason=LENGTH, failure_category=OUTPUT_TRUNCATED, recovery_action=NONE`）+ Iteration 2 Attempt 2（`attempt_index=2, finish_reason=STOP, recovery_action=CONTINUE_TRUNCATED`）；
    - `notifyCount == 1`、`writeCount == 1`（前序动作绝不重放）；
    - 唯一终态 `COMPLETED`（`partialOutputIncomplete == false`）。
  - **样本 2（残缺工具调用）**：
    - 残缺工具调用在进入 `ToolExecutor` 前即被拦截：**残缺工具执行次数 == 0**、`tool_invocations` 不新增残缺记录、不触发 `TOOL_STARTED`；
    - 绝不发起续写（Iteration 2 上游请求数 == **1**）；
    - `notifyCount == 1`、`writeCount == 1`（前序已完成动作恰好各一次）；
    - 发出 `RECOVERY_STAGE(stage=ABORTED, failureCategory=OUTPUT_TRUNCATED, reasonCode=INCOMPLETE_TOOL_CALL)`，唯一终态 `FAILED`（若截断前已流式输出文本则 `partialOutputIncomplete == true`）。

## 4. H2 跨功能回归与 H4 全局不变量核查清单

| 检查项 | 验证命令 / 测试聚焦 | 预期结论 |
| --- | --- | --- |
| **018 唯一终态与断线不重置时限** | `RunCoordinatorTest` + `ProviderFailureRecoveryAcceptanceIT`（SSE 断开期间发生 429 等待） | 断线后 `deadlineAt` 不重置，等待仍计入总执行时间；每 `runId` 恒产出唯一 `RUN_TERMINAL` |
| **019 上下文预算裁剪与配对** | `PromptBuilderBudgetTest` + `TC-032-03` | 必需段永不截断；工具调用配对完整；摘要不写长期记忆 |
| **020 Provider 能力与三态用量** | `ProviderCapabilityGateTest` + `UsageExtractorTest` | `ModelCapabilityViolationException` 0 次上游调用、不进入恢复；`cacheReadTokens`/`cacheWriteTokens` 保持 `null`/`0`/正整数三态 |
| **022 活动时限与人工等待正交** | `InteractionResumeTimeoutTest` + `ProviderRecoveryCoordinatorTest` | 挂起后恢复的活动段使用 `segmentDeadlineAt`，032 限流等待仅消耗活动预算，不挪用人工等待预算 |
| **H4 架构与工程红线** | `ArchitectureTest` + `ToolSandboxWiringTest` + `mvn -B clean verify` | `core` 零反向依赖、`ProviderChatModelFactory` 维持 `maxAttempts=1` 与 `internalToolExecutionEnabled=false`、无 `synchronized` 阻塞、Spotless/Checkstyle/PMD/SpotBugs 全绿 |
