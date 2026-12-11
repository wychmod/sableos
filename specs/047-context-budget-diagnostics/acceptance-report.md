# 验收报告 — 上下文取舍诊断与摘要覆盖一致性（047）

**Feature**: `047-context-budget-diagnostics` · **Flyway**: **无新增迁移**（最高仍为 V20） · **验收日期**: 2026-12-11

**分支**: `wychmod/spec-047`（worktree `spec-047`）

## 1. 交付范围

| 层 | 交付物 |
| --- | --- |
| core / 摘要 | `SessionSummarizer.SummaryGenerationResult` 增加 `coveredMessageCount`；`ProviderBackedSessionSummarizer` 改为按**摘要所用 provider / model 的窗口**组包——`输入预算 = 窗口 − max(保留输出, maxSummaryTokens)`，固定说明 / 已有摘要 / 输出要求先扣，剩余额度按 `HistoryUnit` 取**连续完整单元前缀**；删除 `REQUEST_LIMIT = 200_000` 字符硬截断；装不下任何完整单元时零模型调用、返回失败 |
| core / 边界 | `PromptBuilder.regenerateSummary` 用 `clamp(coverStart + coveredMessageCount, coverStart, targetIndex)` 落库 `covered_until_index`，`covered_digest` 只对该真实区间计算；失败 / 零覆盖统一走 `recordSummaryFailure` |
| core / 诊断 | 新增 `ContextDiagnostics` / `ContextDecision` / `ContextDiagnosticsStore` / `ContextDiagnosticsContext`；`PromptBuildResult` 追加 `diagnostics`；`PromptBuilder` 在「工具结果真被引用替换」与「历史单元整组跳过」两处按需记录，原因区分 `OVER_BUDGET` / `BUDGET_INSUFFICIENT` / `SUMMARY_COVERED` |
| boot | `sableos.context.diagnostics.{enabled,max-runs,max-turns-per-run}`（默认 false / 64 / 32）；`ContextDiagnosticsStore` bean；摘要器注入策略与估算器；`PromptBuilder` 注入诊断存储与开关 |
| web | `GET /api/v1/runs/{runId}/context-diagnostics` + `ContextDiagnosticsView`；鉴权复用 018 `AccessAuthorizer`，401 / 403 / 404 与状态端点同口径，5 字段信封不变 |
| 配置 | `application.yaml` 的 `sableos.context.diagnostics.*` 与「进程内、有界、不落库」说明 |

未新增 Maven 模块、未新增第三方依赖、未新增 Flyway 迁移；`ArchitectureTest` 4/4 通过（未新增任何模块依赖边）。

## 2. 关键设计口径

### 2.1 为什么覆盖范围必须由摘要器回报

019 的写法是「先把已有摘要 + 全部待覆盖消息拼成一段文本，再 `substring(0, 200_000)`」。字符截断点有两个问题：

1. **跨口径**：200 000 字符与每个模型的 token 窗口毫无关系——小窗口模型的请求照样会被组装成 200 K 字符；
2. **跨单元**：截断点可能落在半条消息中间，或落在 `ASSISTANT(toolCalls)` 与其 `TOOL` 结果之间。

于是 `PromptBuilder` 按 `targetCoveredUntilIndex` 落库的边界，与模型实际读到的历史不是同一段。现在改为**摘要器自己
按窗口选取连续前缀**，并把实际送入的消息条数回报给 `PromptBuilder`：

```text
inputBudget = max(0, window − max(window.reservedOutput, maxSummaryTokens))
remaining   = inputBudget − estimate(固定说明 + 已有摘要 + 输出要求)
for unit in HistoryUnit.slice(messagesToCover):
    if used + estimate(render(unit)) > remaining: break     # 整组装不下即停
    selected.add(unit)
```

`coveredMessageCount` 是 `messagesToCover` 的**连续前缀长度**，天然落在 `HistoryUnit` 边界上；`PromptBuilder` 再把它夹进
`(coverStart, targetIndex]`，实现返回越界值也推不过允许范围。

### 2.2 为什么删除字符截断而不是调大它

只要存在「字符上限」这条独立口径，它与 token 预算之间就必然有不一致窗口；调大只是把概率变小。未知模型由
`default-window-tokens` + 保守倍率兜底——那是**窗口组包**，不是字符截断，且答案仍是「装不下就不推进」。

### 2.3 为什么诊断走只读 API 而不是运行事件

待办给了二选一，本规格选方案②：

