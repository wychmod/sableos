# Implementation Plan: 上下文取舍诊断与摘要覆盖一致性

**Branch**: `wychmod/spec-047` | **Date**: 2026-12-11 | **Spec**: [spec.md](./spec.md)

**Input**: Feature specification from `/specs/047-context-budget-diagnostics/spec.md`

## Summary

两条待办共用一条数据流，但改动面互不重叠，可分两阶段串行推进：

1. **摘要覆盖一致性（US1）**：`ProviderBackedSessionSummarizer` 从「拼文本 + `REQUEST_LIMIT` 字符截断」改为
   「按摘要模型窗口组包 + 按 `HistoryUnit` 取连续前缀」；`SummaryGenerationResult` 增加 `coveredMessageCount`；
   `PromptBuilder.regenerateSummary` 用它算落库边界，不再假定 `targetCoveredUntilIndex`。
2. **上下文取舍诊断（US2 / US3）**：新增 `ContextDiagnostics` / `ContextDecision` / `ContextDiagnosticsStore` /
   `ContextDiagnosticsContext`；`PromptBuilder` 在渲染与历史选择两处按需记录逐条原因；Web 侧新增
   `GET /api/v1/runs/{runId}/context-diagnostics`；默认关闭、不新增迁移。

## Technical Context

**Language/Version**: JDK 21（`maven.compiler.release=21`）。

**Primary Dependencies**: 零新增第三方依赖。

**Storage**: **零新增表、零新增 Flyway 迁移**（最高仍为 V20）。诊断是进程内、有界内存快照；摘要仍落既有
`session_summaries`（`covered_until_index` / `covered_digest` / `history_version` 三重锚定不变）。

**Testing**: JUnit 5 + AssertJ。新增 `ProviderBackedSessionSummarizerTest`（小窗口摘要模型的窗口组包与配对完整性）、
`SummaryCoverageConsistencyTest`（真实 `PromptBuilder` + 真实摘要器，覆盖边界 / 指纹 / 失败回退）、
`ContextDiagnosticsTest`（三情形诊断、默认关闭、存储淘汰）、`ContextDiagnosticsApiTest`（401 / 403 / 404 / 200）。
既有 `PromptBuilderBudgetTest` / `SessionSummarizerTest` / `ContextBudgetIntegrationTest` 全部保持绿。

**Target Platform**: Linux / Windows / macOS 单机与 CI。

**Project Type**: Maven 多模块单体（9 模块，不新增模块）。

**Performance Goals**: 诊断默认关闭时零额外分配；开启时每条取舍只生成一个小 record（no-op 视图）。摘要请求从
「整段拼接 + `substring(0, 200_000)`」改为「按单元前缀累加」，最坏 O(单元数) 估算调用，不复制整段文本。

**Constraints**:

- **接口兼容**：`SessionSummarizer.summarize(...)` 方法签名不变；`SummaryGenerationResult` 只追加一个分量
  （5 参兼容构造不保留——它是 record，所有调用点同步改；调用点共 5 处，均在受控范围内）。
- **跨线程**：`ContextDiagnosticsContext` 是普通 `ThreadLocal`，作用域关闭恢复原值；**不用**
  `InheritableThreadLocal`、不新增 `TaskDecorator`。
- **锁**：`ContextDiagnosticsStore` 的内部列表用 `ReentrantLock`；不得用 `synchronized` 包阻塞调用。
- **Spring 注入**：`RunApiController` 的完整构造器**不得**新增原始 `boolean` 参数（Spring 会尝试为它找 bean 而
  启动失败，实测 `NoSuchBeanDefinitionException: boolean`）；开关状态改由 `ContextDiagnosticsStore.enabled()` 携带。
- **CRLF 净化**保持 `replaceAll("[\r\n]", "_")` 字面形态。
- 不改 `TraceIds` / `ToolResultRefIds` 的 SpotBugs 抑制；不新增第二个 `TaskDecorator`。

**Scale/Scope**: core 侧 1 个接口扩参 + 1 个类改内部实现 + 2 个新 record / 2 个新类型；boot 侧 2 个配置类；
web 侧 1 个 DTO + 1 个端点 + 1 个构造器重载；4 个测试类（2 个新建 + 2 个扩展）。

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-check after Phase 1 design.*

