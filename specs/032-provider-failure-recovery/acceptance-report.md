# 验收报告 — 模型故障按原因恢复（032）

**Feature**: `032-provider-failure-recovery` · **Flyway**: `V19`（SQLite / PostgreSQL 双轨） · **验收日期**: 2026-12-07

**提交**: 分支 `032-provider-failure-recovery`；WIP 基线 `119306c`，本轮实现与 IT 收口 `d855886`（文档提交随本验收报告同 PR，未 force push）。

## 1. 交付范围

| 层 | 交付物 |
| --- | --- |
| core | `com.sableos.core.recovery`：`FailureCategory` / `RecoveryReasonCode` / `RecoveryAction` / `RecoveryDecision` / `ClassifiedProviderFailure` / `ProviderErrorClassifier` SPI / `ProviderAttemptContext` / `ProviderRecoveryAbortException` / `ContinuationDeltaDeduplicator` / `RecoveryPolicy` / `RecoverySleeper` / `InterruptibleRecoverySleeper` / `ProviderRecoveryCoordinator`；`ReActLoop` 在模型步骤内接入恢复编排，`RunCoordinator` / `RunAuditReader` 增加恢复阶段与审计回读接口，`LlmCallAuditEntry` 增加 `failureCategory` / `recoveryAction` |
| provider | `SpringAiProviderErrorClassifier`（OpenAI 兼容 / DashScope / Mock 的 HTTP 状态码、错误码、`FinishReason` 确定性映射；`Retry-After`、RFC 1123 与 Go 风格限流重置提示解析；上下文窗口提取）、`ToolCallCompletenessValidator`（工具参数 JSON 完整性）、`SpringAiProviderServiceImpl`（每次物理尝试 append-only 审计 `attempt_index` / `recovery_action`，流式截断与残缺工具调用分类；`RetryTemplate.maxAttempts(1)` 与 `internalToolExecutionEnabled=false` 保持原样） |
| storage | Flyway `V19__llm_calls_recovery.sql` 双轨；`LlmCall` / `JpaLlmCallAuditor` / `JpaRunAuditReader` 映射 `failure_category` 与 `recovery_action`（仅追加可空列，历史行保持 `NULL`） |
| boot | `ProviderRecoveryProperties`（`sableos.provider.recovery.*`，`enabled=false` 显式 opt-in，启动期 fail-fast 校验）、`ProviderConfiguration` / `ReactConfiguration` 装配、`application.yaml` 默认配置；`pom.xml` failsafe 纳入 `ProviderFailureRecoveryAcceptanceIT` |
| web | `GlobalExceptionHandler` 将 `ProviderRecoveryAbortException` 映射为 503 固定话术；分类 / 原因枚举日志经 CRLF 净化 |
| 测试 | core `ProviderRecoveryCoordinatorTest`（15）、`InterruptibleRecoverySleeperTest`（5）、`ContinuationDeltaDeduplicatorTest`（6）；provider `SpringAiProviderErrorClassifierTest`（18）、`ToolCallCompletenessValidatorTest`（6）、`ProviderFailureRecoveryHttpIT`（5，`@Tag("integration")`）；storage `LlmCallRecoveryMigrationIT`（4，`@Tag("integration")`）；boot `ProviderFailureRecoveryAcceptanceIT`（4，`@Tag("integration")`，failsafe 门禁） |

未新增 Maven 模块、未新增第三方依赖；`com.sableos.core..` 对 provider / storage / web / cli / boot 保持零依赖（`ArchitectureTest` 通过）。

## 2. 自动化验收用例（TC-032-01 ~ 04）

`ProviderFailureRecoveryAcceptanceIT` 使用真实 Spring Boot 运行时、真实 SQLite / Flyway V19、真实 `ReActLoop` / `ToolExecutor` / 审计；模型由本地脚本化 OpenAI 兼容桩提供，时钟为 `MutableClock`，等待由 `TestRecoverySleeper` 推进，不在 CI 中真实睡眠。

