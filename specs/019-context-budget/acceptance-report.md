# 验收报告：019 长对话与大结果管理

**路线图**：02 · 019 长对话与大结果管理  
**规格**：`specs/019-context-budget/`  
**分支**：`019-context-budget`  
**日期**：2026-12-03  
**环境**：OpenJDK 21.0.3（Java HotSpot 21.0.3+7-LTS-152），Apache Maven 3.9.8，Windows 10 Pro  
**提交**：见本文件末尾「提交」一节（验收材料与实现在同一 PR）。

## H0 开工与依赖

017 显式新建会话（PR #19）与 018 流式输出（PR #27，`ddec2cc`）已在 main 落地。本项没有重做 017 / 018。

交付按规格拆两期，共用同一条迁移：

- **Phase 1**（FR-001 ~ FR-004）：`ContextBudgetPolicy` 驱动的预算分配、`HistoryUnit` 工具配对、超预算工具结果受控片段 + `ToolResultRef`、必需段超限零调用失败、`read_tool_result` 内置工具与 Web 回查端点。
- **Phase 2**（FR-005、FR-006）：版本化会话摘要（`covered_until_index` + `covered_digest` + `history_version` 锚定）、重启续接、失败回退不改原文、长期记忆零写入。

Flyway 只追加 SQLite 与 PostgreSQL 的 `V9__session_summaries_and_tool_refs.sql`（`tool_result_refs`、`session_summaries` 两张表及各自唯一约束 / 索引）。没有新 Maven 模块，没有新第三方依赖。

## H1 设计保真

对照 `spec.md`、`plan.md`、`data-model.md`、`research.md`、`quickstart.md` 和 `contracts/` 实现。已知偏差：

- 计划中「`PromptBuilder` 新增完整构造器」按计划落地为 9 参构造器（`ContextLoader`、`ToolCatalog`、`MemoryProvider`、`ZoneId`、策略、估算器、引用存储、摘要存储、摘要器），后五个协作者允许为 null，既有 3 参 / 4 参构造器与 `build(Session, Profile)` 原样保留，17 节起的固定条数截断路径零改动。
- TC-019-01 的「核心记忆固定标记」在集成剧本里用 Agent system prompt 标记（`CORE_MEM_019` 位于 profile 指令段，作为必需段断言），没有另造 `MEMORY.md` 夹具；核心记忆段本身在 `PromptBuilderBudgetTest` 的单测夹具中覆盖。
- TC-019-02 的样本 1（`M + R == W` 精确等于上限）在单测 `PromptBuilderBudgetTest#mandatoryInputBoundary_exactPassesAndOverflowFailsFast` 中以扫描最小放行窗口（≥256）的方式构造，避免与估算器启发式系数绑定；集成测试 `tc019_02` 覆盖超限侧（512 窗口 + 256 预留）与 018 运行终态。
- 摘要生成的 provider 复用路径：`ProviderBackedSessionSummarizer` 默认使用本次运行的 Agent provider；`sableos.context.summary.provider/model` 同时非空时改走显式 profile（启动期校验「同时留空或同时非空」）。
- 修复 PMD / SpotBugs 门禁时做了三处纯结构调整（行为不变）：`ContextBudgetPolicy` 校验字面量提为常量并把 `MAX_OUTPUT_RESERVE_RATIO_LIMIT` 公开给 boot 配置复用；`PromptBuilder.buildWithBudget` / `applySummary` 拆为 `BudgetContext` + 命名私有方法以过 80 行上限；`BudgetBreakdown` 实现 `Serializable`、`JpaSessionSummaryStore.markInvalidated` 改为非 lambda 分支以让定点 `CRLF_INJECTION_LOGS` 抑制生效。

## H2 跨功能回归

`mvn -B -o clean verify` 全绿（默认排除 `@Tag("integration")`，本地按仓库约定跳过 OWASP）。模块实跑数：

| 模块 | Tests run | Failures | Errors | Skipped |
| --- | --- | --- | --- | --- |
| sableos-core | 228 | 0 | 0 | 0 |
| sableos-provider | 30 | 0 | 0 | 0 |
| sableos-tool | 175 | 0 | 0 | 0 |
| sableos-storage | 77 | 0 | 0 | 0 |
| sableos-memory | 35 | 0 | 0 | 0 |
| sableos-channel-cli | 2 | 0 | 0 | 0 |
| sableos-web | 127 | 0 | 0 | 0 |
| sableos-cli | 10 | 0 | 0 | 0 |
| sableos-boot | 57 | 0 | 0 | 0 |