| 原则 | 结论 | 依据 |
| --- | --- | --- |
| I. JDK 21 + Boot 3.x 单体 | ✅ | 无新模块、无新依赖；只用 record / sealed 之外的既有语言特性 |
| II. 自实现 ReAct | ✅ | 不改 `ReActLoop`；摘要仍是 `providerService.chat` 单次调用 |
| III. Spring AI 只用一半 | ✅ | 不触碰 tool 执行路径；摘要请求是纯文本 `ProviderRequest` |
| IV. Provider 显式映射 | ✅ | 摘要专用 provider / model 仍走 `sableos.context.summary.provider/model` 显式配置 |
| V. Tool 单模块 | ✅ | 不动 `sableos-tool` |
| VI. 审计 day one 落库 | ✅ | 摘要调用仍自动落 `llm_calls`；诊断**有意不落库**（spec Clarifications 已写明理由），不削弱审计表 |
| VII. Sandbox 接口先行 | ✅ | 不涉及 |
| VIII. 范围收敛 | ✅ | 只改 `sableos-core/prompt` 与 web 只读端点，属运行时内核的可观测性 |
| IX. 每故事可演示 | ✅ | US1 由 `SummaryCoverageConsistencyTest` 演示；US2 由 `ContextDiagnosticsTest` + Web 端点演示 |

**Gate 结论：PASS**（无偏离，无需要记录的例外）。

## Project Structure

### Documentation (this feature)

```text
specs/047-context-budget-diagnostics/
├── spec.md              # 本 feature 规格
├── plan.md              # 本文件
├── tasks.md             # 任务拆分
└── acceptance-report.md # 验收报告（实现完成后）
```

### Source Code (repository root)

```text
sableos-core/src/main/java/com/sableos/core/prompt/
├── SessionSummarizer.java              # 扩 SummaryGenerationResult 一个分量
├── ProviderBackedSessionSummarizer.java# 按窗口组包 + 连续前缀 + coveredMessageCount
├── PromptBuilder.java                  # 用 coveredMessageCount 落库；按需收集诊断
├── PromptBuildResult.java              # 追加 diagnostics 分量（5 参兼容构造）
├── ContextDiagnostics.java             # 新：诊断与逐条取舍
├── ContextDiagnosticsStore.java        # 新：按 runId 有界暂存
└── ContextDiagnosticsContext.java      # 新：单次组装的诊断开关

sableos-boot/src/main/java/com/sableos/boot/
├── prompt/ContextBudgetProperties.java # diagnostics.{enabled,max-runs,max-turns-per-run}
├── prompt/ContextBudgetConfiguration.java # ContextDiagnosticsStore bean；摘要器注入策略与估算器
└── react/ReactConfiguration.java       # PromptBuilder 注入诊断存储与开关
sableos-boot/src/main/resources/application.yaml

sableos-web/src/main/java/com/sableos/web/api/
├── dto/ContextDiagnosticsView.java     # 新：对外视图（不含原文）
└── RunApiController.java               # GET /api/v1/runs/{runId}/context-diagnostics
```

## Phase 0 — Research（关键决策）

| 编号 | 决策 | 结论与理由 |
| --- | --- | --- |
| D-01 | 摘要覆盖范围由谁决定 | **摘要器**。只有它知道「实际发出去多少字」，`PromptBuilder` 只能猜。用 `coveredMessageCount` 回报，边界夹在允许区间内。 |
| D-02 | 组包粒度 | **`HistoryUnit` 整组**。与 019 `PromptBuilder` 的历史选择同粒度，保证工具配对不被拆散，也让 `coveredMessageCount` 天然落在单元边界。 |
| D-03 | 与 `REQUEST_LIMIT` 的关系 | **删除字符硬截断**。字符上限与 token 预算是两套口径，保留任何一条都会让「截断点」重新成为不一致来源。未知模型由保守默认窗口兜底。 |
| D-04 | 诊断落点 | **进程内 + 只读 API**。方案①（运行事件）要把逐条原因写进 SSE，排障数据不适合流式；方案②复用 018 鉴权与信封，零迁移。 |
| D-05 | 诊断开关位置 | **`ThreadLocal` 作用域 + 配置默认值**。默认关闭，验收 / 排障时显式 `ContextDiagnosticsContext.open()`。`PromptBuilder` 在 `BudgetContext` 构造时快照，避免组装中途开关翻转。 |
| D-06 | 请求定位键 | **`requestSeq`**。`RunContext.turn()` 在 `modelStep` 之后才推进，直接用它定位会错一轮（见 spec Clarifications）。 |
| D-07 | 被摘要覆盖的历史记不记诊断 | **记**。待办明确要求「历史若因预算不足整组跳过**或已被会话摘要覆盖**，记录对应历史单元和原因」——两种原因必须可区分。 |
| D-08 | 诊断不含原文如何保证 | 结构上保证：`ContextDecision` 只有 int / enum / String 标识字段（`toolName` / `toolCallId` / `refId`），没有任何正文分量；测试按标记序列化断言。 |