| 用例 | 测试方法与落点 | 关键断言 | 实跑结果 |
| --- | --- | --- | --- |
| TC-032-01 限流成功与独立审计 | `ProviderFailureRecoveryAcceptanceIT.rateLimitRecoversAndKeepsPerRunAudit`；`LlmCallRecoveryMigrationIT.attemptsAreAppendOnlyAndReadBackByRunId` / `historicalRunOnSameSessionIsIsolated`；`ProviderRecoveryCoordinatorTest.rateLimitRetryAfterBackoffRecovers` | 上游请求恰好 2 次，第 2 次在时钟推进 2s 后；事件 `WAITING → RECOVERED`，`waitMs=2000`；每个 runId 恰好 1 条 `RUN_TERMINAL(COMPLETED)`；按当前 `runId` 回读 2 条可区分审计（`attempt_index=1 failure_category=RATE_LIMIT recovery_action=NONE`，`attempt_index=2 finish_reason=STOP recovery_action=RETRY_AFTER_BACKOFF usage!=null`）；同会话同 `traceId` 的历史 `run_hist` 不串账 | 通过 |
| TC-032-02 无预算、不可恢复和取消 | `ProviderFailureRecoveryAcceptanceIT.budgetAuthCancelAndExhaustionBoundaries`；`ProviderRecoveryCoordinatorTest.disabledRecoveryAbortsAfterSingleAttempt` / `rateLimitWaitExceedsBudgetAbortsWithoutWait` / `authFailureAbortsImmediately` / `cancelDuringWaitAborts` / `secondRateLimitExhaustsRecovery`；`InterruptibleRecoverySleeperTest`；`SpringAiProviderErrorClassifierTest` | 等待超预算：1 次请求、`ABORTED(WAIT_EXCEEDS_BUDGET)`、唯一 `FAILED`；鉴权失败：1 次请求、`UNRECOVERABLE`、脱敏不含密钥、唯一 `FAILED`；禁用恢复：默认关闭时只调用 1 次（单测）；等待中取消：`WAITING → ABORTED(CANCELLED_DURING_WAIT)`、1 次请求、唯一 `CANCELLED`；再次限流：至多 1 次恢复、共 2 次请求、2 条审计、`ABORTED(RECOVERY_EXHAUSTED)`、唯一 `FAILED`；分类器覆盖 401/403、400 非超长、429 配额、5xx / 未知 / 传输异常 | 通过 |
| TC-032-03 上下文超长后的恢复 | `ProviderFailureRecoveryAcceptanceIT.contextTooLongCompressesOrAbortsWithinBudget`；`ProviderRecoveryCoordinatorTest.contextTooLongCompressesAndRetries` / `mandatoryContentExceedsBudget` / `compressionWithoutProgressAborts` | 可恢复组：第 2 次请求体严格短于第 1 次、包含当前任务目标、保留完整 `ASSISTANT(toolCalls) + TOOL_RESULT` 配对且无孤立工具结果；事件 `COMPRESSING → RECOVERED`；审计 `attempt_index=2 recovery_action=COMPRESS_AND_RETRY`，唯一 `COMPLETED`。必需内容超限组：上游仅 1 次请求、`COMPRESSING → ABORTED`、`MANDATORY_CONTENT_EXCEEDS_BUDGET`、唯一 `FAILED`；压缩无严格进展时拒绝重发 | 通过 |
| TC-032-04 截断续写与副作用边界 | `ProviderFailureRecoveryAcceptanceIT.truncatedTextContinuesAndIncompleteToolCallsNeverRun`；`ProviderRecoveryCoordinatorTest.outputTruncatedContinuationMergesWithoutDuplicates` / `incompleteToolCallAbortsWithoutContinuation` / `continuationWithToolCallsAborts`；`ContinuationDeltaDeduplicatorTest`；`ToolCallCompletenessValidatorTest`；`ProviderFailureRecoveryHttpIT` | 纯文本样本：拼接后的 `TEXT_DELTA` 严格等于完整正文（重叠段零重复），`notify` / `write` 副作用各恰好 1 次、`tool_invocations` 2 条；审计为 Iteration 1 + `LENGTH/failure_category=OUTPUT_TRUNCATED/recovery_action=NONE` + `STOP/recovery_action=CONTINUE_TRUNCATED`；唯一 `COMPLETED`。残缺工具样本：残缺调用 0 执行、无新增 `tool_invocations` / `TOOL_STARTED`，不发起续写，`notify` / `write` 累计各 2 次（说明两个样本各只执行一次），`ABORTED(INCOMPLETE_TOOL_CALL)`、唯一 `FAILED` 且 `partialOutputIncomplete=true` | 通过 |

