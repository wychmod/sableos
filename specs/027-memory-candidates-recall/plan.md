# Implementation Plan: 自动记忆候选与按需召回

**Branch**: `027-memory-candidates-recall` | **Date**: 2026-12-03 | **Spec**: [spec.md](./spec.md)

**Input**: Feature specification from `/specs/027-memory-candidates-recall/spec.md`

## Summary

在既有三档长期记忆（`MarkdownMemoryStore` / `SqliteMemoryStore` / `Mem0MemoryStore`）与 `save_memory` / `recall_memory` 工具之上，新增「**后台有界提取 → 人工审核与两阶段确认 → 按需召回与时效隔离 → 授权作废**」的完整长期记忆生命周期，同时严格保持**长期记忆与会话（含 019 会话摘要）职责分离**、**核心记忆区永不截断**、**确认前正式写入为零**三大不变量。

核心技术路径：
1. **Per-Agent 显式开启与资格门禁**：部署级总开关 `sableos.memory.extraction.enabled`（默认 `false`）+ `AGENT.md` frontmatter `memory_extraction` 配置段（默认关闭）；在 `RunCoordinator` / `AgentService` 主运行进入终态（仅 `RunStatus.COMPLETED` 且排除 030 `RunMode.PREFLIGHT`）并保存会话**之后**触发有界异步提取，确保提取模型故障或队列饱和永不改写主运行终态。
2. **显式上下文传播与独立审计**：有界虚拟线程执行器通过 018 `RuntimeContextSnapshot` 显式传播并恢复 `TraceContext`、`ProfileContext`、`ToolExecutionContext`、`PrincipalContext`（零 `InheritableThreadLocal`、不新增第二个 `TaskDecorator`），经既有 `ProviderService.chat(...)` 发起独立提取调用（`internalToolExecutionEnabled(false)`），独立落库 `llm_calls` 并回填 `extraction_llm_call_id`。
3. **两阶段提交与 `PENDING_RECONCILIATION` 恢复协议**：候选确认绑定确定性 `correlation_id = sha256(candidateId + ":" + profileName + ":" + targetScope)` 与内容指纹去重；提交前先持久化 `WRITING/SUBMITTING` 意图，提交后若发生回执丢失或进程重启，通过 `MemoryReconciliationProbe` 基于 `correlation_id` 核验后端真实写入证据——确认已写则直接转 `APPROVED`、权威确认未写才安全重试、无法确认则停留在 `PENDING_RECONCILIATION` 严禁盲目追加（直击 `TC-027-05`）。
4. **按需召回、时效过滤与三档后端元信息兼容**：扩展 `LongTermMemoryStore` 与 `MemoryProvider`（均以 `default` 方法保持 100% 向后兼容）；`CORE` 记忆永不截断，已过期核心事实保留原文并显式标注 `[已过期·待复核]` 供授权用户处理；`ARCHIVAL` 过期事实与跨 Agent 事实严禁注入当前任务；Markdown 用 HTML 注释标签、SQLite 用 Flyway `V15` 新列、Mem0 用 `metadata` 载荷承载来源/时效/作废/关联键，完全兼容既有无元信息的旧记录与手工读写工具。
5. **018 鉴权与管理 API**：新增候选审核、对账、手工事实写入与授权作废 REST 端点，全部接入 018 `AccessAuthorizer`（未认证 `401`、越权 `403`），响应固定 5 字段 `ApiResponse` 信封。

## Technical Context

**Language/Version**: JDK 21（`maven.compiler.release=21`）；代码语法严格遵守 PMD 6.55 `targetJdk=17` 约束（允许 Java 17 的 `record` / `sealed` / `instanceof` 模式变量，禁用 Java 18–21 语法如 record patterns 与 pattern switch）。

**Primary Dependencies**: Spring Boot `3.5.16`（EOL 线锁定，本特性不触发 Boot 4 升级）、Spring AI `1.1.8` / Spring AI Alibaba `1.1.2.4-security-fix`（仅半用 Provider 抽象，禁用自动 tool 执行）、Spring Data JPA + Flyway（SQLite JDBC `3.53.4.0` / PostgreSQL `42.7.12`）、SnakeYAML（`sableos-core` 已有，用于解析 `AGENT.md` frontmatter `memory_extraction`）、Spring Web `RestClient`（`Mem0MemoryStore` 已有）。**不引入任何新增第三方依赖**。