合计 741。其中重点回归：017 的 `ExplicitNewSessionHttpTest`（7）、018 的 `WebSmokeIT`（7）、`ArchitectureTest`（4，core 依赖红线）、`ReactAssemblyTest`（5）、`GlobalExceptionHandlerTest`（含新增 `/throw/budget` → 400 用例）、`ToolSandboxWiringTest`（工具方法数下限同步到 12，`readToolResult` 登记豁免理由）。

必验 integration：

```bash
mvn -B -o test -pl sableos-boot -DexcludedGroups= -Dgroups=integration -Dtest=ContextBudgetIntegrationTest
```

实跑 `Tests run: 4, Failures: 0, Errors: 0, Skipped: 0`，四个用例对应 TC-019-01 ~ TC-019-04。

## H3 依赖核实

没有新增依赖。预算、估算、引用与摘要全部落在既有模块：core 只新增纯 Java 契约（`ConcurrentHashMap` + `ThreadLocalRandom`，无第三方库），storage 复用既有 Spring Data JPA / Flyway，tool / web / boot 只做接线。

## H4 全局不变量

- core 不依赖其他 `com.sableos.*` 模块。`ArchitectureTest` 在 `mvn verify` 中通过；`read_tool_result` 在 `sableos-tool`，Web 端点只经 core 契约访问引用存储。
- 工具仍只由 `ReActLoop` + `ToolExecutor` 执行；`read_tool_result` 会话硬锁定自 `TraceContext` 的会话标识，跨会话一律拒绝且不泄露存在性。
- trace / run id 不用 `UUID.randomUUID()`；引用 id 用 `ToolResultRefIds` 的 `ThreadLocalRandom`，并保留带理由的 `PREDICTABLE_RANDOM` 定点抑制。
- 跨线程仍只用 `RuntimeContextSnapshot`，没有第二个 `TaskDecorator`。
- **原始记录权限与审计保持**：受控片段只替换发往模型的文本；`session.messages()`、`sessions.messages_json`、`tool_invocations.result_json` 始终是完整原文（集成 `tc019_01` / `tc019_03` 断言替换前后会话消息条数与具体内容不变）。
- **核心记忆不截断**：核心记忆属必需段，超限时整轮失败而不是裁剪（`promptBuilder` 必需段预检）。
- **摘要不写长期记忆**：`ProviderBackedSessionSummarizer` 只走 `ProviderService.chat`，不调用任何记忆写入路径。
- 日志 CRLF 净化保持 `replaceAll("[\r\n]", "_")`；`JpaSessionSummaryStore` 的 `markInvalidated` 日志带定点抑制，理由写进注解。
- 引用回查端点鉴权顺序固定：未认证 401 → 会话不存在 404 → 无权 403 → 跨会话 `(sessionId, refId)` 联合查询 404；响应统一 5 字段信封。

## H5 实现质量

`mvn -B -o clean verify`：BUILD SUCCESS，九个模块全绿。Spotless（google-java-format）、Alibaba P3C PMD、Checkstyle google_checks、SpotBugs + FindSecBugs 全部通过。OWASP Dependency-Check 按仓库约定本地跳过，以同一提交的 CI 独立 job 为准。

本轮门禁修复记录（均为结构性问题，不改行为）：

| 关卡 | 问题 | 处理 |
| --- | --- | --- |
| PMD | `ContextBudgetPolicy` 校验字面量 6 处魔法值；`PromptBuilder.buildWithBudget` / `applySummary` 超过 80 行 | 提为命名常量；拆出 `BudgetContext`、`MandatorySections`、`TurnRender`、`HistorySelection`、`ActiveSummary`、`SummarySection` 与对应私有方法 |
| SpotBugs | `BudgetExceededException` 携带不可序列化字段（SE_BAD_FIELD） | `BudgetBreakdown` 实现 `Serializable` 并加 `@Serial serialVersionUID` |
| SpotBugs | `JpaSessionSummaryStore.markInvalidated` 的 CRLF 误报落在 lambda 合成方法，类级抑制不生效 | 改为普通 `if` 分支 + 方法级定点 `CRLF_INJECTION_LOGS` 抑制（理由注明 `sanitize` 已去 CR/LF） |
| SpotBugs | `ContextBudgetProperties` 返回可变 `Map`（EI_EXPOSE_REP）、嵌套 record 装箱解箱 | 构造器折成 `Collections.unmodifiableMap` + 类级定点抑制；嵌套默认值改为分支赋值 |
| SpotBugs | `ToolRefApiController` 的 `SPRING_ENDPOINT` | 并入既有 `@SuppressFBWarnings` 注解并写明鉴权口径 |

## H6 用例证据

