# Tasks: 自动记忆候选与按需召回

**Feature**: `027-memory-candidates-recall` | **Branch**: `027-memory-candidates-recall` | **Flyway**: `V15`

> 输入：[spec.md](./spec.md) · [plan.md](./plan.md) · [data-model.md](./data-model.md) · [research.md](./research.md) · [contracts](./contracts) · [quickstart.md](./quickstart.md)
> 硬不变量：确认前正式写入为零；CORE 永不截断、过期核心保留原文并标 `[已过期·待复核]`；过期 / 作废 ARCHIVAL 与跨 Agent 一律不注入；core 零反向依赖；不新增第二个 `TaskDecorator`、禁 `InheritableThreadLocal`；提取异步有界、失败绝不影响主运行终态。

## Phase 0 · 开工与依赖（H0）

- [x] T001 核对前置（017/018/019/020/021 已交付）与本节范围，确认无新增第三方依赖、无新增 Maven 模块
- [x] T002 读现有实现：`MemoryProvider` / `LongTermMemoryStore` / `MemoryServiceImpl` / 三档 store / `MemoryEntryEntity`+Repository / V4 迁移 / `Profile` / `AgentLoader` / `AgentService` / `PromptBuilder` / `RuntimeContextSnapshot` / `AccessAuthorizer` / `SensitiveDataSanitizer` / `ProviderService` / `MemoryConfiguration`

## Phase 1 · 存储层（V15）

- [x] T003 [US1] 新增 `db/migration/{sqlite,postgresql}/V15__memory_candidates_and_metadata.sql`（`memory_entries` 追加 7 可空列 + `correlation_id` 部分唯一索引 + 有效召回索引；新建 `memory_candidates` 表与 5 个索引）
- [x] T004 [US1] `MemoryEntryEntity` 映射 V15 新增 7 列（保留既有 4 参构造）
- [x] T005 [US1] `MemoryEntryRepository` 新增：按 profile+scope 全量结构化读取（含作废）、按 `correlationId` 查重、按 `(id, profileName)` 条件作废
- [x] T006 [US1] 新增 `MemoryCandidateEntity` + `MemoryCandidateRepository`
- [x] T007 [US1] 新增 `JpaMemoryCandidateStore`（实现 `com.sableos.core.memory.MemoryCandidateStore`，全部状态迁移走条件 CAS）

## Phase 2 · core 契约（`com.sableos.core.memory`）

- [x] T008 [US1] 枚举与值对象：`MemoryFactScope` / `MemoryCategory` / `CandidateStatus` / `CandidateWriteStage` / `SensitiveExtractionPolicy` / `MemoryExtractionConfig` / `MemoryFactMetadata` / `MemoryEntryRecord` / `MemoryRecallQuery` / `MemoryCandidate`
- [x] T009 [US1] `MemoryCorrelationIds`（确定性 `correlation_id` 与规范化事实指纹）
- [x] T010 [US1] 端口：`MemoryCandidateStore` / `MemoryReconciliationProbe` / `MemoryExtractor` + `PostRunMemoryExtractionListener` / `MemoryConfirmationService`
- [x] T011 [US1] 领域异常：`MemoryCandidateNotFoundException`(404) / `MemoryEntryNotFoundException`(404) / `MemoryCandidateConflictException`(409) / `MemoryBackendUnavailableException`(503)
- [x] T012 [US2] `MemoryProvider` 新增 `default memorySection(Profile, MemoryRecallQuery)`（旧调用方零改动）
- [x] T013 [US1] `Profile` 新增第 13 个组件 `MemoryExtractionConfig memoryExtraction`（保留既有 10 / 11 / 12 参构造）
- [x] T014 [US1] `AgentLoader` 解析并校验 `AGENT.md` frontmatter `memory_extraction` 段（缺省 disabled）
- [x] T015 [US1] `AgentService` 终态后会话落库完成时触发 `PostRunMemoryExtractionListener`（异常隔离、非 PREFLIGHT、仅 COMPLETED）
- [x] T016 [US2] `PromptBuilder` 向 `MemoryProvider` 传当前用户任务文本构造的 `MemoryRecallQuery`（两条组装路径都接）

## Phase 3 · memory 模块