## Phase 1 — Design

### 数据模型

- `ContextDiagnostics(runId, sessionId, requestSeq, turn, providerName, modelName, modelWindowTokens,
  reservedOutputTokens, availableInputTokens, totalEstimatedInputTokens, summaryCoveredUntilIndex, decisions)`
  - `requestSeq = 0` 表示未入存储（无运行上下文或存储缺席）；存储记录时回填 1..N。
- `ContextDecision(kind, reason, startIndex, endIndex, estimatedTokens, toolName, toolCallId, refId)`
  - `kind ∈ {TOOL_RESULT_REFERENCED, HISTORY_UNIT_SKIPPED}`；
  - `reason ∈ {OVER_BUDGET, BUDGET_INSUFFICIENT, SUMMARY_COVERED}`；
  - 工厂方法 `referenced(...)` / `skipped(unit, tokens, reason)` 收口字段组合。
- `SummaryGenerationResult(success, summaryText, summaryTokens, llmCallId, errorMessage, coveredMessageCount)`

### 接口契约

- `GET /api/v1/runs/{runId}/context-diagnostics` → `ApiResponse<ContextDiagnosticsView>`
  - 401 未认证 / 403 无权 / 404 运行不存在；
  - 200 `{runId, sessionId, enabled, turns:[{requestSeq, turn, providerName, modelName, modelWindowTokens,
    reservedOutputTokens, availableInputTokens, totalEstimatedInputTokens, summaryCoveredUntilIndex,
    decisions:[{kind, reason, startIndex, endIndex, estimatedTokens, toolName, toolCallId, refId}]}]}`；
  - 无诊断时 `turns: []`，不伪造。
  - 轻量装配（`contextDiagnosticsStore == null`）时抛 404「本次部署未启用上下文诊断」。

### 摘要组包算法（伪代码）

```text
callProfile = summary.provider/model 为空 ? profile : 覆盖后的临时 Profile
window      = policy.effectiveWindow(callProfile.provider, callProfile.model)
inputBudget = max(0, window.windowTokens - max(window.reservedOutputTokens, maxSummaryTokens))
fixedTokens = estimate(INSTRUCTION + 已有摘要段) + estimate(输出要求段)
remaining   = inputBudget - fixedTokens
selected = []
for unit in HistoryUnit.slice(messagesToCover):
    if used + estimate(render(unit)) > remaining: break     # 整组装不下即停，不跳过、不拆分
    selected.add(unit)
if selected.isEmpty(): return failure(coveredMessageCount = 0) # 零模型调用
request = fixedHead + render(selected) + fixedTail
return success(coveredMessageCount = sum(unit.messages().size()))
```

`PromptBuilder`：`actualCoveredUntil = clamp(coverStart + coveredMessageCount, coverStart, targetIndex)`；
`coveredMessageCount <= 0` 或 `actualCoveredUntil <= coverStart` → `recordFailure`，返回原段落与旧边界。

### 诊断收集点

| 位置 | 记录什么 |
| --- | --- |
| `renderUnit` 工具结果分支（替换发生时） | `referenced(index, originalTokens, toolName, toolCallId, draftRefId)` |
| `commitUnit`（引用落库后） | 把 `draftRefId` 映射成最终 `refId` |
| `selectRecentHistory` 摘要覆盖区 | 对 `units[0, historyStart)` 各记一条 `skipped(..., SUMMARY_COVERED)` |
| `selectRecentHistory` 装不下 | 对每个 `candidate.tokens() > budget - used` 的单元记 `skipped(..., BUDGET_INSUFFICIENT)` |

`buildDiagnostics` 合并「当前轮 decisions + 历史 decisions」并按 `startIndex/endIndex` 排序。

## Constitution Check（Phase 1 复核）

设计与 Phase 0 结论一致，无新增偏离。特别复核：

- **无 `synchronized` 包阻塞调用**：`ContextDiagnosticsStore.RunDiagnostics` 用 `ReentrantLock`，锁内只做列表增删。
- **无第二个 `TaskDecorator`**、**无 `InheritableThreadLocal`**：诊断开关是普通 `ThreadLocal`。
- **Spring 注入安全**：`RunApiController` 新增的是引用类型参数（`ContextDiagnosticsStore`），不是原始 `boolean`。
- **信封 5 字段不变**：端点走 `ApiResponse.ok(...)`。

## Complexity Tracking

无新增复杂度违背项。新增的 4 个 core 类型都只服务一个明确职责（诊断数据、存储、开关、单条取舍），
没有为「将来可能需要」预留抽象。