补充：`ProviderFailureRecoveryHttpIT` 用本地 `HttpServer` 验证 429 + `Retry-After`、401 脱敏、400 上下文窗口、纯文本 LENGTH 安全响应、流式 LENGTH 残缺工具参数拒绝；`LlmCallRecoveryMigrationIT` 验证 V19 两列可空、append-only 按 `runId` 回读、历史运行隔离、旧审计行 `NULL` 兼容。

## 3. 必验命令与实跑结果

环境：Debian OpenJDK **21.0.13.1**、Maven **3.9.9**、Linux **6.12.113+**（x86_64）。

### 3.1 专项单元测试

```bash
mvn -B test -am -pl sableos-core,sableos-provider,sableos-storage \
  -Dtest="ProviderRecoveryCoordinatorTest,InterruptibleRecoverySleeperTest,ContinuationDeltaDeduplicatorTest,SpringAiProviderErrorClassifierTest,ToolCallCompletenessValidatorTest" \
  -Dsurefire.failIfNoSpecifiedTests=false
```

结果：**BUILD SUCCESS**；`sableos-core` **26** 项、`sableos-provider` **24** 项，Failures / Errors / Skipped 均为 0；`sableos-storage` 无匹配测试类但构建通过。

### 3.2 必验集成测试（pom 默认排除 `@Tag("integration")`）

```bash
mvn -B test -am -pl sableos-provider,sableos-storage,sableos-boot \
  -DexcludedGroups= -Dgroups=integration \
  -Dtest="ProviderFailureRecoveryHttpIT,LlmCallRecoveryMigrationIT,ProviderFailureRecoveryAcceptanceIT" \
  -Dsurefire.failIfNoSpecifiedTests=false
```

结果：**BUILD SUCCESS**。

| 测试类 | Tests run | Failures | Errors | Skipped |
| --- | --- | --- | --- | --- |
| `ProviderFailureRecoveryHttpIT` | 5 | 0 | 0 | 0 |
| `LlmCallRecoveryMigrationIT` | 4 | 0 | 0 | 0 |
| `ProviderFailureRecoveryAcceptanceIT` | 4 | 0 | 0 | 0 |

### 3.3 全量质量门禁

```bash
mvn -B spotless:apply
mvn -B clean verify
```

结果：**BUILD SUCCESS**，10 个 Reactor 项目全绿，总耗时 03:04。Spotless / Checkstyle / PMD（P3C）/ SpotBugs 全部通过；OWASP Dependency-Check 按仓库默认 `owasp.skip=true` 跳过（本地首跑不可靠，以 CI 独立 job 为权威门禁）。

## 4. 全局不变量核对（H4）

