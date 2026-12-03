# Implementation Plan: 长对话与大结果管理（上下文预算、结果引用与会话摘要）

**Branch**: `019-context-budget` | **Date**: 2026-12-03 | **Spec**: [spec.md](./spec.md)

**Input**: Feature specification from `/specs/019-context-budget/spec.md`

## Summary

将当前 `PromptBuilder` 按固定条数（`maxHistoryTurns`）朴素截断历史的机制，升级为**以模型窗口为上限的预算驱动上下文管理体系**，同时严格保证原始会话历史、工具审计记录与核心长期记忆不被篡改或截断。

按规格约定，本特性采用**两期分步交付**：

1. **第一期（Phase 1：FR-001 ~ FR-004，预算管理与大结果引用）**：
   - 在 `sableos-core` 建立 `ContextBudgetPolicy`、校准型 `TokenEstimator`（结合真实 `Usage` 反馈与未知模型保守回退）、`BudgetBreakdown` 与 `BudgetExceededException`。
   - 重构 `PromptBuilder` 组装路径：以模型窗口为上限区分「必需段（系统/Agent 指令、不可截断核心记忆、工具定义、当前用户任务）+ 预留输出」与「可编排段」；发起模型请求前预检，必需段超限时直接快速失败（零次模型调用，指向 018 `RunStatus.FAILED` 可读终态并点名可调整来源）。
   - 历史按原子单元（`HistoryUnit`）处理：单条消息与 `ASSISTANT(toolCalls) + 对应连续 TOOL 结果` 成组保留或整组裁剪，不破坏配对与顺序。
   - 超预算工具结果在发往模型前替换为「受控片段 + `ToolResultRef` 引用」，并写入 `tool_result_refs` 表（保留原 `sessions.messages_json` 与 `tool_invocations.result_json` 完整不改）；提供受 018 `AccessAuthorizer` 保护的回查端点 `GET /api/v1/sessions/{sessionId}/tool-refs/{refId}` 与会话锁定内置读取工具 `read_tool_result`，并与 034 `TemporaryArtifactRegistry` 衔接派生缓存失效兜底语义。
   - 第一期完成后验收 `TC-019-01`、`TC-019-02`、`TC-019-03`，在 `acceptance-report.md` 记录「第一期已验收」；在第二期实现并验收前，整份 PRD 仍保持「待实现 / 待验收」。
2. **第二期（Phase 2：FR-005 ~ FR-006，版本化会话摘要与重启续接）**：
   - 在 `sableos-core` 与 `sableos-storage` 落地 `SessionSummary`、`SessionSummaryStore` 与 `SessionSummarizer`，摘要与 `sessions.history_version`（来自 018 V8）、`covered_until_index` 及前序消息摘要指纹绑定，重启后自动恢复有效摘要与原样近期历史。
   - 摘要模型调用统一走既有 `ProviderService.chat(...)`，在当前运行 `RunContext` / `TraceContext` 下落 `llm_calls` 审计并按 018 关联 `run_id`；摘要失败时记录失败审计、沿用最近有效摘要或退化为有界裁剪，绝不改写原文。
   - 会话摘要仅用于单会话上下文编排，与长期记忆（`MemoryProvider` / `MEMORY.md` / `memory_entries` / 027 `memory_candidates`）零耦合、零自动写入。
   - 第二期完成后补验 `TC-019-04` 及全量 H0–H6 门禁，整份 PRD 方可标记为「已完成（Implemented）」。

## Technical Context

**Language/Version**: JDK 21（`maven.compiler.release=21`）。受仓库 PMD 6.55 `targetJdk=17` 解析限制，**禁止使用 Java 18–21 语法**（如 record patterns、pattern matching for switch），可使用 Java 17 的 `record`、`sealed` 与 `instanceof` 模式变量。

**Primary Dependencies**: Spring Boot `3.5.16`（EOL 过渡线，本规格不做 Boot 4 升级）、Spring AI `1.1.8`、Spring AI Alibaba `1.1.2.4-security-fix`（仅用 Provider 抽象与 `@Tool` schema，禁自动执行）、Spring Data JPA + Flyway、SQLite JDBC `3.53.4.0`、PostgreSQL `42.7.12`、Jackson（复用既有依赖，不新增第三方依赖）。

