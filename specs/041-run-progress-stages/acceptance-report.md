# 验收报告 — 运行阶段提示与流式正文交接（041）

**Feature**: `041-run-progress-stages` · **Flyway**: **无新增迁移**（最高仍为 V20） · **验收日期**: 2026-12-11

**分支**: `feature/backlog-spec-kit`（worktree `spec-041`）

## 1. 交付范围

| 层 | 交付物 |
| --- | --- |
| core | `RunEventType.MODEL_REQUESTED`（非终态，排在 `RUN_TERMINAL` 之前，`isTerminal()` 语义不变）；`ReActLoop.modelStep` 在**预算组装成功后、`chatStream` 之前**发布，恢复路径经新回调在**每次物理尝试前**发布；`ProviderRecoveryCoordinator.executeModelStep(..., Runnable beforeAttempt)` 五参重载（四参入口保持零回调、行为不变） |
| channel-cli | `RunEventRenderer`：DETAIL 视图渲染「正在请求模型」/「正在处理工具请求」/「等待审批」/「已批准执行」/「已拒绝」；`TOOL_FINISHED.truncated=true` 时摘要后追加「预览已截断」；同阶段连续事件（含 032 多次物理尝试）只提示一次；COMPACT / PLAIN 的既有输出不变 |
| web | `RunProgressPanel` 新增 `stage`、`textVisible`、`ToolProgress.truncated` / `decisionStatus`；`SessionsPage.vue` / `AgentDetailPage.vue` 同口径算出阶段值，并在「刷新成功 + 历史里存在正文等价助手消息」后收起 `liveText`；`en.ts` 补 4 条英文文案 |
| 入库产物 | `sableos-web/src/main/resources/static/admin/**` 已用 `npm ci && npm run build` 重建 |

未新增 Maven 模块、未新增第三方依赖、未新增前端依赖；`com.sableos.core..` 依赖方向不变（`ArchitectureTest` 4/4 通过）。

## 2. 关键设计口径

### 2.1 为什么新增 `MODEL_REQUESTED` 而不是复用 `RECOVERY_STAGE`

`RECOVERY_STAGE` 的负载语义固定为「恢复分类 / 决策」（`failureCategory` / `recoveryAction` / `reasonCode` / `waitMs`），032 的消费方按这些键判定「这一轮是不是发生了故障恢复」。把正常模型请求塞进去会让每次正常调用都被读成一次恢复。018 的契约同时写明「未知非终态类型由消费方跳过」，所以新增枚举值对既有消费方（`RunApiController` 的 SSE 透传、033 的 JSONL、026 的 `RunEventRenderer`）都是向后兼容的——它们只对已知类型分支。

### 2.2 事件时机：预算组装之后

`ReActLoop.modelStep` 的顺序是 `promptBuilder.buildWithBudget` → `emitModelRequested` → `providerService.chatStream`。**不能**把事件提到组装之前：019 的超预算路径会在组装期抛 `BudgetExceededException` 且零次模型调用，先宣告「正在请求模型」再失败会与事实相反。该口径由 `ReActLoopModelRequestedTest.budgetFailureEmitsNothing` 钉住（`emitted` 为空 + `provider.calls() == 0`）。

### 2.3 恢复路径每个物理尝试都发

032 的限流等待、上下文压缩、输出续写会产生多次真实模型请求。只在第一次发会让「正在请求模型」在重试期间消失。`ProviderRecoveryCoordinator` 新增 `executeModelStep(turn, session, profile, deltaConsumer, beforeAttempt)`，四参入口委托到五参并传 `null` 回调——既有 18 条 coordinator 用例零改动全部通过。

### 2.4 正文交接的判据

`isLiveAnswerInHistory()` 要求三个条件同时成立才收起 `liveText`：

1. `liveStatus === 'COMPLETED'` 且 `livePartial === false`；
2. 历史刷新**返回成功**（`refreshCurrentSession()` / `loadSession(true)` 的返回值）；
3. 会话历史中存在 `role === 'ASSISTANT'` 且 `content.trim()` 与 `liveText.trim()` **逐字相等**的消息。

只判条件 2 不够：刷新可能返回 200，但本次回答的保存事务失败、历史里还没有它，此时收起面板会把正文彻底丢掉。条件 3 把「刷新成功」与「本次回答确实落库」分开核对。