**Storage**:
- **Flyway `V15__memory_candidates_and_metadata.sql`**（双轨迁移：`sableos-storage/src/main/resources/db/migration/sqlite/` 与 `postgresql/`）：
  - `ALTER TABLE memory_entries` 追加 7 个可空列（`source_run_id`, `source_session_id`, `category`, `expires_at`, `invalidated_at`, `invalidated_by`, `correlation_id`）及 `correlation_id` 部分唯一索引；
  - 新建 `memory_candidates` 表承载候选事实、来源鉴权快照、审核状态机、两阶段提交阶段与确认记录；
  - `ddl-auto=none`，`SableOsRuntime`（`sableos-cli`）仍为 `@EnableJpaRepositories("com.sableos.storage")` / `@EntityScan("com.sableos.storage")` 唯一所有者。
- **Markdown 后端**：`agents/<name>/MEMORY.md`（无 Agent 上下文回退 `memory/<profile>/MEMORY.md`），单行末尾可选 `<!-- sableos:mem {...} -->` 元信息标签；既有无标签行按无过期、未作废旧记录解析。
- **Mem0 后端**：Platform v3 与 OSS 均保持 `infer=false`，元信息写入 `metadata` 字段；响应 `MemoryItem` 增读 `id` 与 `score` 以支持对账探针与授权作废。

**Testing**: JUnit 5 + AssertJ + Mockito + `MockMvcBuilders.standaloneSetup`（Web 契约测试）+ `@TempDir`（Markdown 真实文件与崩溃恢复测试）+ 真实 SQLite/Flyway JPA 测试（`V1`–`V15` 迁移与部分唯一索引实测）+ `MockRestServiceServer` / 受控 HTTP 夹具（Mem0 写入后断开回执模拟 `TC-027-05`）。跨功能回归覆盖 `MemoryStoreContractTest`、`MemoryToolsTest`、`MemoryServiceImplTest`、`PromptBuilderTest` 与 019 摘要隔离测试。

**Target Platform**: Linux / Windows / macOS 单机（单二进制 fat JAR）。

**Project Type**: Maven 多模块单体（沿用既有 9 个模块，不新增模块）。

**Performance Goals**:
- 主运行零额外同步延迟：候选提取在主运行终态持久化后异步提交，提交动作仅 O(1) 非阻塞入队（毫秒级），队列满时受控丢弃并记指标/日志，绝不反压阻塞主链路。
- 后台提取并发与队列均有硬上限（默认 `maxConcurrency=4`、`queueCapacity=128`），避免突发会话耗尽虚拟线程或 LLM 配额。
- 候选确认与按需召回单次控制在百毫秒级（不含远程 Mem0 网络耗时）。

**Constraints**:
- **`ArchitectureTest` 红线**：`com.sableos.core..` 严禁依赖任何其他 `com.sableos.*` 模块；`sableos-web` 只依赖 `sableos-core`（和既有 `sableos-tool`），不新增对 `sableos-memory` / `sableos-storage` 的 Maven 依赖；模块切片保持无环；禁用 `java.util.logging`。
- **单 `TaskDecorator` 约束**：全容器仅保留 `ObservabilityConfig.traceTaskDecorator()` 一个 `TaskDecorator` bean；后台提取执行器自行使用 `RuntimeContextSnapshot` 显式包装 `Runnable`。
- **虚拟线程锁纪律（JDK 21）**：严禁在 `synchronized` 块内执行 JDBC、LLM HTTP、文件读写或 Mem0 请求；候选并发提交与 Markdown 文件写入一律使用条纹 `ReentrantLock`。
- **上下文传播纪律**：严禁使用 `InheritableThreadLocal` 或依赖 Logback MDC 自动继承；所有跨线程任务通过 018 `RuntimeContextSnapshot` 捕获并在 `try-with-resources` / `finally` 完整恢复原值。
- **Web 信封与日志安全**：所有新增与修改端点严格返回 5 字段 `ApiResponse`（`code` / `message` / `data` / `timestamp` / `traceId`，无 `@JsonInclude(NON_NULL)`）；任何用户可控输入或模型返回进入日志前经 `String.replaceAll("[\r\n]", "_")` 净化并通过 018 `SensitiveDataSanitizer` 脱敏。
- **Spring AI 半用与显式 Provider 映射**：提取调用强制 `internalToolExecutionEnabled(false)` 与空工具列表，Provider 仅从显式配置键解析，不做 classpath 扫描。