**Storage**: Flyway 双轨新增 **V9**（`V9__session_summaries_and_tool_refs.sql`，同时提供 `sqlite/` 与 `postgresql/` 版本），创建 `session_summaries` 与 `tool_result_refs` 两张表；`hibernate.ddl-auto=none`。依赖 018 V8 在 `sessions` 表新增的 `history_version`、`owner_principal_id`、`visibility` 列及 `llm_calls.run_id`、`tool_invocations.run_id` / `tool_call_id` 列。

**Testing**: JUnit 5 + AssertJ + Mockito（捕获型 Mock Provider 校验每次发送输入、调用计数与 `Usage` 反馈）+ Spring Data JPA SQLite 临时库重启测试 + `MockMvcBuilders.standaloneSetup`（Web 授权回查与跨会话隔离测试）。端到端集成用例打 `@Tag("integration")`。

**Target Platform**: Linux / Windows / macOS 单机单体 fat JAR（SQLite 默认档 + PostgreSQL 部署档）。

**Project Type**: Maven 多模块单体应用（沿用现有 9 个模块，不新增模块）。

**Performance Goals**:

- 单次上下文预算估算与历史编排控制在 `< 10ms`（纯内存文本/JSON 遍历与校准乘法，无外部 tokenizer 进程调用）。
- `ToolResultRef` 写入与回查在百毫秒级（SQLite WAL + `IMMEDIATE` 事务模式）。
- 摘要生成仅在较早未覆盖历史超出阈值时触发，不阻塞无关会话（沿用 `AgentService` 64 槽位 `ReentrantLock` 条纹锁）。

**Constraints**:

- **`ArchitectureTest` 红线**：`com.sableos.core..` 不得依赖任何其他 `com.sableos.*` 模块；存储契约（`ToolResultRefStore`、`SessionSummaryStore`）、安全鉴权（018 `AccessAuthorizer`）、派生缓存注册（034 `TemporaryArtifactRegistry`）全部在 `sableos-core` 以接口声明、由 `sableos-storage` / `sableos-boot` 实现与装配。
- **不新增 Maven 模块**：全部代码落在 `sableos-core`、`sableos-storage`、`sableos-tool`、`sableos-web`、`sableos-boot`；`sableos-tool` 仍是唯一工具模块（宪章原则 V）。
- **JPA 归属唯一**：`sableos-cli` 的 `SableOsRuntime` 保持为 `@EnableJpaRepositories("com.sableos.storage")` 与 `@EntityScan("com.sableos.storage")` 的唯一声明处，新实体与 Repository 放于 `com.sableos.storage.prompt` 包下自动被扫描。
- **唯一 `TaskDecorator`**：不新增任何 `TaskDecorator` bean（全容器仅 `ObservabilityConfig` 一个）。
- **JDK 21 虚拟线程锁纪律**：绝不在 `synchronized` 内执行 JDBC、LLM 摘要请求或文件/缓存 I/O；并发校准状态用 `ConcurrentHashMap` + 无锁更新或 `ReentrantLock`。
- **上下文传播纪律**：绝不使用 `InheritableThreadLocal`；跨线程场景复用 018 `RuntimeContextSnapshot` 并在 `finally` 恢复。
- **Web 契约与日志卫生**：响应体严格保持 5 字段 `ApiResponse`（无 `@JsonInclude(NON_NULL)`）；日志中所有用户可控字符串一律用 `String.replaceAll("[\r\n]", "_")` 净化（满足 Find Security Bugs）。
- **核心记忆不可截断 & 原始历史不可篡改**：`MemoryProvider.memorySection(profile)` 归入必需段，永不裁剪；`sessions.messages_json` 与 `tool_invocations.result_json` 永不被裁剪文本覆盖。

**Scale/Scope**:

- 核心契约与实现：10 个 `com.sableos.core.prompt.*` 类型 + `PromptBuilder` / `ReActLoop` 扩展。
- 存储层：1 组双轨 Flyway 迁移（V9）+ 2 个 JPA 实体 / 2 个 Repository / 2 个 Store 实现。
- 工具层：1 个只读内置工具 `ToolResultRefTools`（`read_tool_result`，显式列入 `ToolSandboxWiringTest.EXEMPTIONS`）。
- Web 层：1 个受权回查控制器 `ToolRefApiController`（2 个只读 GET 端点）+ `GlobalExceptionHandler` 新增 `BudgetExceededException` → 400 映射。
- 装配层：`sableos-boot` 新增 `ContextBudgetConfiguration` + `ContextBudgetProperties`（`sableos.context.*`）。

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-check after Phase 1 design.*

### 原则逐条审查（Pre-Design & Post-Design）