### 2.5 审批阶段的两处分工

- CLI 的「等待审批」靠 `RUN_WAITING.interactionType === 'APPROVAL'`，`ask_user` 仍是「等待输入」；
- 「已批准执行」/「已拒绝」靠 `RUN_RESUMED.decisionStatus`；
- 审批型工具在挂起前**不发** `TOOL_STARTED`（`ToolExecutor.executeInteractive` 在 `emitStarted` 之前抛 `RunSuspendException`），所以批准 / 拒绝后 `applyInteraction` 补发的那一对 `TOOL_STARTED`/`TOOL_FINISHED` 是工具条目在面板上首次出现的位置。CLI 在 `DENIED` 阶段会**跳过**紧随其后的 `TOOL_STARTED`，否则会先说「正在处理工具请求」再显示失败——该调用根本没有进入 `execute()`。

## 3. 验收矩阵

### 3.1 US1 — `MODEL_REQUESTED` 事件

| 场景 | 用例 | 断言 |
| --- | --- | --- |
| 流式 Provider（真实增量） | `ReActLoopModelRequestedTest.emitsBeforeFirstDelta` | 事件序列恰为 `[MODEL_REQUESTED, TEXT_DELTA]` |
| 非流式 Provider（`chatStream` 默认整段交付） | `emitsForNonStreamingProvider` | 同上，证明 mock / 非流式路径都发 |
| 多轮循环 | `emitsOncePerTurn` | 两条 `MODEL_REQUESTED`，首条即第 1 轮 |
| 上下文超预算（零调用） | `budgetFailureEmitsNothing` | 零事件 + `provider.calls() == 0` + 抛 `BudgetExceededException` |
| 无运行上下文 | `skipsWithoutContext` | 不抛错，答复照常返回 |
| 负载形状 | `payloadCarriesOnlyTurn` | `containsOnlyKeys("turn")`、`turn == 1` |
| 恢复路径每个物理尝试 | `ProviderRecoveryCoordinatorTest.beforeAttemptRunsOncePerPhysicalAttempt` | 1 次限流 + 1 次成功后重试，回调 2 次、上游调用 2 次 |
| 四参入口兼容 | `legacyFourArgEntryKeepsBehaviour` | 单次成功，`attemptsUsed == 1` |

### 3.2 US2 / US3 — CLI 渲染

| 场景 | 用例 | 断言 |
| --- | --- | --- |
| DETAIL 阶段提示 | `CliRunEventRenderingAndInputTest.detailRendersModelRequestedAndToolStage` | `[正在请求模型]` 恰好 1 次（连发 2 条同阶段事件）；`[工具] read_file 正在处理工具请求 (path=a.md)`；零 `\u001B` |
| COMPACT 不新增阶段行 | `compactKeepsExistingToolLine` | 无「正在请求模型」、无「正在处理工具请求」，仍是 `[工具] read_file 执行中...` |
| 审批三态 | `detailRendersApprovalStages` | `[等待审批] shell (ls)` / `[已批准执行]` / `[已拒绝]`；拒绝后 `TOOL_STARTED` 不渲染「正在处理工具请求」；最终 `[工具] shell 失败 (1ms): 审批已拒绝` |
| `ask_user` 仍是等待输入 | `questionWaitingKeepsInputLabel` | `[等待输入]`，无 `[等待审批]` |
| 截断标记 | `detailMarksTruncatedPreviewOnlyWhenTruncated` | `truncated=false` 时零标记；`truncated=true` 时含「预览已截断」且成功态仍按 `success` 展示 |
| COMPACT 不显示截断 | `compactSkipsTruncatedMarker` | 零「预览已截断」 |

### 3.3 US4 — 正文交接三场景（前端无单测框架，按分支矩阵人工核对）