| 用例 | 证据 | 适用说明 |
| --- | --- | --- |
| TC-019-01 | 单测 `PromptBuilderBudgetTest#longWebPages_preserveToolPairsAndStayWithinWindow`、`#earlierHistory_keepsWholeUnitsOnly`、`#repeatedBuild_isDeterministic`；集成 `ContextBudgetIntegrationTest#tc019_01_longWebPagesAndToolPairing`：两份约 1.3 万字符长网页，`breakdown.totalWithReservedOutput() <= modelWindowTokens()`，上下文含系统指令、当前任务 `把两份长网页汇总成日报`、完整 `(请求调用工具: web_fetch, web_fetch)` 配对与「大工具结果已按上下文预算压缩」提示，不含 `PAGE_A_MID_SECRET` / `PAGE_B_MID_SECRET`；两条引用经 `readContent` 回查内容含 `MID_SECRET`、`totalChars == originalChars`、`contentSha256` 为 64 位十六进制；`session.messages()` 条数与原文不变。 | 用捕获型 Mock 与真实 `PromptBuilder` / JPA 存储，不连真实模型。 |
| TC-019-02 | 单测 `PromptBuilderBudgetTest#mandatoryInputBoundary_exactPassesAndOverflowFailsFast`：最小放行窗口扫描得到「等于上限可发送」样本，超限样本调用计数为 0；`CalibratingTokenEstimatorTest#missingUsageDoesNotPoisonCalibration`、`#unknownModelGetsExtraMultiplier`：缺失真实用量不污染校准、未知模型额外保守倍率；`GlobalExceptionHandlerTest`：`BudgetExceededException` → HTTP 400 五字段信封；集成 `tc019_02_mandatoryInputExceededAndRunTerminal`：同步路径抛 `BudgetExceededException`（消息含「上下文预算不足」「可调整来源」），计数 Provider 调用 0，018 运行终态 `FAILED` / `terminalReason = CONTEXT_BUDGET_EXCEEDED`。 | 集成样本用 512 / 256 的小窗口构造超限侧；精确等上限在单测覆盖。 |
| TC-019-03 | 内置工具 `ToolResultRefToolsTest`：同会话分页读取、页眉 `[refId=… offset=… returned=…/… hasMore=… status=…]`、跨会话拒绝、缺会话上下文拒绝且零读取、`EXPIRED` 显式提示、「`maxChars` 钳到 16000、负偏移按 0」；Web `ToolRefApiControllerTest`：401 不查引用表、跨会话 403 零内容泄露、属主 200 五字段信封、借会话 B 探测 404、分页越界 400、会话不存在 404；存储 `JpaToolResultRefStoreTest`：V9 建表、幂等登记、跨会话拒绝、缓存失效回退原文、双源缺失返回结构化状态；集成 `tc019_03_refIsolationRawHistoryAndCacheExpiryFallback`：属主完整回查、`find`/`readContent` 跨会话为空、JDBC 模拟缓存失效后回退（`FALLBACK_RAW_RECORD`）内容与原文一致、会话历史仍是完整原文。 | Web 端点为 `MockMvcBuilders.standaloneSetup`，鉴权用容器同一 `DefaultAccessAuthorizer`。 |
| TC-019-04 | 单测 `SessionSummarizerTest#summaryLifecycleVersionBindingAndFailureFallback`、`#summaryFailure_fallsBackWithoutTouchingOriginal`、`#invalidSummary_isInvalidatedAndNotUsed`；存储 `JpaSessionSummaryStoreTest`：落库与重启恢复（含 `runId` 随摘要持久化）、`saveActive` 置旧摘要 `SUPERSEDED` 且单 `ACTIVE`、`recordFailure` 不动 `ACTIVE`（`FAILED` 记录同样带 `runId`）、`markInvalidated` 移除 `ACTIVE`；集成 `tc019_04_summaryRestartContinuationAndFailureFallback`：首次组装后 `findLatestActive` 为 `ACTIVE` 且摘要含 `DECISION_ALPHA_2026`、`HistoryUnit.digest(messages, coveredUntilIndex) == coveredDigest`；重建 `PromptBuilder`（模拟重启）后上下文同时含 `RECENT_TASK_BETA` 与 `DECISION_ALPHA_2026`；失败摘要落 `FAILED` 记录而原 `ACTIVE` 仍在；`session.messages()` 原文未改写。 | 集成剧本以「重建 PromptBuilder + 同库存储」模拟重启（等价于重建 Spring 上下文对摘要层的影响）；`llm_calls` 关联由 `ProviderBackedSessionSummarizer` 走 `ProviderService.chat` + `RunContext` 保证（既有 `LlmCallAuditor` 自动写 `session_id`/`trace_id`/`run_id`），`session_summaries.run_id` 由 `JpaSessionSummaryStoreTest` 断言持久化。 |

## 复核修复（2026-12-03 第二轮）