| 原则 | Pre-Design | Post-Design | 依据 |
| --- | --- | --- | --- |
| I. JDK 21 + Spring Boot 3.x 单体 | ✅ PASS | ✅ PASS | 沿用现有 9 模块与 Boot 3.5.16，不新增模块，遵守 PMD `targetJdk=17` 语法约束，无阻塞 `synchronized` |
| II. 自实现 ReAct 循环 | ✅ PASS | ✅ PASS | 预算预检、大结果引用替换、用量回传与摘要触发全部由 `sableos-core` 自主编排，不引入 Spring AI Agent 抽象 |
| III. Spring AI 只用一半 | ✅ PASS | ✅ PASS | `internalToolExecutionEnabled(false)` 保持不变；`read_tool_result` 经 `ToolExecutor` 统一执行与审计 |
| IV. Provider 显式映射 | ✅ PASS | ✅ PASS | 摘要模型沿用当前 Agent 的 `Profile.provider` 或显式配置的 `sableos.context.summary.{provider,model}`，不做类型扫描 |
| V. Tool 单模块 + Agent 目录归 core | ✅ PASS | ✅ PASS | `ToolResultRefTools` 落于唯一的 `sableos-tool` 模块；`ContextLoader` 与预算编排留在 `sableos-core` |
| VI. 审计 day one 落库 | ✅ PASS | ✅ PASS | 原工具审计 `tool_invocations` 完整保留不篡改；摘要调用经 `ProviderService.chat` 落 `llm_calls` 并按 018 关联 `run_id`；`session_summaries` 同步留存成败记录 |
| VII. Sandbox 接口先行 | ⚠️ 需说明 | ✅ PASS（见追踪表） | `read_tool_result` 仅在内存中/数据库内读取当前会话已授权的 `ToolResultRef`，不执行文件、进程或网络涉外动作；通过会话归属硬隔离 + 显式登记 `ToolSandboxWiringTest.EXEMPTIONS` 保证边界清晰 |
| VIII. 范围收敛 | ✅ PASS | ✅ PASS | 不提前实现多租户、SSO 或自动长期记忆提炼（留归 027）；仅通过接口与 018 权限、034 缓存保留期解耦衔接 |
| IX. 每个 US 可演示 | ✅ PASS | ✅ PASS | US1（Phase 1：大结果预算 + 超限拒发 + 引用隔离）与 US2（Phase 2：摘要续接与失败回退）各自具备独立自动化验收用例 |

### 宪章人工 Review 四项红线核查（Post-Design）

1. **Memory 是否被简化成与 Session 合并**：**否**。核心长期记忆仍由 `MemoryProvider`（`MemoryServiceImpl`）独立加载，属于不可截断的必需段；`SessionSummary` 仅存于 `session_summaries` 表用于单会话上下文窗口压缩，绝不写入 `MEMORY.md`、`memory_entries` 或 027 `memory_candidates`。
2. **Tool 是否被拆成多模块**：**否**。所有内置工具（含 `ToolResultRefTools`）继续保留在唯一的 `sableos-tool` 模块内。
3. **Agent 目录是否被当成 Tool**：**否**。`ContextLoader` 与 `AGENT.md` 加载逻辑保留在 `sableos-core`，且其产出归为不可截断的必需段 `systemPrompt`。
4. **是否启用了 Spring AI 自动 tool 执行**：**否**。工具调度与审计唯一由 `ReActLoop` + `ToolExecutor` 控制。

**Verdict**: **PASS**（Phase 1 设计后复检全部通过；VII 的工具沙箱豁免已在 Complexity Tracking 中说明理由）。

## Project Structure

### Documentation (this feature)

```text
specs/019-context-budget/
├── spec.md                              # 功能规格（已存在，只读）
├── plan.md                              # 本文件（实施计划与两期分阶段交付）
├── research.md                          # Phase 0 设计决策 D-01 ~ D-08
├── data-model.md                        # V9 双轨 DDL、实体关系、状态流转与校验规则
├── quickstart.md                        # TC-019-01 ~ TC-019-04 验收剧本与门禁命令
├── contracts/
│   ├── context-budget-core.md           # com.sableos.core.prompt.* 接口/Record/异常契约
│   └── tool-ref-api.md                  # REST 回查 API、内置工具、片段格式与配置键
└── tasks.md                             # 后续 /speckit-tasks 产出
```

### Source Code (repository root)

> 标注 `[P1]` 为第一期（FR-001 ~ FR-004）交付，标注 `[P2]` 为第二期（FR-005 ~ FR-006）交付。

