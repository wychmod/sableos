# 验收报告 — 自动记忆候选与按需召回（027）

**Feature**: `027-memory-candidates-recall` · **Flyway**: `V15`（SQLite / PostgreSQL 双轨） · **验收日期**: 2026-12-05

**提交**: 见本 PR（分支 `027-memory-candidates-recall`）

## 1. 交付范围

| 层 | 交付物 |
| --- | --- |
| 存储 | `V15__memory_candidates_and_metadata.sql`（双轨）：`memory_entries` 追加 7 可空列 + `correlation_id` 部分唯一索引 + 有效召回索引；新建 `memory_candidates` 表与 5 个索引 |
| 存储 | `MemoryEntryEntity` / `MemoryEntryRepository` 扩列与结构化查询；`MemoryCandidateEntity` / `MemoryCandidateRepository` / `JpaMemoryCandidateStore`（全部状态迁移走条件 CAS） |
| core | `com.sableos.core.memory.*`：`MemoryFactScope` / `MemoryCategory` / `CandidateStatus` / `CandidateWriteStage` / `SensitiveExtractionPolicy` / `MemoryExtractionConfig` / `MemoryFactMetadata` / `MemoryEntryRecord` / `MemoryRecallQuery` / `MemoryCandidate` / `MemoryCandidateIds` / `MemoryCorrelationIds` / `MemoryCandidateStore` / `MemoryReconciliationProbe` / `MemoryExtractor` / `PostRunMemoryExtractionListener` / `MemoryConfirmationService` + 4 个领域异常 |
| core | `MemoryProvider` 新增 `default memorySection(Profile, MemoryRecallQuery)`；`Profile` 新增第 13 组件 `memoryExtraction`（保留 10 / 11 / 12 参构造）；`AgentLoader` 解析 `memory_extraction`；`AgentService` 终态后触发提取（异常隔离、非 PREFLIGHT、仅 COMPLETED）；`PromptBuilder` 两条组装路径都传 `MemoryRecallQuery` |
| memory | `LongTermMemoryStore` 4 个 `default` 扩展方法；`MemoryScope` 与 `MemoryFactScope` 互转；三档后端元信息（Markdown 行尾 HTML 注释 / SQLite V15 列 / Mem0 `metadata`）与探针 / 作废；`MemoryServiceImpl` 按需召回打分、核心不截断 + 过期标注、归档过期 / 作废排除、Agent 隔离 |
| memory | `extraction/`：`MemoryExtractionProperties` / `MemoryReconciliationProperties` / `MemoryRecallProperties` / `MemoryExtractionExecutor`（有界虚拟线程 + `RuntimeContextSnapshot` 显式传播）/ `LlmMemoryExtractor` / `ExtractionPromptTemplates` / `ExtractionJsonParser` / `ExtractedFact` |
| memory | `confirmation/`：`MemoryConfirmationServiceImpl`（两阶段提交、去重、安全重试、对账、授权写入与作废、018 鉴权）/ `StartupMemoryReconciler` |
| web | `MemoryAdminApiController` 6 端点 + 5 DTO；`GlobalExceptionHandler` 新增 404 / 409 / 503 三类映射 |
| boot | `MemoryConfiguration` 装配候选存储 / 提取执行器 / 提取器 / 确认服务 / 启动对账；`ReactConfiguration.agentService` 挂监听器（不注册第二个 `TaskDecorator`） |

## 2. 自动化验收用例（TC-027-01 ~ 05）

| 用例 | 覆盖测试类 | 关键断言 | 实跑结果 |
| --- | --- | --- | --- |
| TC-027-01 候选异步生成与来源 | `LlmMemoryExtractorTest`（8 例）、`MemoryAdminApiControllerTest`（12 例） | 门闩未释放时 `submitAsync` 毫秒级返回；释放后生成候选带 `sourceRunId` / `sourceSessionId` / 分类 / 建议时效 / `extractionLlmCallId`；Agent 未启用、实例开关关闭、PREFLIGHT、非 COMPLETED 一律零候选零调用；提取模型抛异常被隔离；敏感命中 SKIP 跳过 / FLAG 脱敏标记 | 通过 |
| TC-027-02 确认、重复与失败重试 | `MemoryConfirmationServiceTest`（11 例） | 拒绝与已过期零写入；编辑 + 显式 scope 批准写一次；同 scope 重复批准幂等；不同 scope 409；同指纹去重复用零额外写入；提交前失败抛 503 并回退 `PENDING(FAILED_RETRYABLE)`，重试后只写一次 | 通过 |
| TC-027-03 有效期与 Agent 隔离 | `MemoryRecallScoringTest`（6 例）、`MemoryAdminApiControllerTest` | 有效相关归档注入、过期归档排除；跨 Agent 私有事实不注入；过期核心保留原文并标 `[已过期·待复核]`；已作废核心不注入；核心区条数超限仍全量保留；未认证 401 / 越权 403 / 跨 Agent 404 | 通过 |
| TC-027-04 手动记忆及三档后端对照 | `ThreeBackendCompatibilityTest`（7 例） | Markdown 旧格式无注释行兼容、`save_memory` / `recall_memory` 回归；元信息写入后可读出来源 / 分类 / 关联键；渲染进提示词剥离内部注释；探针命中；授权作废后退出召回、跨 Agent 作废被拒；Mem0 旧记录无元信息字段仍可读、元信息写入携带 `correlation_id` | 通过 |
| TC-027-05 提交后回执丢失及重启 | `MemoryConfirmationServiceTest`、`ThreeBackendCompatibilityTest` | 提交后失联转 `PENDING_RECONCILIATION`，探针 `FOUND` 收敛 `APPROVED(RECONCILED)` 且零额外写入；探针 `INDETERMINATE` 保持待对账不追加；探针 `NOT_FOUND` 安全重试一次；启动扫描 `PRE_SUBMIT` 回退 `PENDING`、`SUBMITTING` 转待对账并经探针收敛；Mem0 探针禁用恒 `INDETERMINATE` | 通过 |
| 契约与迁移 | `JpaMemoryCandidateStoreTest`（9 例）、`MemoryCorrelationIdsTest`（6 例）、`AgentLoaderMemoryExtractionTest`（6 例） | V15 迁移实测（扩列 + 建表）；条件 CAS 仅首次生效；`claimForWrite` → `markSubmitting` → `markApproved` 全链路；回退可重新 claim；待对账 → reclaim；到期 PENDING 切 EXPIRED；遗留 WRITING / PENDING_RECONCILIATION 被扫描捞出；关联键与指纹确定性；frontmatter 解析与非法值拒绝 | 通过 |

