# 功能规格 — 上下文取舍诊断与摘要覆盖一致性

**Feature**: `047-context-budget-diagnostics`

**Created**: 2026-12-11

**Status**: Implemented

**Input**: [阶段一待办 §7.2 的两条合并](../../docs/reports/SableOS-阶段一待办与-PRD-核查.md#72-上下文预算与工具结果分层)——
「记录每次模型请求的上下文取舍原因」与「让会话摘要的覆盖范围与模型实际收到的历史一致」。

## 背景与目标

019 已把上下文组装做成预算驱动：`BudgetBreakdown` 给出 20 个字段的**汇总**（分段 token、`trimmedUnitCount`、
`referencedToolResultCount`），历史按 `HistoryUnit` 整组进退，超预算工具结果换成 `ToolResultRef` 片段。两处缺口：

- **只有汇总，没有逐条原因**：一次请求装了什么、裁了什么、为什么裁，事后无法按 `runId` 与轮次定位。
  超预算被引用替换的工具结果没有留下 `toolCallId` / `refId` 的关联，整组跳过的历史单元也没有编号；
  「已被摘要覆盖」与「预算不足」两种跳过原因在汇总里完全不可区分。（待办原文）
- **摘要覆盖范围与模型实际收到的历史不一致**：`ProviderBackedSessionSummarizer.summarize` 先把「已有摘要 +
  全部待覆盖消息」拼成一段文本，再在 `REQUEST_LIMIT = 200_000` 处**按字符硬截断**。截断点既可能落在半条消息中间，
  也可能落在 `ASSISTANT(toolCalls)` 与其 `TOOL` 结果之间。于是：

  - 模型实际读到的历史，与 `PromptBuilder` 落库的 `covered_until_index`（原目标上界）**不是同一段**；
  - 一段历史可能「既在摘要覆盖区内、又没进摘要」——被硬截断吞掉，用户对话里再也看不到；
  - 工具请求 / 结果配对可能被摘要请求拆散。（待办原文）

本规格交付：

1. **摘要请求按摘要模型窗口组包**：按摘要所用 provider / model 的窗口计算输入预算（固定说明 + 已有摘要 + 输出预留），
   从待覆盖消息里按**完整历史单元**取能容纳的**连续前缀**；返回实际覆盖的消息条数，由 `PromptBuilder` 据它落库
   `covered_until_index` / `covered_digest`。装不下任何完整单元或摘要失败时，覆盖边界**保持原位**。
2. **按需上下文取舍诊断**：新增 `ContextDiagnostics` / `ContextDiagnosticsStore`，按 `runId` + 请求序号记录
   「工具结果被引用替换」「历史单元被整组跳过（预算不足 / 摘要覆盖）」的编号、估算与原因，**不复制**工具原文与
   提示词正文；读入口是 `GET /api/v1/runs/{runId}/context-diagnostics`（复用 018 `AccessAuthorizer`），**不新增迁移**。

## Clarifications

### Session 2026-12-11

- **Q：摘要器拿不到「摘要模型自己的窗口」怎么办？** A：`ProviderBackedSessionSummarizer` 新增带
  `ContextBudgetPolicy` + `TokenEstimator` 的构造器；`ContextBudgetConfiguration` 把容器里已有的两个 bean 注入进去。
  轻量装配（无策略）退回 `ContextBudgetPolicy.defaults()` + `CalibratingTokenEstimator`，**仍按窗口组包、不做字符截断**。
  摘要专用 provider / model 由 `sableos.context.summary.provider/model` 指定，空白时复用当前 Agent 的
  `Profile.provider`——窗口按「实际生效的 callProfile」解析，不是按 Agent 的模型解析。
- **Q：`SessionSummarizer` 接口要不要改签名？** A：**不改方法签名，只扩结果**。`SummaryGenerationResult` 增加
  `coveredMessageCount`（实际送入的待覆盖消息条数）。所有调用点（`PromptBuilder`、两份测试替身）同步。不新增
  并行接口——摘要器是唯一知道「实际送了什么」的一方，由它回报比再加一层回调更直接。
- **Q：`coveredMessageCount` 的边界语义？** A：它是 **`messagesToCover` 的连续前缀长度**（不是绝对下标）。
  `PromptBuilder` 用 `coverStart + coveredMessageCount` 算绝对上界，并夹在 `(coverStart, targetIndex]` 内——
  实现返回越界值也不会把边界推过允许范围。该值恒落在 `HistoryUnit` 边界上（摘要器只按整组累加）。
- **Q：装不下任何完整单元算失败还是成功？** A：**失败**。返回 `success=false` + `coveredMessageCount=0` +
  固定原因「摘要模型窗口装不下任何完整历史单元」，走既有 `recordFailure` 路径，不发新 `ACTIVE`。
  不做「截断后仍强行发送」的降级——那正是本条要修的不一致来源。
- **Q：诊断怎么暴露？** A：**方案②只读 API**，不新增迁移。理由是方案①（追加运行事件）要把逐条原因塞进 SSE 事件流，
  而诊断是「按需拉取」的排障数据、天然不适合流式推送；方案②复用 018 的 `AccessAuthorizer` 与 5 字段信封，
  401 / 403 / 404 口径与 `GET /api/v1/runs/{runId}` 完全一致。
- **Q：诊断存哪里？** A：**进程内、有界、不落库**。`ContextDiagnosticsStore` 按 `runId` 保留最近 `max-runs`（默认 64）次运行、
  每次最多 `max-turns-per-run`（默认 32）条请求诊断，按受理序号淘汰最早运行。落库会引入新表与新迁移，
  而诊断只在运行存活期有意义。
- **Q：默认开销？** A：**默认关闭**。`sableos.context.diagnostics.enabled=false`（默认）时，`PromptBuilder`
  不收集任何逐条原因；`ContextDiagnosticsContext.open()` 只是单次调用上的临时开关（验收 / 排障用），
  作用域关闭时恢复原值（普通 `ThreadLocal`，不用 `InheritableThreadLocal`）。
- **Q：「轮次」还是「请求标识」？** A：**请求序号（`requestSeq`）是权威标识**。`RunContext.turn()` 在 ReAct 循环里
  于模型调用**之后**才推进（`turnContext.turn(iteration)` 在 `modelStep` 之后），直接拿 `turn` 会错一轮。
  诊断记录里同时保留 `turn` 作旁证，但定位用 `requestSeq`（存储层记录时按实际顺序分配，1 起）。
- **Q：诊断如何与「模型实际收到的消息」逐项对照？** A：诊断的 `startIndex` / `endIndex` 是**会话消息下标**
  （`HistoryUnit` 的半开区间），工具项的 `toolCallId` / `refId` 可直接回查原始记录；`totalEstimatedInputTokens`
  与 `summaryCoveredUntilIndex` 与 `BudgetBreakdown` / `SessionSummary` 同源。因此「诊断说跳过了 [3,4)」能直接对着
  `session.messages().subList(3,4)` 与 `request().content()` 验证。

## User Scenarios & Testing

### 用户故事 1 — 摘要覆盖范围就是模型实际读到的那一段（P1）

作为维护者，我要保证「摘要说覆盖了前 N 条」等于「摘要模型真的读到了前 N 条」，否则那 N 条会两头落空。

**优先级依据** 这是数据一致性问题：覆盖边界前移但那段历史既没进摘要也没进历史，就是静默丢消息。

**独立验收** 用小窗口的测试摘要模型捕获实际请求，断言入库边界 / 指纹只对应实际送入的连续前缀。

**验收场景**

1. 给定小窗口摘要模型，当触发摘要时，实际送入待覆盖消息（按标记可数）是一段连续完整单元，返回的
   `coveredMessageCount` 等于该前缀长度。（FR-001、FR-002）
2. 给定分界处有工具请求与结果，当组装摘要请求时，`ASSISTANT(toolCalls)` 与其 `TOOL` 结果同进同出，不被拆散。（FR-003）
3. 给定预算之外的一条关键约定，当摘要完成后，它既不在摘要请求正文里、也不计入覆盖边界，仍属未覆盖历史。（FR-004）
4. 摘要成功后，入库 `covered_until_index` = `coverStart + coveredMessageCount`，`covered_digest` =
   `[0, coveredUntilIndex)` 的 SHA-256；不再假定覆盖到原目标上界。（FR-005）
5. 给定摘要模型窗口装不下一个完整单元，当触发摘要时，零模型调用、覆盖边界保持原位、记 `FAILED`。（FR-006、FR-007）
6. 给定摘要模型抛错 / 返回空内容，当触发摘要时，覆盖边界保持原位，既有 `ACTIVE` 不被改写。（FR-008）

### 用户故事 2 — 按 runId 与请求定位上下文取舍原因（P1）

作为排障的人，我要能查出「这次请求为什么没带上那段历史 / 那条工具结果为什么变成了引用」，且不需要翻提示词正文。

**优先级依据** 与 US1 同批交付：没有逐条原因，US1 的「逐项对照」只能靠测试硬编码，线上无法复核。

**独立验收** 在受限模型窗口下，同一次组装覆盖「工具原文保留 / 工具结果改用引用 / 较早历史整组跳过」三种情形，
逐项对照诊断与模型实际收到的消息。

**验收场景**

1. 给定超预算工具结果被替换为引用，当收集诊断时，记录 `toolCallId` / `refId` / `OVER_BUDGET` / 消息下标 / 估算 token。
   （FR-009、FR-010）
2. 给定较早历史单元装不下，当收集诊断时，记录单元 `[startIndex, endIndex)` / 估算 token / `BUDGET_INSUFFICIENT`。
   （FR-009、FR-011）
3. 给定历史单元已被生效摘要覆盖，当收集诊断时，记录 `SUMMARY_COVERED`（与 `BUDGET_INSUFFICIENT` 可区分）。（FR-011）
4. 给定预算内的小工具结果，当收集诊断时，**不**为它产生诊断（原文保留不是取舍）。（FR-011）
5. 诊断只含编号、估算与原因，序列化后**不含**任何工具原文或提示词正文。（FR-012）
6. 给定运行上下文，当打开诊断并组装后，可按 `runId` 取回快照，`requestSeq` 单调递增。（FR-013）

### 用户故事 3 — 诊断默认零开销、按需读（P2）

作为运维人员，我不希望诊断拖慢正常请求，也不希望它在长跑进程里无界增长。

**优先级依据** 是 US2 的工程约束；不改正确性。

**独立验收** 默认配置下组装多次，断言零诊断、零存储；打开后按运行数上限淘汰。

**验收场景**

1. 给定默认配置，当组装上下文时，`PromptBuildResult.diagnostics()` 为 null、存储无记录。（FR-014）
2. 给定超过 `max-runs` 的运行，当继续记录时，最早受理的运行被淘汰。（FR-015）
3. 给定 `GET /api/v1/runs/{runId}/context-diagnostics`：未认证 401、无权 403、运行不存在 404、无诊断 200 + 空 `turns`。
   （FR-016）

### 边界情形

- **摘要目标上界小于覆盖起点**（`targetIndex <= coverStart`）：不触发摘要（既有 `applyAccepts` 守卫不变）。
- **`messagesToCover` 为空**：沿用既有摘要正文，不调用模型，`coveredMessageCount=0`（不推进边界）。
- **摘要模型返回空白**：按失败处理，`coveredMessageCount=0`。
- **运行已终态后查询诊断**：仍可从有界存储读到（运行未淘汰前）。
- **没有运行上下文（同步 / 单测直接调 `PromptBuilder`）**：诊断的 `runId` 为 null，不写存储，只随
  `PromptBuildResult.diagnostics()` 返回。

## Requirements

### 功能需求

- **FR-001** `ProviderBackedSessionSummarizer` 按**实际生效的摘要 provider / model** 的窗口计算输入预算：
  `输入预算 = 模型窗口 − max(策略预留输出, maxSummaryTokens)`。
- **FR-002** 固定说明（`INSTRUCTION`）、已有摘要段、输出要求段都先计入预算；剩余额度按 `HistoryUnit` 顺序累加，
  取能容纳的**连续前缀**；整组装不下即停（不跳过、不拆分）。
- **FR-003** 摘要请求**不拆散工具配对**：只按 `HistoryUnit` 整组选取，绝不从 `TOOL_PAIR_GROUP` 中间开始或截断。
- **FR-004** 未选中的消息**不**进入摘要请求；其内容仍属未覆盖历史，由 `PromptBuilder` 的历史路径处理。
- **FR-005** `SummaryGenerationResult` 新增 `coveredMessageCount`；`PromptBuilder` 用
  `min(targetIndex, max(coverStart, coverStart + coveredMessageCount))` 作为落库的 `coveredUntilIndex`，
  指纹对 `[0, actualCoveredUntil)` 计算。
- **FR-006** 一个完整单元都装不下时：返回 `success=false`、`coveredMessageCount=0`、固定原因；**零模型调用**。
- **FR-007** 摘要失败（含 FR-006）时走既有 `recordFailure`，**不**发新 `ACTIVE`，既有 `ACTIVE` 不被改写。
- **FR-008** 摘要模型抛错 / 返回空白时同样 `success=false`、`coveredMessageCount=0`。
- **FR-009** 新增 `ContextDiagnostics`（按 `runId` + `requestSeq` 定位）+ `ContextDecision`（
  `TOOL_RESULT_REFERENCED` / `HISTORY_UNIT_SKIPPED` × `OVER_BUDGET` / `BUDGET_INSUFFICIENT` / `SUMMARY_COVERED`）。
- **FR-010** 被引用替换的工具结果记录消息下标、估算 token、`toolName`、`toolCallId`、最终 `refId`（复用已有行时对齐）。
- **FR-011** 整组跳过的历史单元记录 `[startIndex, endIndex)`、估算 token 与原因；预算内的工具结果**不**产生诊断。
- **FR-012** 诊断记录**只**含编号、估算与原因，**不含**工具原文、提示词正文或会话内容。
- **FR-013** `ContextDiagnosticsStore` 按 `runId` 暂存，`requestSeq` 按受理顺序自 1 递增；`record` 返回带序号的副本，
  `PromptBuildResult.diagnostics()` 与存储内容一致。
- **FR-014** 默认零开销：`sableos.context.diagnostics.enabled=false` 且未打开 `ContextDiagnosticsContext` 时，
  不收集、不存储。
- **FR-015** 存储有界：默认 64 个运行 × 32 条请求；超限淘汰最早受理的运行。内部用 `ReentrantLock`（不用
  `synchronized` 包阻塞调用）。
- **FR-016** 新增 `GET /api/v1/runs/{runId}/context-diagnostics`：先认证 → `requireRunAccess(READ)` → 读存储；
  401 / 403 / 404 与状态端点同口径；响应 5 字段信封；无诊断时 200 + 空 `turns`。
- **FR-017** 诊断配置 `sableos.context.diagnostics.{enabled,max-runs,max-turns-per-run}` 写入 `application.yaml`；
  `max-runs` / `max-turns-per-run` 非正在启动期快速失败。
- **FR-018** 不新增 Flyway 迁移（最高仍为 V20），不改 `sessions.messages_json` / `tool_invocations.result_json` 契约，
  不破坏 019 的三重锚定。

### 关键实体

- **`SummaryGenerationResult.coveredMessageCount`**：本次实际送入摘要请求的待覆盖消息条数（落在完整单元边界上）。
- **`ContextDiagnostics`**：一次模型请求的取舍诊断（`runId` / `sessionId` / `requestSeq` / `turn` / 窗口与预算 /
  `summaryCoveredUntilIndex` / `decisions`）。
- **`ContextDecision`**：一条取舍（`kind` / `reason` / `startIndex` / `endIndex` / `estimatedTokens` /
  `toolName` / `toolCallId` / `refId`）。
- **`ContextDiagnosticsStore`**：进程内按 `runId` 暂存、有界淘汰；`enabled()` 镜像配置开关供读端点回报。
- **`ContextDiagnosticsContext`**：单次组装上的诊断开关（普通 `ThreadLocal`，作用域关闭恢复原值）。

## Success Criteria

- **SC-001** 小窗口摘要模型用例断言：摘要请求不拆散工具配对、入库边界 / 指纹只对应实际送入前缀、预算外约定未被覆盖。
- **SC-002** 摘要失败 / 装不下任何单元时覆盖边界不动、`FAILED` 落库、既有 `ACTIVE` 不变。
- **SC-003** 同一次组装覆盖「原文保留 / 改用引用 / 整组跳过」三情形，诊断与请求内容逐项对照，且 `refId` 可回查原文。
- **SC-004** 诊断序列化后不含任何原文标记；默认关闭时零诊断。
- **SC-005** Web 端点 401 / 403 / 404 / 200 四态各有用例，响应里不含原文。
- **SC-006** `mvn -q -B verify -Dowasp.skip=true` 全绿，Surefire ≥ 基线 1683、Failsafe 8；无新增依赖、无新增迁移。

## Assumptions

- 摘要请求仍是「单段文本」（不走结构化消息），配对完整性通过 `HistoryUnit` 的组边界保证，而不是靠 role 字段。
- 摘要模型的窗口通过 `sableos.context.models.<model>` 显式声明；未声明时按 `default-window-tokens` 保守估算——
  **这仍是窗口组包，不是字符截断**，未知模型只是更早停下。
- 诊断的 `estimatedTokens` 与 `BudgetBreakdown` 用同一 `TokenEstimator`（含安全倍率和校准），因此可以直接对照。
- 诊断是进程内数据：进程重启后自然丢失，不承诺跨重启查询。
- `requestSeq` 在同一运行内单调递增；`turn` 保留作旁证，但**不**单独作为定位键（ReAct 循环里它晚一轮才推进）。

## 范围之外

- **`SUMMARY_COVERED` 的语义在 049 收窄**：只有当摘要段**真的注入**本轮上下文时，覆盖区单元才记
  `SUMMARY_COVERED`；摘要段装不下预算时改用新增的 `SUMMARY_NOT_INJECTED`（并让覆盖区回退到历史路径）。
  见 [049 P-1](../049-review-followups/spec.md)。
- 不把诊断写入数据库或运行事件流（方案①被否决，见 Clarifications）。
- 不改 `BudgetBreakdown` 的字段（汇总保持原样，诊断是并列的逐条视图）。
- 不改 `HistoryUnit.slice` 的分组规则，也不改 019 的「必需段永不裁剪 + 超限零调用」语义。
- 不为摘要引入多轮对话或工具调用能力（摘要仍是单次 `providerService.chat`）。
- 不改 `TraceIds` / `ToolResultRefIds` 的生成方式与其 SpotBugs 抑制。