独立复核在本 PR 内报出 5 个 Minor 与 4 个 Major，逐条核实全部成立，已修复并补回归：

| 编号 | 缺陷 | 修复 | 回归用例 |
| --- | --- | --- | --- |
| Minor 5 | 工具结果略超额度时固定取 400/200 字符，原文短于固定引用头时片段反而更长 | `ToolResultRefSnippetFormatter.format` 保证片段长度恒不超原文：按 `min(阈值, 原文)` 取值，不短于原文则逐半收缩，最终退化为 `compact()`；`renderUnit` 仅在片段确实更省时才替换并登记 | `PromptBuilderBudgetTest#snippetNeverLongerThanOriginal` |
| Minor 6 | 越限文案固定说「必需输入 + 预留超过窗口」，渲染越限时数字对不上 | `BudgetBreakdown.describeOverflow` 按真实构成输出：必需段超限说「必需输入 + 预留」；渲染越限说「总输入（必需 + 摘要 + 历史）+ 预留」；超出量恒为「实际总占用 − 窗口」 | `PromptBuilderBudgetTest#overflowMessage_reportsActualComposition` |
| Minor 7 | 入库片段里的 ref_id 与行内引用不一致（存储层另生成一个） | `CreateToolResultRefCommand` 增加可选 `refId` 并保留旧 10 参构造；`JpaToolResultRefStore` 原样复用调用方 refId | `JpaToolResultRefStoreTest#getOrCreate_reusesCallerRefId` |
| Minor 8 | 装不下 / 被裁掉的历史单元仍登记引用并计数 | 渲染与提交拆分：`renderUnit` 只产待提交草案，`commitUnit` 仅在单元确定入选后落库；被裁单元不登记、不计入 `referencedToolResultCount` | `PromptBuilderBudgetTest#trimmedHistoryLeavesNoOrphanRefs` |
| Minor 9 | 历史选择注释写「整组跳过」，代码 `break` 丢弃更早还能装下的内容 | 改为 `continue`：装不下的单元整组跳过，继续尝试更早单元 | `PromptBuilderBudgetTest#selectHistory_skipsUnfitUnitAndKeepsEarlierOne` |
| Major 1 | 摘要失败/装不下时覆盖边界照旧推进，`(旧边界, 新边界)` 的消息既没进摘要也没进历史 | 边界推进与「生成成功 + 落库成功 + 本轮确实注入」绑定：`SummaryRegeneration` 新增 `injected`，失败/回退分支一律保持旧边界返回旧摘要 | `SessionSummarizerTest#summaryFailure_doesNotAdvanceCoverageBoundary` |
| Major 2 | `summary.enabled=false` 只拦再生成，仍注入既有 ACTIVE 摘要 | `applySummary` 入口先判 `summaryEnabled`，为 false 时不注入、不生成，直接走纯历史裁剪 | `SessionSummarizerTest#summaryDisabled_doesNotInjectActiveSummary` |
| Major 3 | 当前轮每个工具单元都拿完整 flexible 预算，多个大结果相加越限并直接失败 | 维护 `remaining` 并按实际占用累计扣减；工具结果按收缩阶梯逐级压缩（默认节选 → 逐半收缩 → 紧凑引用头），仍不省才保留原文 | `PromptBuilderBudgetTest#currentTurnToolResults_shareRemainingBudget` |
| Major 4 | 校准分母只算正文，`promptTokens` 含工具 schema，工具多时 factor 被系统性抬高 | `TokenEstimator` 新增 `estimateRawPromptTokens(text, tools)`，`CalibratingTokenEstimator` 计入工具 schema，与分子同口径；`buildWithBudget` 改用它 | `PromptBuilderBudgetTest#calibrationDenominator_includesToolSchemas` |

复核后 `mvn -B clean verify` 与 `ContextBudgetIntegrationTest`（4/4）均全绿。

## 条件与后续

- 首版单实例。内存中的 EMA 校准随进程重启重置，属可接受的有意取舍（重启后回到保守启发式）。
- 摘要同步生成（每轮至多一次），没有后台任务；生成失败只记录 `FAILED` 并沿用旧 `ACTIVE` 或有界裁剪。
- 020 接通统一模型能力注册表后，需回归预算、工具配对与旧会话续接。
- 034 接入派生缓存清理时，`markCacheExpiredByArtifactId` 与回退语义（`AVAILABLE → FALLBACK_RAW_RECORD → EXPIRED/UNAVAILABLE`）已就位，届时按 034 规格复验。
- 本地没有跑 OWASP；CI 的 dependency-check job 仍是依赖 CVE 门禁。

## 提交

实现、测试、文档与本报告在同一 PR（分支 `019-context-budget`），提交哈希以 PR 页面为准。