| 方案 | 结论 | 理由 |
| --- | --- | --- |
| ① 追加运行事件（`RECOVERY_STAGE` 或新事件） | 否决 | 诊断是**按需拉取**的排障数据，天然不适合 SSE 流式推送；逐条原因还会挤占高频事件通道 |
| ② 只读 API `GET /api/v1/runs/{runId}/context-diagnostics` | **采纳** | 复用 018 `AccessAuthorizer` 与 5 字段信封，401 / 403 / 404 口径与 `GET /api/v1/runs/{runId}` 完全一致；**零迁移** |

诊断存**进程内、有界、不落库**：按 `runId` 保留最近 64 次运行 × 32 条请求，超限淘汰最早受理。落库会引入新表与新迁移，
而诊断只在运行存活期有意义。

### 2.4 请求标识为什么是 `requestSeq` 而不是 `turn`

ReAct 循环里 `RunContext.turn(iteration)` 是在 `modelStep` **之后**才调的（`ReActLoop` 先组装并请求模型，再更新 turn）。
直接用 `turn()` 定位会**错一轮**。诊断在 `ContextDiagnosticsStore.record` 时按实际受理顺序分配 `requestSeq`（1 起），
这是权威标识；`turn` 保留作旁证。

### 2.5 诊断为什么不含原文

结构上保证：`ContextDecision` 只有 `kind` / `reason` / `startIndex` / `endIndex` / `estimatedTokens` /
`toolName` / `toolCallId` / `refId`，**没有任何正文字段**。测试把所有字段序列化后按标记断言不含工具原文与提示词正文。

### 2.6 默认开销

`sableos.context.diagnostics.enabled=false`（默认）时，`BudgetContext.collectDiagnostics` 为 false：
`renderUnit` 不建 decisions 列表、`selectRecentHistory` 不做覆盖区扫描、`buildDiagnostics` 不调用。
`ContextDiagnosticsContext.open()` 只是单次调用上的临时开关（验收 / 排障），作用域关闭时**恢复原值**（不是清空）。

## 3. 实现中踩到并修掉的两个坑

1. **Spring 不能注入原始 `boolean`**：`RunApiController` 的完整构造器最初带 `boolean contextDiagnosticsEnabled`，
   所有 `@SpringBootTest` 直接启动失败——
   `NoSuchBeanDefinitionException: No qualifying bean of type 'boolean'`（49 个错误，横跨 20 个测试类）。
   改为由 `ContextDiagnosticsStore.enabled()` 携带开关状态，构造器只加一个引用类型参数。
2. **SpotBugs `NP_NULL_ON_SOME_PATH`**：`regenerateSummary` 里先判 `result == null ? 0 : result.coveredMessageCount()`、
   紧接着 `result.success()` 解引用，被判「某路径上 result 为 null」。改为一次性合并判断
   `if (result == null || !result.success() || result.coveredMessageCount() <= 0)`，后续只在非空分支使用。

## 4. 验收矩阵

### 4.1 US1 — 摘要覆盖范围 = 模型实际读到的历史

| 场景 | 用例 | 断言 |
| --- | --- | --- |
| 小窗口摘要模型捕获实际请求 | `ProviderBackedSessionSummarizerTest.summarizedPrefixKeepsToolPairingAndStopsAtUnitBoundary` | `coveredMessageCount` 落在完整单元边界（按 `HistoryUnit` 累加核对）；工具请求与结果同进同出；预算外的 `CONVENTION_KEEP_2026` 不在请求正文 |
| 装不下任何完整单元 | `...noUnitFitsReturnsFailureWithoutCallingModel` | `success=false`、`coveredMessageCount=0`、原因含「装不下任何完整历史单元」、provider 调用 **0 次** |
| 模型返回空白 | `...emptyModelReplyFailsWithoutCoverage` | 失败 + 覆盖 0（不假装覆盖） |
| provider 抛错 | `...providerFailureYieldsZeroCoverage` | 失败 + 覆盖 0 + 错误信息已 CRLF 净化 |
| 已有摘要占预算 | `...previousSummaryConsumesBudget` | 已有摘要越长，可覆盖的新增历史越少 |
| 无待覆盖消息 | `...emptyCoverListReusesPreviousSummary` | 复用旧摘要，零模型调用 |
| 真实 `PromptBuilder` + 真实摘要器 | `SummaryCoverageConsistencyTest.storedCoverageMatchesActuallySentPrefix` | 从标记数出实际送入前缀长度 = `coveredUntilIndex`；`coveredDigest` = `HistoryUnit.digest(messages, sentCount)`；工具配对同进同出；关键约定 `MARK_5` 不在请求里且未覆盖；边界右侧不是 `TOOL` |
| 摘要失败 | `...failureKeepsOriginalBoundary` | `ACTIVE.coveredUntilIndex` 保持原值、`FAILED` 落库、本轮 `appliedSummary` 边界不变、未覆盖消息仍进上下文 |
| 模型窗口连一个单元都装不下 | `...noUnitFitsKeepsBoundary` | 同上，失败原因为「装不下任何完整历史单元」 |
| 部分覆盖（单元级） | `SessionSummarizerTest.savedCoverageReflectsActuallySentPrefix` | 入库边界 = `coverStart + 1`，指纹只对应这段；原目标上界更大 |
| 零覆盖 | `...zeroCoverageKeepsBoundaryAndRecordsFailure` | 「成功但覆盖 0」按失败处理，边界不动，`FAILED` 落库 |
| 非单元边界返回 | `...nonBoundaryCoverageIsSnappedToUnitBoundary` | 摘要器返回 3 条但落在配对组中间时，落库边界向下吸附到完整单元边界，指纹同口径（否则下次读取会被 `isValid` 判失效） |

