---

description: "Task list for 019 context budget and long-result management"
---

# Tasks: 长对话与大结果管理（上下文预算、结果引用与会话摘要）

**Input**: Design documents from `/specs/019-context-budget/`

**Prerequisites**: plan.md, spec.md, research.md, data-model.md, contracts/, quickstart.md

**Tests**: 规格 H5 与 TC-019-01～TC-019-04 要求每个可由机器判定的必验断言都有自动化测试。本清单包含这些测试。

**Organization**: 按两期交付拆分。Phase 1（US1）交付预算分配、工具配对、大结果引用与超限快速失败；Phase 2（US2）交付版本化会话摘要与重启续接。两期共用 V9 迁移。

## Format: `[ID] [P?] [Story] Description`

- **[P]**: 可并行（不同文件、不依赖未完成任务）
- **[Story]**: US1 / US2

## Phase 1: Setup

**Purpose**: 钉住 019 的交付边界，不新增模块、不新增第三方依赖

- [X] T001 核对 017 / 018 基线：`Session` 已带 `historyVersion`，`sessions` / `llm_calls` / `tool_invocations` 已带 018 列，Flyway 最新为 V8；本项只追加双轨 `V9__session_summaries_and_tool_refs.sql`
- [X] T002 确认 `sableos-core` 不依赖其他 `com.sableos.*` 模块（`ArchitectureTest` 红线），预算、引用与摘要契约全部放 `com.sableos.core.prompt`
- [X] T003 确认 `sableos-tool` 仍是唯一工具模块，`read_tool_result` 落 `com.sableos.tool.builtin`；`sableos-web` 只经 core 契约访问引用存储

---

## Phase 2: Foundational (Blocking)

**Purpose**: 预算内核、V9 迁移与存储端口，两期都依赖

- [X] T004 [P] 在 `sableos-core/src/main/java/com/sableos/core/prompt/` 增加 `ContextBudgetPolicy`（含 `ModelWindowOverride` 与 `defaults()`）、`TokenEstimator`、`CalibratingTokenEstimator`（启发式 + EMA 校准 + 未知模型保守倍率，`ConcurrentHashMap.compute` 无锁更新）、`BudgetBreakdown`、`BudgetExceededException`
- [X] T005 [P] 增加 `ToolResultRefStatus`、`ToolResultRef`、`ToolResultRefContent`、`ToolResultRefStore`（含 `CreateToolResultRefCommand`）、`ToolResultRefIds`（`tref_` + 16 位 hex，`ThreadLocalRandom` + 带理由的定点抑制）、`ToolResultRefSnippetFormatter`（首尾节选、按 token 预算收缩、代理对不截半）
- [X] T006 [P] 增加 `SessionSummaryStatus`、`SessionSummary`、`SessionSummaryStore`、`SessionSummarizer`、`ProviderBackedSessionSummarizer`（统一走 `ProviderService.chat` 落 `llm_calls`，不触碰长期记忆）
- [X] T007 [P] 按 `data-model.md` 写入 SQLite 与 PostgreSQL 的 V9：`tool_result_refs`（含 `(session_id, message_index)` 唯一约束与三个索引）、`session_summaries`（含 `(session_id, summary_version)` 唯一约束与两个索引）
- [X] T008 在 `sableos-storage/.../storage/prompt/` 实现 `ToolResultRefEntity`、`ToolResultRefRepository`、`JpaToolResultRefStore`（幂等 `getOrCreate`、会话绑定查询、派生缓存失效回退原文、`markCacheExpiredByArtifactId`）
- [X] T009 在 `sableos-storage/.../storage/prompt/` 实现 `SessionSummaryEntity`、`SessionSummaryRepository`、`JpaSessionSummaryStore`（单 `ACTIVE`、`saveActive` 同事务置旧摘要 `SUPERSEDED`、`recordFailure` 不动既有 `ACTIVE`、`markInvalidated`）

**Checkpoint**: 预算、引用、摘要的契约与表结构可单测，尚未接 Web / CLI

---

## Phase 3: User Story 1 - 在预算内使用大结果（Priority: P1）

**Goal**: 以模型窗口为上限组装上下文；保持当前任务与工具调用配对；超预算工具结果替换为受控片段 + 引用，原始历史与审计不篡改；必需内容装不下时零调用失败

**Independent Test**: 小窗口捕获型 Mock + 两份长网页，断言每次请求输入加预留输出在窗口内、配对完整、引用可回查；边界样本等于上限放行、超限零调用

### Tests for User Story 1

- [X] T010 [P] [US1] `sableos-core/src/test/java/com/sableos/core/prompt/CalibratingTokenEstimatorTest.java`：中文/ASCII 估算上界、未知模型额外保守倍率、`usage` 缺失不污染校准、EMA 收敛与上下界钳位
- [X] T011 [P] [US1] `sableos-core/src/test/java/com/sableos/core/prompt/PromptBuilderBudgetTest.java`：TC-019-01 长网页与工具配对、TC-019-02 等于上限放行 / 超限零调用、历史按 `HistoryUnit` 整组进退、`session.messages()` 前后不变
- [X] T012 [P] [US1] `sableos-storage/src/test/java/com/sableos/storage/prompt/JpaToolResultRefStoreTest.java`：V9 建表、幂等登记、跨会话 `find` 为空、缓存失效回退原文、来源缺失返回 `EXPIRED` / `UNAVAILABLE`
- [X] T013 [P] [US1] `sableos-tool/src/test/java/com/sableos/tool/builtin/ToolResultRefToolsTest.java`：TC-019-03 同会话分页读取、跨会话拒绝、不可用状态显式提示、`maxChars` 硬上限
- [X] T014 [P] [US1] `sableos-web/src/test/java/com/sableos/web/api/ToolRefApiControllerTest.java`：401 / 403 / 404 / 400 与 5 字段信封、跨会话探测无泄露