- [x] T017 [US2] `LongTermMemoryStore` 追加 4 个 `default` 扩展方法（`appendWithMetadata` / `loadEntries` / `probeByCorrelationId` / `invalidateEntry`），既有 3 方法签名与行为不变
- [x] T018 [US2] `MemoryScope` 增加与 `MemoryFactScope` 互转
- [x] T019 [US2] `MarkdownMemoryStore`：行尾 `<!-- sableos:mem {...} -->` 元信息、条纹 `ReentrantLock` + 原子替换、`correlationId` 探针、授权作废、渲染时剥离注释、过期核心标注、旧行零破坏
- [x] T020 [US2] `SqliteMemoryStore`：V15 元信息列读写、过期核心标注、过期 / 作废归档排除、`correlationId` 探针、授权作废
- [x] T021 [US2] `Mem0MemoryStore`：`metadata` 携带全量元信息与 `correlation_id`、读 `id`/`score`、分页截断判 `INDETERMINATE`、授权作废
- [x] T022 [US2] `MemoryService` / `MemoryServiceImpl`：新增带元信息写入、结构化读取、按需召回（相关性 × 来源有效性 × 时效）、核心过期标记、归档过期 / 作废排除、Agent 隔离
- [x] T023 [US1] `extraction/`：`MemoryExtractionProperties` / `MemoryExtractionExecutor`（有界并发 + `RuntimeContextSnapshot` 显式传播）/ `LlmMemoryExtractor` / `ExtractionPromptTemplates`
- [x] T024 [US1] `confirmation/`：`MemoryConfirmationServiceImpl`（两阶段提交、去重、安全重试、对账、授权写入与作废、018 鉴权）/ `StartupMemoryReconciler`

## Phase 4 · Web 与装配

- [x] T025 [US1] `MemoryAdminApiController` 6 端点 + 5 DTO（`MemoryCandidateView` / `ApproveCandidateRequest` / `RejectCandidateRequest` / `CreateMemoryEntryRequest` / `MemoryEntryView`）
- [x] T026 [US1] `GlobalExceptionHandler` 映射 027 四类领域异常（401/403 已有，404/409/503 新增）
- [x] T027 [US1] `AgentApiController` 既有 `GET /{name}/memory` 保持兼容（核心过期标注、过期 / 作废归档排除）
- [x] T028 [US1] `MemoryConfiguration` 装配提取执行器 / 提取器 / 候选存储 / 确认服务 / 启动对账，并把监听器挂到 `AgentService`（不注册第二个 `TaskDecorator`）

## Phase 5 · 测试（H5）

- [x] T029 `MemoryCorrelationIdsTest`（确定性关联键与规范化指纹）
- [x] T030 `AgentLoaderMemoryExtractionTest`（frontmatter 解析、默认值与非法值）
- [x] T031 `JpaMemoryCandidateStoreTest`（V15 迁移实测、条件 CAS、唯一 `correlation_id`、遗留 WRITING 扫描）
- [x] T032 `LlmMemoryExtractorTest`（TC-027-01：门闩隔离主运行终态、PREFLIGHT 排除、独立 `llm_calls` 审计、Trace/Agent 跨线程传播、提取失败不污染终态）
- [x] T033 `MemoryConfirmationServiceTest`（TC-027-02 / TC-027-05：拒绝与过期零写入、重复批准幂等、去重复用、提交前失败安全重试、提交后失联 + 重启对账允许 / 禁止回查）
- [x] T034 `MemoryRecallScoringTest`（TC-027-03：相关有效召回、过期归档排除、过期核心保留原文并标失效、跨 Agent 隔离、019 摘要互不污染）
- [x] T035 `ThreeBackendCompatibilityTest`（TC-027-04 / TC-027-05：三档旧格式兼容、`save_memory` / `recall_memory` 回归、来源与时间可查、授权作废、重启保留）
- [x] T036 `MemoryAdminApiControllerTest`（6 端点 401/403/404/409/503/200、5 字段信封、源会话可见性隔离、越权作废拒绝）

## Phase 6 · 门禁与验收（H2/H4/H5/H6）

- [x] T037 `mvn spotless:apply` + `mvn -B clean verify -Dowasp.skip=true` 全绿
- [x] T038 回归 `MemoryStoreContractTest` / `MemoryToolsTest` / `MemoryServiceImplTest` / `MarkdownMemoryStoreTest` / `SqliteMemoryStoreTest` / `Mem0MemoryStoreTest` / `PromptBuilderTest` / 019 摘要隔离 / `ArchitectureTest` / `ObservabilityConfigTest`
- [x] T039 出 `acceptance-report.md`（H0–H6 + TC-027-01..05 证据）、更新 `spec.md` 状态、勾选 ROADMAP、同步 `AGENTS.md` §10