**Scale/Scope**: 6 个 REST 管理端点（含 018 鉴权）+ 1 个 Flyway 双轨迁移（`V15`）+ `sableos-core` 记忆候选契约包扩展 + `sableos-memory` 提取器/确认编排/对账探针/按需召回/三档后端兼容升级 + `sableos-storage` JPA 仓储实现 + `sableos-boot` 装配与启动对账钩子。

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-check after Phase 1 design.*

### Phase 0（设计前检查）

| 原则 | 判定 | 依据 |
| --- | --- | --- |
| I. JDK 21 + Boot 3.x 单体 | ✅ | 沿用现有 9 模块与 Boot 3.5.16，不新增模块，不引入非 JDK 21 / 非 PMD-17 兼容语法 |
| II. 自实现 ReAct | ✅ | 不引入 Spring AI Agent 抽象；候选提取为终态后单轮受控 `ProviderService.chat`，不改 `ReActLoop` 控制权 |
| III. Spring AI 只用一半 | ✅ | 提取调用 `availableTools=List.of()` 且 `internalToolExecutionEnabled(false)`；`ToolExecutor` 仍是唯一工具调度口 |
| IV. Provider 显式映射 | ✅ | 提取模型通过 `AGENT.md` `memory_extraction.provider` 或 `sableos.memory.extraction.provider` 显式映射，未指定时回退该 Agent 显式 `profile.provider()` |
| V. Tool 单模块 + Agent 目录归 core | ✅ | 不拆分工具模块；`AGENT.md` 新增 `memory_extraction` 解析仍归 `sableos-core` 的 `AgentLoader`；既有 `MemoryTools` 保持原位 |
| VI. 审计 day one 落库 | ✅ | 候选提取的独立模型调用必经 `ProviderService.chat` 写入 `llm_calls` 审计表；候选状态与确认记录落 `memory_candidates` 表，长期记忆元信息落 `memory_entries` |
| VII. Sandbox 接口先行 | ✅ | 不使用 `SecurityManager`；Markdown 写入路径复用安全 Agent 名校验与 `workspaceRoot` 边界（不越界读写） |
| VIII. 范围收敛 | ✅ | 聚焦运行时长期记忆核心能力与 018 既有权限边界复用；不做多租户、SSO、跨实例分布式事务或向量检索引擎（向量仍归扩展阶段） |
| IX. 每个 US 可演示 | ✅ | US1（候选提取与确认/重试/对账）与 US2（按需召回/有效期/隔离/三档兼容）均映射至 `TC-027-01`–`TC-027-05` 独立自动化验收 |

### Phase 1（设计后复核）

对照宪章「`/speckit.plan` 产出后人工 review 四项必查重点」与跨模块红线逐项复核：
1. **Memory 是否被简化成与 Session 合并？** — ❌ 未合并。`memory_candidates` 与 `memory_entries`（及三档 `LongTermMemoryStore`）独立于 `sessions` 与 019 `session_summaries`；`SessionSummarizer` 绝不写长期记忆，`MemoryExtractor` 绝不写 `session_summaries`。
2. **核心记忆是否被截断或破坏原契约？** — ❌ 未破坏。`CORE` 分区在三档后端与 `PromptBuilder` 019 预算计算中恒计入必需段、永不截断；已过期 `CORE` 事实保留完整原文，仅附加显式 `[已过期·待复核]` 失效标记供获准用户处理。
3. **`sableos-core` 是否保持对 `sableos-memory` / `sableos-storage` / `sableos-web` 零依赖？** — ✅ 已确认。全部共享接口与值对象（`MemoryFactScope`、`MemoryCandidate`、`CandidateStatus`、`MemoryFactMetadata`、`MemoryCandidateStore`、`MemoryExtractor`、`MemoryConfirmationService`、`MemoryReconciliationProbe`、`MemoryProvider` 扩展方法）均定义在 `com.sableos.core.memory.*`，`sableos-memory` / `sableos-storage` / `sableos-web` 均单向依赖 `sableos-core`。
4. **Tool 是否被拆成多模块、Agent 目录是否被当成 Tool、是否启用 Spring AI 自动 tool 执行？** — ✅ 均未违规。`MemoryTools` 保持兼容，不新增工具模块，自动 tool 执行保持关闭。