### 4.2 US2 — 诊断逐项对照（受限窗口下同一次组装覆盖三情形）

`ContextDiagnosticsTest.diagnosticsCoverAllThreeCasesWithoutCopyingContent`：

| 情形 | 断言 |
| --- | --- |
| 工具原文保留（预算内小结果） | 请求正文含 `KEPT_TOOL_OUTPUT_047`，**没有**为它产生诊断 |
| 工具结果改为引用（当前轮大结果） | 恰 1 条 `TOOL_RESULT_REFERENCED` / `OVER_BUDGET`，带 `toolCallId=call-big`、`estimatedTokens>0`、`refId` ∈ `built.toolResultRefs()` |
| 较早历史整组跳过 | 多条 `HISTORY_UNIT_SKIPPED` / `BUDGET_INSUFFICIENT`，其中至少一条 `endIndex - startIndex >= 2`（完整工具配对组，未拆散） |
| 不含原文 | 把诊断全部字段序列化后不含 `KEPT_TOOL_OUTPUT_047` / `BIG_TOOL_SECRET_047` / `SKIPPED_HISTORY_047` / 「网页正文」 |
| 可用 refId 找到原记录 | `big.refId()` 出现在 `built.toolResultRefs()`；`InMemoryRefStore.readContent(session, refId, ...)` 返回原文 |
| 摘要覆盖原因 | `SummaryCoverageConsistencyTest.diagnosticsRecordSummaryCoveredUnits`：`summaryCoveredUntilIndex` = 入库 ACTIVE 边界；被覆盖单元全部记 `SUMMARY_COVERED` 且 `kind = HISTORY_UNIT_SKIPPED`；序列化不含任何 `MARK_*` |

### 4.3 US3 — 默认关闭、存储有界、读入口鉴权

| 场景 | 用例 | 断言 |
| --- | --- | --- |
| 默认关闭 | `ContextDiagnosticsTest.diagnosticsAreOffByDefault` | `built.diagnostics() == null`；运行上下文存在时存储仍为空 |
| 按 runId 暂存 | `...diagnosticsAreStoredPerRunWhenEnabled` | 两次组装 → `turns.size() == 2`，`requestSeq == [1,2]`，`sessionId` 一致 |
| 淘汰最早运行 | `...storeEvictsOldestRun` | 上限 2 时记录 a/b/c → `a` 淘汰，`b` / `c` 仍在 |
| 端点鉴权 | `ContextDiagnosticsApiTest` | 未认证 401、非属主 403、运行不存在 404、属主 200 且 `data.turns[0].decisions[0]` 字段逐项正确、响应不含 `RAW_TOOL_OUTPUT_SHOULD_NOT_LEAK` |
| 无诊断 | `...emptyDiagnosticsStaysSuccessful` | 200 + `code=0` + `turns: []`（不伪造） |

## 5. 命令与结果

```text
mvn spotless:apply                       PASS（585 文件，0 需变更）
mvn -q -B verify -Dowasp.skip=true       BUILD SUCCESS
```