| 场景 | 触发方式 | 期望 |
| --- | --- | --- |
| 正常完成 | 交互开关关闭，mock provider 正常答复；`liveStatus=COMPLETED`、`livePartial=false`、刷新成功、历史含等价助手消息 | `liveTextVisible=false`：面板只保留工具进度 + 五项完成统计，正文由历史消息渲染**一次** |
| 历史刷新失败 | `getSession` / `getAgentSession` 抛错（`refreshCurrentSession` 返回 false） | `liveTextVisible=true`：已收到的文本保留，`pushToast('消息已发送，但历史刷新失败')` |
| 刷新成功但历史缺本次回答 | 刷新返回 200，`messages` 中无正文等价助手消息 | `liveTextVisible=true`：条件 3 不成立，正文不收起 |
| 中途出错 / 取消 | `liveStatus` 非 `COMPLETED`，或 `partialOutputIncomplete=true` | `liveTextVisible=true`；面板显示 `[运行结束:<status>]` 或「输出未完成」，已收到文本保留 |
| 模型只调工具、无正文 | `liveText === ''` | 条件 1 即不成立（空文本无需交接），面板无正文可收 |

> 结论：正文在**成功载入历史**后只显示一次；失败与中断场景宁可保留（面板 + 历史可能暂时各一份），也不丢已收到的文本——这与待办原文「保留已收到的文本，并沿用对应的错误或『输出未完成』提示」一致。

## 4. 执行命令与环境

环境：Windows 10 Pro，JDK 21，Maven（仓库锁版本），Node `v24.18.0` / npm `11.16.0`；OWASP Dependency-Check 本地按仓库约定 `-Dowasp.skip=true`。

### 4.1 全量质量门禁（实跑）

```bash
mvn spotless:apply
mvn -q -B verify -Dowasp.skip=true
```

| 项 | 结果 |
| --- | --- |
| `spotless:apply` | 通过（自动重排了 5 个 Java 文件） |
| Spotless / Checkstyle / PMD / SpotBugs | 全绿 |
| Surefire | **1697** 项，0 失败、0 错误、skipped 1（`ArtifactRetentionPostgresIT` 无 PostgreSQL 时 `assumeTrue`） |
| Failsafe | **8** 项，0 失败 |
| 基线对比 | 分支基线 1683 → 1697，**+14**（`ReActLoopModelRequestedTest` 6 + `ProviderRecoveryCoordinatorTest` 2 + `CliRunEventRenderingAndInputTest` 6） |

> 首轮全量有一次 `JpaSessionTodoStoreTest.concurrentFirstWriteConvergesToSingleRow` 因 `SQLITE_BUSY`（database is locked）报错。该用例是既有并发用例，单独重跑两次均 6/6 通过；第二轮全量 `mvn -B verify` 全绿。属既有偶发，与本特性无关（未触碰 storage 模块）。

### 4.2 前端构建（实跑）

```bash
cd sableos-web/src/main/frontend
npm ci
npm run build
```

结果：`vue-tsc --noEmit` 零错误，Vite 产出 137 模块、`✓ built in 1.71s`；`static/admin/**` 已重建并随改动入库。

## 5. 与待办的差异说明

| 待办原文 | 实际落地 | 说明 |
| --- | --- | --- |
| 「请求模型后、收到首段文本前，显示『正在请求模型』」 | 新增 `MODEL_REQUESTED` 事件 | 现状锚点已核实：原 `RunEventType` 没有任何可表达「已发出请求」的类型，复用 `RECOVERY_STAGE` 会污染 032 语义（见 §2.1） |
| 「按后续事件区分等待审批、实际执行和被拒绝」 | `RUN_WAITING.interactionType` + `RUN_RESUMED.decisionStatus` | 不解析 `TOOL_FINISHED.summary` 字符串；「被拒绝」由审批结论单独给出，`success` 仍只表示工具成败 |
| 「确认本次运行的最终回答已载入历史后，再收起运行面板中相同的正文」 | 三重判据（状态 / 刷新结果 / 正文等价） | 见 §2.4：只判刷新成功不足以证明「已载入」 |
| 「`AGENTS.md`、`docs/reports/` 由协调者更新」 | 本任务未改 | 按 039 / 040 的交付约定 |

未发现前提与实际代码不符的其它项。

## 6. 已知遗留

- `MODEL_REQUESTED` 不落库、不参与断线重放：SSE 重连仍只看 `RUN_TERMINAL` 快照（018 既有口径）。
- 审批型工具挂起前仍不发 `TOOL_STARTED`（022 时序未改），因此面板上的工具条目在批准 / 拒绝后才出现；运行级阶段（「等待审批」）先于条目显示，属预期。
- 前端无单测框架，§3.3 的四个分支靠 `acceptance-report` 矩阵 + 类型检查覆盖，未引入测试框架。