**Verdict**: PASS（Pre-Design & Post-Design 均全绿）。

## Project Structure

### Documentation (this feature)

```text
specs/027-memory-candidates-recall/
├── spec.md                                   # 功能规格（已冻结，本次不改）
├── plan.md                                   # 本文件：实施计划与架构核查
├── research.md                               # Phase 0 决策记录（D-01..D-08）
├── data-model.md                             # Flyway V15 双轨 DDL、实体与状态机
├── quickstart.md                             # TC-027-01..05 端到端验证与 Maven 命令
└── contracts/
    ├── memory-candidates-core.md             # com.sableos.core.memory.* 与后端扩展契约
    └── memory-admin-api.md                   # REST 管理端点、018 鉴权与配置属性契约
```

### Source Code (repository root)

```text
sableos-core/src/main/java/com/sableos/core/
├── memory/
│   ├── MemoryProvider.java                   # 修改：新增 default memorySection(Profile, MemoryRecallQuery) 与 recallEntries(...)
│   ├── MemoryFactScope.java                  # 新增：core 侧作用域枚举（CORE / ARCHIVAL），解耦 core 与 sableos-memory
│   ├── MemoryCategory.java                   # 新增：候选与事实分类（PREFERENCE / CONVENTION / FACT / CONSTRAINT / OTHER）
│   ├── CandidateStatus.java                  # 新增：PENDING / WRITING / APPROVED / REJECTED / EXPIRED / PENDING_RECONCILIATION
│   ├── CandidateWriteStage.java              # 新增：NONE / PRE_SUBMIT / SUBMITTING / CONFIRMED / FAILED_RETRYABLE / AMBIGUOUS / RECONCILED
│   ├── MemoryExtractionConfig.java           # 新增：AGENT.md frontmatter memory_extraction 值对象（默认 disabled）
│   ├── MemoryFactMetadata.java               # 新增：来源运行/会话、分类、有效期、作废审计与 correlationId 元信息
│   ├── MemoryEntryRecord.java                # 新增：含元信息与过期/作废状态的结构化长期记忆视图
│   ├── MemoryRecallQuery.java                # 新增：按需召回查询对象（taskText / maxArchivalEntries / maxArchivalChars / now）
│   ├── MemoryCandidate.java                  # 新增：候选实体值对象（含来源权限快照与确认记录字段）
│   ├── MemoryCandidateStore.java             # 新增：候选持久化与条件 CAS 状态转换端口（由 sableos-storage 实现）
│   ├── MemoryExtractor.java                  # 新增：终态后有界异步提取端口（由 sableos-memory 实现）
│   ├── MemoryConfirmationService.java        # 新增：候选审核、编辑批准、拒绝、对账与授权事实管理门面（供 Web/Boot 消费）
│   ├── MemoryReconciliationProbe.java        # 新增：按 correlationId 回查后端真实写入证据的探针契约（FOUND/NOT_FOUND/INDETERMINATE）
│   ├── MemoryCorrelationIds.java             # 新增：确定性 SHA-256 correlation_id 与规范化内容指纹算法
│   └── PostRunMemoryExtractionListener.java  # 新增：RunCoordinator/AgentService 终态后回调接口（单向依赖 core）
├── profile/
│   └── Profile.java                          # 修改：新增第 11 字段 MemoryExtractionConfig memoryExtraction（保留 10 参构造兼容）
├── agent/
│   ├── AgentLoader.java                      # 修改：解析并校验 AGENT.md frontmatter memory_extraction 段
│   └── AgentService.java                     # 修改：sessionStore.save(session) 后触发 PostRunMemoryExtractionListener（非 PREFLIGHT 且异常隔离）
└── prompt/
    └── PromptBuilder.java                    # 修改：向 MemoryProvider 传递当前用户任务作为 MemoryRecallQuery（与 019 预算/摘要协同）

sableos-storage/src/main/
├── resources/db/migration/
│   ├── sqlite/
│   │   └── V15__memory_candidates_and_metadata.sql      # 新增：SQLite 扩 memory_entries + 建 memory_candidates
│   └── postgresql/
│       └── V15__memory_candidates_and_metadata.sql      # 新增：PostgreSQL 扩 memory_entries + 建 memory_candidates
└── java/com/sableos/storage/memory/
    ├── MemoryEntryEntity.java                # 修改：映射 V15 新增 7 列（保留原有 4 参构造兼容旧代码）
    ├── MemoryEntryRepository.java            # 修改：新增按时效/作废过滤、correlationId 查重与按 (id, profileName) 授权作废查询
    ├── MemoryCandidateEntity.java            # 新增：memory_candidates JPA 实体
    ├── MemoryCandidateRepository.java        # 新增：按 profile/status/visibility 列表、条件 CAS 更新、启动期 WRITING 扫尾查询
    └── JpaMemoryCandidateStore.java          # 新增：实现 com.sableos.core.memory.MemoryCandidateStore

sableos-memory/src/main/java/com/sableos/memory/
├── LongTermMemoryStore.java                  # 修改：追加带元信息写入、结构化加载、按 correlationId 探针、按 entryId 授权作废的 default 方法
├── MemoryScope.java                          # 修改：增加与 MemoryFactScope 的互转辅助方法（枚举值不变）
├── MemoryService.java                        # 修改：保留既有方法，追加带元信息写入/结构化读取/按需召回 default 方法
├── MemoryServiceImpl.java                    # 修改：实现按需相关性×时效×来源评分、核心过期标记、归档过期排除、Agent 隔离
├── store/
│   ├── MarkdownMemoryStore.java              # 修改：支持 HTML 注释元信息、条纹 ReentrantLock + 原子落盘、correlationId 探针、授权作废、旧行零破坏
│   ├── SqliteMemoryStore.java                # 修改：持久化与读取 V15 元信息列、核心过期标记、归档过期/作废过滤、correlationId 探针、授权作废
│   └── Mem0MemoryStore.java                  # 修改：metadata 携带全量元信息与 correlation_id、读取 item id/score、探针分页截断判 INDETERMINATE、授权作废
├── extraction/
│   ├── MemoryExtractionProperties.java       # 新增：sableos.memory.extraction.* 配置绑定
│   ├── MemoryExtractionExecutor.java         # 新增：有界并发（Semaphore + 有界队列）+ RuntimeContextSnapshot 传播
│   ├── LlmMemoryExtractor.java               # 新增：资格校验、脱敏检查、独立 ProviderService.chat 提取与 JSON 解析落候选
│   └── ExtractionPromptTemplates.java        # 新增：区分持久偏好/项目约定与一次性请求的提示词模板与响应解析器
└── confirmation/
    ├── MemoryConfirmationServiceImpl.java    # 新增：两阶段确认（PENDING→WRITING→APPROVED/PENDING_RECONCILIATION）、去重、安全重试、启动对账与授权作废
    └── StartupMemoryReconciler.java          # 新增：启动期扫描遗留 WRITING/PENDING_RECONCILIATION 并按探针结果安全收敛

sableos-web/src/main/java/com/sableos/web/
├── api/
│   ├── AgentApiController.java               # 修改：既有 GET /{name}/memory 保持兼容（补充核心过期标记渲染）
│   ├── MemoryAdminApiController.java         # 新增：候选列表/批准/拒绝/对账 + 授权事实写入/作废 6 个端点（全量接 018 鉴权）
│   └── dto/
│       ├── MemoryCandidateView.java          # 新增：候选列表与详情响应 DTO
│       ├── ApproveCandidateRequest.java      # 新增：批准请求（显式 scope、可选编辑 content/category/expiresAt）
│       ├── RejectCandidateRequest.java       # 新增：拒绝请求（可选 reason）
│       ├── CreateMemoryEntryRequest.java     # 新增：授权手工写入请求（content/scope/category/expiresAt）
│       └── MemoryEntryView.java              # 新增：结构化记忆条目视图（含来源、时效、expired、invalidated）
└── GlobalExceptionHandler.java               # 修改：确保 018 UnauthenticatedException(401) / ForbiddenException(403) 与候选冲突状态(409) 统一映射 5 字段信封

sableos-boot/src/main/java/com/sableos/boot/
└── MemoryConfiguration.java                  # 修改：装配提取执行器、LlmMemoryExtractor、JpaMemoryCandidateStore、MemoryConfirmationServiceImpl、StartupMemoryReconciler，挂载至 PostRunMemoryExtractionListener（不注册第二个 TaskDecorator）
```