## 3. 门禁与回归（H2 / H4 / H5）

命令（仓库根目录，JDK 21）：

```bash
mvn -B clean verify -Dowasp.skip=true
```

结果：**BUILD SUCCESS**，9 个模块全绿，**1190 项测试全部通过**（core 405 / provider 43 / tool 246 / storage 129 / memory 76 / channel-cli 17 / web 193 / cli 14 / boot 67）。

四条质量门槛（Spotless / P3C-PMD / Checkstyle / SpotBugs + findsecbugs）均通过。本轮修复的静态检查项：`AvoidComplexConditionRule`（3 处提取布尔变量）、`UndefineMagicConstantRule`（常量）、`IMPROPER_UNICODE`（3 处定点抑制 + 两处改为精确比较）、`EI_EXPOSE_REP(2)`（record 只读快照抑制）、`NP_NULL_ON_SOME_PATH_FROM_RETURN_VALUE` + `PATH_TRAVERSAL_IN`（临时文件固定前缀 + 定点抑制）、`REC_CATCH_EXCEPTION`（收窄为 `JsonProcessingException`）、`CRLF_INJECTION_LOGS`（改字面量 `replaceAll`）。

跨功能回归（H2）：`MemoryStoreContractTest` 四契约、`MemoryToolsTest`、`MemoryServiceImplTest`、`MarkdownMemoryStoreTest`、`SqliteMemoryStoreTest`、`Mem0MemoryStoreTest`、`PromptBuilderTest` / `PromptBuilderBudgetTest` / `PromptBuilderStructuredMessageTest`、`SessionSummarizerTest`（019 摘要与长期记忆互不污染）、`ArchitectureTest`（core 零反向依赖）、`ObservabilityConfigTest`（单 `TaskDecorator`）全部通过。

## 4. 全局不变量核对（H4）

| 不变量 | 证据 |
| --- | --- |
| 确认前正式写入为零 | `PENDING` / `REJECTED` / `EXPIRED` 三态无任何后端调用路径；`MemoryConfirmationServiceTest` 断言 `appends` 计数 |
| CORE 永不截断、过期核心保留原文并标失效 | `MemoryRecallScoringTest.coreNeverTruncated` / `expiredCore_keptWithMarker`；三档后端 `renderCore` 同一口径 |
| 过期 / 作废 ARCHIVAL 与跨 Agent 一律不注入 | `MemoryRecallScoringTest`、`ThreeBackendCompatibilityTest`、`MarkdownMemoryStoreTest` |
| core 零反向依赖 | `ArchitectureTest` 通过；全部新契约在 `com.sableos.core.memory` |
| 不新增第二个 `TaskDecorator`、禁 `InheritableThreadLocal` | `MemoryExtractionExecutor` 用 `RuntimeContextSnapshot` 显式传播；`ObservabilityConfigTest` 通过 |
| 提取异步有界、失败不影响主运行终态 | `LlmMemoryExtractorTest.submitAsync_doesNotBlockOnLatch` / `providerFailure_isolated`；`AgentService.notifyMemoryExtraction` 吞掉一切 `Throwable` |
| 跨线程保留 trace 与 Agent 上下文 | 提取任务在 `try-with-resources` 内 `openInCurrentThread()`；候选记录 `extractionTraceId` 承接主运行 traceId |
| 审计 day one 落库 | 提取调用走既有 `ProviderService.chat` → `llm_calls`；`extractionLlmCallId` 回填 |

## 5. 条件项与限制

- **H3 依赖核实**：本项未引入任何新增第三方依赖；Mem0 使用既有 `RestClient`，SQLite / PG 使用既有 JDBC 与 Flyway。
- **快照式提取**：候选提取在主运行终态、会话落库之后才执行，读取的是只读会话快照；提取失败只记日志。
- **重启对账不代管理员重试写入**：`reconcileUnfinishedOnStartup` 对探针 `NOT_FOUND` 的样本只记录 `RESTART_SAFE_RETRY_REQUIRES_ADMIN`，真实重试须由管理员显式批准（缺少操作者授权时不做写入），以保证「确认前正式写入为零」与操作者可追溯。
- **Mem0 分页上限**：探针触及 `MAX_PAGES` 时一律返回 `INDETERMINATE`，绝不误判 `NOT_FOUND`。

## 6. 状态

- `spec.md` 状态：Draft → **Implemented**（H0–H6 均有据可查）
- `tasks.md`：T001–T039 全部完成
- `ROADMAP-018-034.md`：第 10 项（027）已勾选
- `AGENTS.md` §10：已同步 027 硬约定与本条落地索引