| 指标 | 数值 | 口径 |
| --- | --- | --- |
| Surefire | **1896** | `target/surefire-reports/TEST-*.xml` 的 `tests` 属性求和 |
| Failsafe | **8** | `target/failsafe-reports/TEST-*.xml` |
| 失败 / 错误 | **0 / 0** | 同上 |
| Skipped | **1** | `ArtifactRetentionPostgresIT` 无 PostgreSQL 时 `assumeTrue` |
| 本规格新增用例 | **22** | 见下表 |

分支基线（045 合入后）Surefire 1874 + Failsafe 8；本规格新增 22 条 → 1896。任务书写的 1683 是更早基线，本分支已包含
043–046 / 048 的用例，因此以「≥ 基线」判定通过。

| 测试类 | 新增条数 |
| --- | --- |
| `ProviderBackedSessionSummarizerTest`（新） | 6 |
| `SummaryCoverageConsistencyTest`（新） | 4 |
| `ContextDiagnosticsTest`（新） | 4 |
| `ContextDiagnosticsApiTest`（新） | 5 |
| `SessionSummarizerTest`（扩展） | 3 |

回归：`PromptBuilderBudgetTest`（10）、`PromptBuilderStaleReadTest`（7）、`PromptBuilderStructuredMessageTest`（4）、
`PromptBuilderTest`（10）、`SessionSummarizerTest`（5 → 8）、`ContextBudgetIntegrationTest`（4，integration tag）、
`ProviderFailureRecoveryAcceptanceIT`（4）全部保持绿。

## 6. 硬约束核对

| 约束 | 结论 |
| --- | --- |
| JDK 21 + Boot 3.x；无非 21 特性 | ✅ |
| 自实现 ReAct / 禁用 Spring AI 自动 tool 执行 | ✅ 未触碰 `ReActLoop` 与 tool 执行路径 |
| 禁止 `synchronized` 包阻塞调用 | ✅ `ContextDiagnosticsStore` 用 `ReentrantLock`，锁内只做列表增删 |
| 跨线程用 `RuntimeContextSnapshot`，禁 `InheritableThreadLocal`，禁第二个 `TaskDecorator` | ✅ `ContextDiagnosticsContext` 是普通 `ThreadLocal`；未新增 `TaskDecorator` |
| traceId 用 `TraceIds`，不改其 SpotBugs 抑制 | ✅ 未触碰 |
| CRLF 净化保持 `replaceAll("[\r\n]", "_")` 字面写法 | ✅ 新增的日志/错误信息净化沿用同一字面形态 |
| 响应信封 5 字段不可增删 | ✅ 端点走 `ApiResponse.ok(...)`，未改 `ApiResponse` |
| 审计表结构唯一权威是 Flyway 双轨；禁 `ddl-auto` | ✅ **零新增迁移**，未改任何表结构 |
| 前端改动需 `npm ci && npm run build`；禁 `v-html` | ✅ 本规格无前端改动 |
| 不改 `sessions.messages_json` / `tool_invocations.result_json` 契约 | ✅ 诊断只读会话消息下标；摘要只写 `session_summaries` |
| 不破坏 019 三重锚定（`covered_until_index` + `covered_digest` + `history_version`） | ✅ 三重锚定结构与 `isValid` 校验未改；只是边界改为按实际送入计算 |

## 7. 已知边界与遗留

1. **诊断是进程内数据**：进程重启后自然丢失，不承诺跨重启查询；这是「优先不新增迁移」的代价，已写进 spec 的
   Assumptions 与「范围之外」。
2. **`turn` 只作旁证**：`RunContext.turn()` 在 ReAct 循环里晚一轮推进（`modelStep` 之后才更新），因此
   定位一律用 `requestSeq`。若后续想让 `turn` 也成为精确标识，需改 `ReActLoop` 的推进时机——不在本规格范围。
3. **摘要仍是单段文本请求**：不做结构化消息；配对完整性由 `HistoryUnit` 的组边界保证。若将来摘要需要原生多角色
   （例如让摘要模型看到工具结果的角色），要另开规格。
4. **未知模型窗口**：未在 `sableos.context.models` 声明的摘要模型按 `default-window-tokens` + 保守倍率估算，
   可能比真实窗口更早停下（宁可少覆盖，不可发出越限请求或截断历史）。
5. **诊断不含「什么没进上下文」的必然全集**：只记录「工具结果改引用」与「历史单元整组跳过」。当前轮内容永不裁剪、
   必需段超限直接失败，因此没有第三种取舍需要记录。