### Test Files (repository root)

```text
sableos-core/src/test/java/com/sableos/core/
├── memory/MemoryCorrelationIdsTest.java      # 确定性 correlation_id 与规范化指纹测试
└── agent/AgentLoaderMemoryExtractionTest.java # AGENT.md memory_extraction frontmatter 解析与默认值校验

sableos-storage/src/test/java/com/sableos/storage/memory/
└── JpaMemoryCandidateStoreTest.java          # V15 迁移实测、条件 CAS、唯一 correlation_id 约束、重启遗留 WRITING 扫描

sableos-memory/src/test/java/com/sableos/memory/
├── extraction/LlmMemoryExtractorTest.java    # TC-027-01：异步提取、门闩隔离主运行终态、PREFLIGHT 排除、独立 llm_calls 审计、Trace/Agent 跨线程传播
├── confirmation/MemoryConfirmationServiceTest.java # TC-027-02 & TC-027-05：拒绝/过期零写入、重复批准幂等、提交前失败重试、提交后失联回执+重启对账（允许/禁止回查）
├── recall/MemoryRecallScoringTest.java       # TC-027-03：相关有效事实召回、过期归档排除、过期核心保留原文并标失效、跨 Agent 隔离、019 摘要互不污染
└── store/ThreeBackendCompatibilityTest.java  # TC-027-04 & TC-027-05：Markdown/SQLite/Mem0 旧格式记录兼容、save_memory/recall_memory 回归、确认来源追踪与授权作废

sableos-web/src/test/java/com/sableos/web/api/
└── MemoryAdminApiControllerTest.java         # 6 个端点 401/403/404/409/200、5 字段 ApiResponse、源会话可见性隔离与越权作废拒绝
```