```text
sableos-core/src/main/java/com/sableos/core/
├── prompt/
│   ├── ContextBudgetPolicy.java         # [P1] 新增：窗口、预留输出、单结果阈值、摘要阈值等不可变策略
│   ├── TokenEstimator.java              # [P1] 新增：文本与工具 schema 估算 + Usage 校准反馈接口
│   ├── CalibratingTokenEstimator.java   # [P1] 新增：默认启发式 + 按模型 EMA 校准实现（无锁线程安全）
│   ├── BudgetBreakdown.java             # [P1] 新增：各段 token 明细、裁剪计数与超限归因
│   ├── BudgetExceededException.java     # [P1] 新增：必需输入超限异常（携 BudgetBreakdown 与可调整来源）
│   ├── HistoryUnit.java                 # [P1] 新增：包级不可分割历史单元（单消息 / 工具调用配对组）
│   ├── ToolResultRefStatus.java         # [P1] 新增：AVAILABLE / FALLBACK_RAW_RECORD / EXPIRED / UNAVAILABLE
│   ├── ToolResultRef.java               # [P1] 新增：超预算工具结果的受控引用与片段元数据
│   ├── ToolResultRefContent.java        # [P1] 新增：分页回查内容与状态视图
│   ├── ToolResultRefStore.java          # [P1] 新增：引用持久化与授权回查端口（依赖倒置）
│   ├── ToolResultRefSnippetFormatter.java # [P1] 新增：受控片段与引用占位符格式化器
│   ├── PromptBuildResult.java           # [P1] 新增：ProviderRequest + BudgetBreakdown + refs + summaryMeta
│   ├── PromptBuilder.java               # [P1/P2] 修改：新增 buildWithBudget，保留既有 build 向后兼容
│   ├── SessionSummaryStatus.java        # [P2] 新增：ACTIVE / SUPERSEDED / INVALIDATED / FAILED
│   ├── SessionSummary.java              # [P2] 新增：绑定 historyVersion 与 coveredUntilIndex 的会话摘要
│   ├── SessionSummaryStore.java         # [P2] 新增：摘要持久化端口（依赖倒置）
│   └── SessionSummarizer.java           # [P2] 新增：摘要生成接口 + 默认 ProviderBackedSessionSummarizer
└── react/
    └── ReActLoop.java                   # [P1/P2] 修改：调用 buildWithBudget、传回 Usage 校准、不吞 BudgetExceededException

sableos-storage/src/main/resources/db/migration/
├── sqlite/
│   └── V9__session_summaries_and_tool_refs.sql      # [P1/P2] 新增：两表建表与索引（SQLite 档）
└── postgresql/
    └── V9__session_summaries_and_tool_refs.sql      # [P1/P2] 新增：两表建表与索引（PostgreSQL 档）

sableos-storage/src/main/java/com/sableos/storage/prompt/
├── ToolResultRefEntity.java             # [P1] 新增：tool_result_refs JPA 实体
├── ToolResultRefRepository.java         # [P1] 新增：Spring Data JPA Repository
├── JpaToolResultRefStore.java           # [P1] 新增：ToolResultRefStore 实现（含原文回退与 034 缓存失效识别）
├── SessionSummaryEntity.java            # [P2] 新增：session_summaries JPA 实体
├── SessionSummaryRepository.java        # [P2] 新增：Spring Data JPA Repository
└── JpaSessionSummaryStore.java          # [P2] 新增：SessionSummaryStore 实现

sableos-tool/src/main/java/com/sableos/tool/builtin/
└── ToolResultRefTools.java              # [P1] 新增：@Tool read_tool_result（锁定当前会话、有界分页）

sableos-tool/src/test/java/com/sableos/tool/sandbox/
└── ToolSandboxWiringTest.java           # [P1] 修改：为 read_tool_result 登记 EXEMPTIONS 与理由

sableos-web/src/main/java/com/sableos/web/
├── GlobalExceptionHandler.java          # [P1] 修改：新增 BudgetExceededException -> 400 映射
└── api/
    ├── ToolRefApiController.java        # [P1] 新增：GET /api/v1/sessions/{sessionId}/tool-refs[/{refId}]
    └── dto/
        ├── ToolResultRefSummaryView.java # [P1] 新增：引用列表摘要 DTO
        └── ToolResultRefDetailView.java  # [P1] 新增：受权回查正文 + 状态 DTO

sableos-boot/src/main/java/com/sableos/boot/
├── prompt/
│   ├── ContextBudgetProperties.java     # [P1/P2] 新增：@ConfigurationProperties("sableos.context")
│   └── ContextBudgetConfiguration.java  # [P1/P2] 新增：装配 TokenEstimator / Stores / Summarizer
├── react/
│   └── ReactConfiguration.java          # [P1/P2] 修改：向 PromptBuilder 与 ReActLoop 注入预算与摘要协作者
└── tool/
    └── ToolConfiguration.java           # [P1] 修改：向 ToolRegistry 注册 ToolResultRefTools

sableos-boot/src/main/resources/
└── application.yaml                     # [P1/P2] 修改：补充 sableos.context.* 默认配置说明与注释
```