| 不变量 | 证据 |
| --- | --- |
| core 反向依赖为零 | `ArchitectureTest` 4/4 通过；恢复 SPI、策略与协调器均在 `com.sableos.core.recovery`，协议实现由 provider 逆依赖接入 |
| 单次尝试与禁用自动工具执行 | `ProviderChatModelFactoryTest` 2/2；`RetryTemplate.builder().maxAttempts(1)` 与 `internalToolExecutionEnabled(false)` 未改动 |
| 每次物理尝试可独立对账 | V19 两列 + V8 `run_id` / `attempt_index`；`ProviderFailureRecoveryAcceptanceIT` 与 `LlmCallRecoveryMigrationIT` 均按 `runId` 回读逐次记录 |
| 唯一终态 | 四个 TC 的每条 run 均断言 1 条 `RUN_TERMINAL`；`RunCoordinatorTest` 4/4 回归 018 单终态 |
| 副作用不重放 | TC-032-04 中断言 `notify` / `write` 执行计数与 `tool_invocations`；恢复只重跑受影响的模型步骤，已记录工具结果从 `Session` 复用 |
| 残缺工具调用零执行 | `ToolCallCompletenessValidatorTest` 6/6、`ProviderFailureRecoveryHttpIT.incompleteStreamedToolCallIsRejected`、TC-032-04 均断言不进入 `ToolExecutor`、无 `TOOL_STARTED` |
| 上下文裁剪与配对 | `PromptBuilderBudgetTest` 10/10；TC-032-03 断言第 2 次请求严格缩短且无孤立 `TOOL_RESULT`、当前任务目标保留 |
| 取消与等待边界 | `InterruptibleRecoverySleeperTest` 5/5（预先取消、已过截止、等待中取消毫秒级唤醒、中断恢复标记）；实现使用 `ReentrantLock + Condition`，无 `synchronized` 阻塞、无 `InheritableThreadLocal` |
| 身份 / trace / 审计传播 | 复用 018 `RunContext` 与 `RunCoordinator.context(runId)`；审计按 `runId` 隔离，历史同 `traceId` 运行不串账 |
| 恢复默认关闭 | `application.yaml` 为 `sableos.provider.recovery.enabled=false`；`ProviderRecoveryCoordinatorTest.disabledRecoveryAbortsAfterSingleAttempt` 与 `disabledRecoveryReturnsSafeTruncatedResponseUnchanged` 钉死 opt-in 语义 |
| 日志安全 | 恢复中止异常日志经 `sanitize(...)` 净化；分类器错误摘要统一经 `SensitiveDataSanitizer`，401 用例断言不含密钥 |

## 5. V19 双轨迁移与数据模型（H3）

- SQLite：`db/migration/sqlite/V19__llm_calls_recovery.sql`，`ALTER TABLE llm_calls ADD COLUMN failure_category TEXT;` 与 `recovery_action TEXT;`，均可空。
- PostgreSQL：`db/migration/postgresql/V19__llm_calls_recovery.sql`，对称使用 `VARCHAR(32)`，均可空。
- `LlmCallRecoveryMigrationIT.migrationApplied` 在真实 SQLite / Flyway 上下文中断言版本 19 已应用、两列 `TEXT` 且 `notnull=0`；`legacyEntriesRemainNull` 断言 V19 前旧审计行仍为 `NULL`。
- 本轮未启动 PostgreSQL 实库回放；V19 为与 V8 / V10 同构的追加可空列，语法与既有 PostgreSQL 迁移一致。完整 PostgreSQL 空库回放建议随下一次存储迁移测试改造或 CI 执行补证（见 §7）。

## 6. 构建实跑记录

`mvn -B clean verify`：**BUILD SUCCESS**，总耗时 03:04。

| 模块 | Surefire 实跑 |
| --- | --- |
| sableos-core | 505 |
| sableos-provider | 67 |
| sableos-tool | 260 |
| sableos-storage | 158 |
| sableos-memory | 83 |
| sableos-channel-cli | 17 |
| sableos-web | 251 |
| sableos-cli | 14 |
| sableos-boot | 67 |
| **Surefire 合计** | **1422** |

Failsafe：`sableos-boot` **8** 项（`AgentPreflightIT` 4 + `ProviderFailureRecoveryAcceptanceIT` 4），Failures / Errors / Skipped 均为 0；Surefire + Failsafe 合计 **1430** 项。集成专项另跑的 provider 5 项与 storage 4 项不在默认 failsafe 内（按 §3.2 独立执行）。

## 7. 偏差、限制与风险