## Complexity Tracking

| 架构权衡 / 复杂度引入 | 为什么必须这样做 | 被否决的更简单方案及原因 |
| --- | --- | --- |
| 在 `sableos-core` 新增 `MemoryFactScope`，保留 `sableos-memory` 既有 `MemoryScope` | `ArchitectureTest` 硬禁 `sableos-core` 依赖 `sableos-memory`；同时 `sableos-web` 不依赖 `sableos-memory`，必须通过 `sableos-core` 契约消费审核服务；而既有测试（`MemoryStoreContractTest`、`MemoryToolsTest`）直接引用 `com.sableos.memory.MemoryScope` | 直接迁移或删除 `com.sableos.memory.MemoryScope` 会破坏既有包名与回归测试；让 `sableos-web` 直接依赖 `sableos-memory` 会引入不必要的持久化与 Mem0 HTTP 传递依赖 |
| 两阶段本地状态（`WRITING` + `write_stage`）+ `PENDING_RECONCILIATION` + `MemoryReconciliationProbe` | 长期记忆有三种异构后端（本地文件、SQLite、远程 HTTP Mem0），无法依赖单一数据库事务或 XA 保证跨介质提交原子性；远程 Mem0 持久化后断链或本地落盘后进程崩溃均会导致「已写但缺回执」，盲目重试必违背 FR-004 与 `TC-027-05` | 仅靠内存重试或直接把任何异常回滚到 `PENDING` 会在回执丢失场景造成重复追加（直接挂 `TC-027-05`） |
| Markdown 后端使用行尾 HTML 注释 `<!-- sableos:mem {...} -->` 存元信息 | 必须同时满足：不改变 `MEMORY.md` 的 `## 核心记忆` / `## 归档记忆` 分区与可读性、100% 兼容旧格式纯文本行、承载 `id`/`cid`/`run`/`sess`/`exp`/`inv` 以支持对账探针、过期检测与授权作废 | 另建独立 sidecar JSON 文件易与人工编辑的 `MEMORY.md` 漂移失步；改用纯 JSON 文件则破坏既有 `MEMORY.md` 契约与人工可读性 |