### Implementation for User Story 1

- [X] T015 [US1] 扩展 `PromptBuilder`：保留既有构造器与 `build(Session, Profile)`；新增完整构造器与 `buildWithBudget(...)`，按「必需段 + 预留输出 ≤ 窗口」预检，必需段超限抛 `BudgetExceededException`（零 Provider 调用）
- [X] T016 [US1] `PromptBuilder` 历史按 `HistoryUnit` 分组（单消息 / `ASSISTANT(toolCalls)` + 连续 `TOOL`），当前轮配对整组保留，较早历史从新到旧整组装入，超预算工具结果经 `ToolResultRefSnippetFormatter` 收缩并登记 `ToolResultRef`
- [X] T017 [US1] 修改 `ReActLoop`：改调 `buildWithBudget`，收到真实 `Usage.promptTokens` 时回传 `TokenEstimator.recordActualUsage`，不吞 `BudgetExceededException`
- [X] T018 [US1] 修改 `RunCoordinator.reasonOf`：`BudgetExceededException` → `CONTEXT_BUDGET_EXCEEDED`，018 运行进入唯一 `FAILED` 终态
- [X] T019 [US1] `sableos-tool` 增加 `ToolResultRefTools.readToolResult`（会话硬锁定、跨会话拒绝、默认 4000 / 上限 16000、页眉标注）并在 `ToolSandboxWiringTest.EXEMPTIONS` 登记理由、同步工具方法数下限
- [X] T020 [US1] `sableos-web` 增加 `ToolRefApiController` 两个只读 GET 端点与 `ToolResultRefSummaryView` / `ToolResultRefDetailView`；`GlobalExceptionHandler` 增加 `BudgetExceededException` → 400
- [X] T021 [US1] `sableos-boot` 增加 `ContextBudgetProperties`（`sableos.context.*`，启动期 fail-fast 校验）、`ContextBudgetConfiguration`（策略 / 估算器 / 引用存储 / 摘要存储 / 摘要器），并改 `ReactConfiguration`、`ToolConfiguration` 接线；`application.yaml` 补默认配置

**Checkpoint**: US1 在单元与存储层可验收 TC-019-01 / 02 / 03

---

## Phase 4: User Story 2 - 继续长会话（Priority: P2）

**Goal**: 较早历史生成带覆盖边界的版本化摘要；重启后沿用有效摘要与原样近期历史；摘要调用落 `llm_calls` 并按 018 关联运行；失败不改原文、不写长期记忆

**Independent Test**: 同一会话多轮积累后触发成功摘要，重建 `PromptBuilder` / 存储后继续，断言旧决定与近期标记同时出现、摘要审计可按会话查询；切失败模式后回退且 `session.messages()` 与 `MEMORY.md` 不变

### Tests for User Story 2

- [X] T022 [P] [US2] `sableos-core/src/test/java/com/sableos/core/prompt/SessionSummarizerTest.java`：TC-019-04 版本绑定、覆盖边界对齐完整 `HistoryUnit`、失败回退不改原文、长期记忆零写入
- [X] T023 [P] [US2] `sableos-storage/src/test/java/com/sableos/storage/prompt/JpaSessionSummaryStoreTest.java`：V9 摘要持久化、重启恢复、单 `ACTIVE` 不变量、`FAILED` 不覆盖 `ACTIVE`

### Implementation for User Story 2

- [X] T024 [US2] `PromptBuilder.buildWithBudget` 接入摘要：校验 `historyVersion` + `coveredUntilIndex` + `coveredDigest`，失效摘要标 `INVALIDATED`；满足阈值时同步生成新摘要（保留最近 `keepRecentUnits` 个完整单元），成功后 `saveActive`，失败 `recordFailure` 并沿用旧摘要 + 有界裁剪
- [X] T025 [US2] `sableos-boot` 的 `ContextBudgetConfiguration` 装配 `ProviderBackedSessionSummarizer`，`application.yaml` 的 `sableos.context.summary` 默认开启；`ProviderService.chat` 在 `RunContext` 作用域内自动落 `run_id`
- [X] T026 [US2] `sableos-boot/src/test/java/com/sableos/boot/prompt/ContextBudgetIntegrationTest.java`（`@Tag("integration")`）：TC-019-01～04 端到端剧本，含重启续接、引用隔离与缓存失效回退

---

## Phase 5: Polish

- [X] T027 [P] 全量 `mvn spotless:apply` + `mvn -B clean verify` 全绿
- [X] T028 [P] 必验 integration 用例 `-DexcludedGroups= -Dgroups=integration` 实跑留证
- [X] T029 回填 `acceptance-report.md`（H0–H6、用例证据、命令、提交）并更新 `spec.md` 完成状态与 `ROADMAP-018-034.md` 勾选
- [X] T030 更新 `AGENTS.md` 第 10 章 B 索引与 C 硬约定，记录 V9、引用回查、摘要触发与失败回退口径