| 项 | 说明 | 影响 / 后续 |
| --- | --- | --- |
| TC-032-01 的“重启后回读” | `ProviderFailureRecoveryAcceptanceIT` 在同一 Spring 上下文中按 `runId` 回读审计；`LlmCallRecoveryMigrationIT` 用独立 Spring 上下文验证 V19 与 append-only 回读，但未在 boot IT 内对一次真实运行做应用上下文重启 | 迁移与按 `runId` 审计隔离已被两处测试覆盖；如需完全复刻“运行后重启”，可在后续把 boot IT 拆成两阶段上下文（成本较高，不阻塞本规格） |
| TC-032-02 禁用恢复组 | 该组由 `ProviderRecoveryCoordinatorTest.disabledRecoveryAbortsAfterSingleAttempt` 覆盖，未在 boot 验收类中再建一个 `enabled=false` 的 Spring 上下文 | 默认关闭是配置门禁，单测已钉死；boot 验收类专注 opt-in 路径 |
| TC-032-03 摘要与长期记忆 | 验收样本通过激进裁剪即可回到窗口，未触发 `SessionSummarizer` 摘要分支；测试中注入了受控摘要器但未断言长期记忆写入次数 | 若后续启用摘要路径，需补充“摘要审计 `SUMMARY_COMPRESSION` + 长期记忆零写入”专项用例 |
| TC-032-03 核心记忆保留 | 验收断言当前任务目标与工具配对保留，未单独构造“核心记忆”段落断言 | 019 既有 `PromptBuilderBudgetTest` 覆盖必需段不截断；032 不改变该策略 |
| SSE 断线场景 | 恢复事件通过 `RunEventBus` 订阅验证；未在 032 IT 内构造 SSE 连接断开后继续等待的场景 | 018 的断线不重置时限由既有 `RunCoordinator` 回归覆盖；032 等待只消耗活动预算，不重置 `deadlineAt` |
| PostgreSQL 实库 | 本轮未启动 PostgreSQL 回放 V1–V19 | SQLite 已实跑 V19；PostgreSQL DDL 与既有追加列同构。建议在 CI 或下一次存储迁移中补一次空库回放 |
| OWASP / CI | 仓库默认 `owasp.skip=true`，本地未跑 NVD 扫描 | 以 PR 的独立 CI dependency-check job 为准 |
| 既有测试基线 | 全量门禁 1422 + 8 项全绿，无新增失败、无跳过 | — |

## 8. H0–H6 结论

| 项 | 结论 | 证据 |
| --- | --- | --- |
| H0 开工与依赖 | 完成 | 已核对 PRD 第 15 项、`TechnicalSolution.md`、宪章、018 / 019 / 020 / 022 前序规格；零新增第三方依赖、零新增模块 |
| H1 设计保真 | 完成 | 交付入口 / 配置 / 契约与 `plan.md` 文件布局一致：core 编排、provider 分类与审计、storage V19、boot 装配、默认 `enabled=false` |
| H2 跨功能回归 | 完成 | 全量 1422 + 8 项全绿；`RunCoordinatorTest` 4、`PromptBuilderBudgetTest` 10、`ModelCapabilityRegistryTest` 4、`ProviderChatModelFactoryTest` 2、`DefaultInteractionServiceTest` 2、`ArchitectureTest` 4、`ToolSandboxWiringTest` 2 均通过 |
| H3 依赖核实 | 完成 | 无第三方接口变更；Spring AI `maxAttempts(1)` / `internalToolExecutionEnabled(false)` 保持；V19 双轨 DDL 对齐（PostgreSQL 实库回放限制见 §7） |
| H4 全局不变量 | 完成 | 见 §4；架构、单次尝试、逐次审计、唯一终态、副作用不重放、残缺工具零执行、取消等待与默认关闭均有自动化证据 |
| H5 实现质量 | 完成 | §3.1 / §3.2 / §3.3 命令实跑；Surefire 1422 + Failsafe 8，Failures / Errors / Skipped 均为 0；Spotless / Checkstyle / PMD / SpotBugs 全绿 |
| H6 验收与留证 | 完成 | 本报告记录用例 ID、测试类 / 方法、命令、环境、提交与结果；`spec.md` 状态更新为 Implemented，ROADMAP 第 15 项勾选 |

## 9. 状态

- `spec.md`：已完成（Implemented），TC-032-01~04 与 H0–H6 已勾选并附证据。
- `ROADMAP-018-034.md`：第 15 项（032）已勾选，头部进度更新为 **15 / 17**。
- 实现提交：`d855886`（`feat(032): finish provider failure recovery runtime and IT harness`）；本报告与规格 / 路线图更新随文档提交一并入库。