### Tests (repository root)

```text
sableos-core/src/test/java/com/sableos/core/prompt/
├── CalibratingTokenEstimatorTest.java   # [P1] 启发式上界、Usage EMA 校准、未知模型保守估算
├── PromptBuilderBudgetTest.java         # [P1] TC-019-01 / TC-019-02：预算分配、配对原子性、等于/超限边界
└── SessionSummarizerTest.java           # [P2] TC-019-04：版本绑定、覆盖边界对齐、失败回退与长期记忆隔离

sableos-storage/src/test/java/com/sableos/storage/prompt/
├── JpaToolResultRefStoreTest.java       # [P1] V9 建表、引用读写、派生缓存失效回退原文、跨会话拒绝
└── JpaSessionSummaryStoreTest.java      # [P2] V9 摘要持久化、重启恢复、historyVersion/digest 校验

sableos-tool/src/test/java/com/sableos/tool/builtin/
└── ToolResultRefToolsTest.java          # [P1] TC-019-03：同会话分页读取、跨会话拒绝、不可用状态提示

sableos-web/src/test/java/com/sableos/web/api/
└── ToolRefApiControllerTest.java        # [P1] TC-019-03：401/403 权限隔离、5 字段信封、BudgetExceeded 400

sableos-boot/src/test/java/com/sableos/boot/prompt/
└── ContextBudgetIntegrationTest.java    # [P1/P2] @Tag("integration")：完整 TC-019-01 ~ TC-019-04 端到端验收
```

**Structure Decision**: 沿用既有 9 模块架构；`sableos-core` 持有全部纯领域逻辑、预算算法与依赖倒置端口，`sableos-storage` 承接 V9 双轨表与 JPA 存储，`sableos-tool` 承接只读受控回查工具，`sableos-web` 提供受 018 鉴权保护的薄门面，`sableos-boot` 负责统一配置与装配。

## Complexity Tracking

| Violation / Trade-off | Why Needed | Simpler Alternative Rejected Because |
| --- | --- | --- |
| `ToolResultRefTools.readToolResult` 列入 `ToolSandboxWiringTest.EXEMPTIONS`（原则 VII） | 该工具只经 `ToolResultRefStore` 读取当前会话已生成的工具结果记录，不执行文件、Shell 或 HTTP 涉外动作，没有可供 `Sandbox.enforce` 校验的涉外路径/域名/命令；其安全边界由会话归属硬锁定（只认 `TraceContext.sessionId()`）+ 018 主体鉴权保证 | 强行套用 `SandboxAction` 需伪造无意义的 ActionType 或把内部 DB 表暴露为文件白名单，反而混淆安全域（与既有 `TodoTools` / `InteractionTools` 豁免同类） |
| V9 一次性建 `tool_result_refs` 与 `session_summaries` 两张表，而非拆成 V9 + V9.5 | 跨特性迁移分配表已将 V9 唯一分配给 `019-context-budget`，V10 已分配给 `020-provider-message-capabilities`；一次性建好两表可保证两期交付不产生迁移号冲突，Phase 1 仅操作 `tool_result_refs`，`session_summaries` 保持空表零副作用 | 拆分版本号会与后续特性 V10–V20 编号冲突 |
| `BudgetExceededException` 在同步 HTTP 端点映射为 `400 Bad Request`，而非新增 `422` | 仓库 `GlobalExceptionHandler` 与 018 基线约定 HTTP 状态码集合固定为 `400/401/403/404/409/500/503/504`；同步入口下必需输入超限属于当前请求超出可接受预算边界，映射到 `400` 并提供可读超限来源说明最一致；在 018 运行协调器内则进入 `RunStatus.FAILED`（`errorCode=CONTEXT_BUDGET_EXCEEDED`） | 引入新 HTTP 状态码 `422` 会打破既有状态码收敛约定与全局异常处理测试 |
