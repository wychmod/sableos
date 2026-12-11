# 功能规格 — 运行阶段提示与流式正文交接

**Feature**: `041-run-progress-stages`

**Created**: 2026-12-11

**Status**: Implemented

**Input**: [阶段一待办 6.2 流式](../../docs/reports/SableOS-阶段一待办与-PRD-核查.md#62-流式) 中尚未勾选的三条。

## 背景与目标

6.2 的前三条已由 018 / 026 / 033 交付：统一运行事件、唯一终态、管理台边生成边显示。剩下三条都是**消费侧的呈现问题**：

- **进度提示不对应实际阶段**：018 的 `RunEventType` 只有 `RUN_ACCEPTED / TEXT_DELTA / TOOL_STARTED / TOOL_FINISHED / RUN_WAITING / RUN_RESUMED / RECOVERY_STAGE / RUN_TERMINAL`。模型已经发出请求、首段文本还没到时，两个界面都只能显示笼统的「运行中」——**没有任何事件能让消费方知道「正在请求模型」**。审批型工具在挂起前也不发 `TOOL_STARTED`（`ToolExecutor.executeInteractive` 在 `emitStarted` 之前抛 `RunSuspendException`），所以「等待审批」也只能靠 `RUN_WAITING` 的 `interactionType` 分辨。
- **运行结束后正文显示两份**：`SessionsPage.vue` / `AgentDetailPage.vue` 在运行结束后 `refreshCurrentSession` / `loadSession` 把同一段回答载进历史，但 `liveText` 没有收起，`RunProgressPanel` 与历史消息同时渲染同一份正文。
- **截断标记缺失**：`TOOL_FINISHED` 早已带 `truncated`（`ToolExecutor.emitFinished`），CLI 详细视图与管理台进度面板都没有用这个字段，用户看不出摘要被截断。

本规格交付：**新增非终态事件 `MODEL_REQUESTED`**、**CLI 详细视图与管理台进度面板的阶段文案**、**运行结束后的正文交接规则**、**工具结果截断标记**。

## Clarifications

### Session 2026-12-11

- **Q：新增事件用新枚举值还是复用 `RECOVERY_STAGE`？** A：**新增 `MODEL_REQUESTED`**。`RECOVERY_STAGE` 的负载语义固定为「恢复分类 / 决策」（`failureCategory` / `recoveryAction` / `reasonCode`），把正常路径塞进去会让 032 的消费方把一次正常模型请求误判成一次故障恢复；018 的契约本身也写明「未知非终态类型由消费方跳过」，新增值向后兼容。
- **Q：事件从哪一层发？** A：`ReActLoop` 在**每次真正发起模型调用之前**发（非恢复路径在 `promptBuilder.buildWithBudget` 之后、`chatStream` 之前；032 恢复路径在每个物理尝试之前）。放在预算组装之前会让「上下文超预算、零调用」的失败先显示「正在请求模型」，与事实不符。
- **Q：事件负载带什么？** A：只带 `turn`（与 `TEXT_DELTA` / `TOOL_STARTED` / `TOOL_FINISHED` 同口径），不带 provider / model 名——那会把配置细节塞进面向用户的事件流，且 031 的敏感字段口径另有一套。序号与 `runId` / `sessionId` / `traceId` 由 `RunCoordinator` 统一分配，不需要事件自报。
- **Q：CLI 的阶段文案在哪些视图显示？** A：**仅 DETAIL**。COMPACT 保持既有 `[工具] X 执行中...` / `[等待输入]` / `[继续执行]`，避免把交互终端刷成流水账；待办原文也只要求「详细视图」。
- **Q：「被拒绝」怎么判定？** A：按 `RUN_RESUMED` 的 `decisionStatus`（`APPROVED` / `DENIED` / `ANSWERED`）判定，不去解析 `TOOL_FINISHED.summary` 字符串。拒绝之后 `applyInteraction` 仍会发一条 `success=false` 的 `TOOL_FINISHED`，两条事件合起来就是「被拒绝 + 失败结果」。
- **Q：「历史已载入」怎么确认？** A：刷新成功后，在会话消息里找**正文等价**的助手消息（`role=ASSISTANT` 且 `content.trim()` 与本次 `liveText.trim()` 相等）。只判断「刷新返回成功」不够——刷新可能成功但本次回答还没落库（例如保存事务失败），那会把正文彻底弄丢。
- **Q：`liveTools` 与完成统计保留到什么时候？** A：运行结束后**一直保留到下一次发送**（`resetLiveProgress`）。它们不与历史重复，收起正文后仍要能看到工具进度与五项计数。
- **Q：截断标记的文案与位置？** A：统一用「预览已截断」，CLI 追加在 DETAIL 的摘要之后（`（预览已截断）`），Web 在工具条目里作为独立标签渲染。只在 `truncated=true` 时出现，短结果零标记。

## User Scenarios & Testing

### 用户故事 1 — 请求模型后、首段文本前能看到「正在请求模型」（P1）

作为使用 CLI 或管理台的人，我希望模型在思考时界面说的是「正在请求模型」，而不是笼统的「运行中」。

**优先级依据** 这是三条里唯一需要动后端事件契约的一条，也是另外两条的呈现基础；改动面小、可独立验收。

**独立验收** 用延迟首段输出的模型（或不返回任何文本、只返回工具调用的模型）跑一轮，核对事件序列与两个界面的阶段文案。

**验收场景**

1. 给定一次运行，当 `ReActLoop` 发起模型调用时，应发布一条非终态 `MODEL_REQUESTED` 事件，负载含 `turn`。（FR-001）
2. 给定第一轮就返回文本的模型，事件序列中 `MODEL_REQUESTED` 必须早于该轮第一条 `TEXT_DELTA`。（FR-002）
3. 给定 mock（同步整段交付）与非流式 Provider（默认 `chatStream` 走 `chat`），`MODEL_REQUESTED` 都会发布。（FR-003）
4. 给定上下文超预算的运行（零次模型调用），不得先发 `MODEL_REQUESTED` 再失败——事件只在真正发起调用前发。（FR-004）
5. 未装配运行上下文（纯单测 / 轻量路径）时，事件零发布且不抛错。（FR-005）

### 用户故事 2 — CLI 与 Web 的阶段提示对应实际运行阶段（P2）

作为使用 CLI 与管理台的人，我希望「等待审批」「已批准执行」「被拒绝」在界面上分得清，并和审计里工具是否真的执行对得上。

**优先级依据** 纯呈现，收益直观；依赖 US1 的事件与 US3 无关。

**独立验收** 用需要审批的工具跑一轮：CLI 详细视图依次出现「正在请求模型」→「等待审批」→「已批准执行」；拒绝时出现「已拒绝」。管理台进度面板同口径。

**验收场景**

1. 给定 DETAIL 视图，收到 `MODEL_REQUESTED` 时显示「正在请求模型」；COMPACT 视图不新增该行。（FR-006）
2. 给定 `TOOL_STARTED`，DETAIL 显示「正在处理工具请求」（保留工具名与参数摘要）；COMPACT 保持既有「执行中」。（FR-007）
3. 给定 `RUN_WAITING` 且 `interactionType=APPROVAL`，DETAIL 显示「等待审批」；`QUESTION` 仍显示「等待输入」。（FR-008）
4. 给定 `RUN_RESUMED` 且 `decisionStatus=APPROVED`，DETAIL 显示「已批准执行」；`DENIED` 显示「已拒绝」。（FR-009）
5. 管理台 `RunProgressPanel` 在非终态期间显示同一套阶段文案，终态后由状态标签接管。（FR-010）
6. PLAIN 模式下不得输出任何 ANSI 转义。（FR-011）

### 用户故事 3 — 工具结果预览被截断时两边都标出来（P3）

作为排障的人，我希望知道工具结果摘要被截断了，不然会把「摘要到此为止」误当成完整输出。

**优先级依据** 信息完整性，风险最低；依赖 `TOOL_FINISHED.truncated` 既有字段，不需后端改动。

**独立验收** 分别制造短结果与超过摘要上限的长结果，核对 DETAIL 与进度面板的标记一致。

**验收场景**

1. 给定 `TOOL_FINISHED.truncated=true`，CLI 详细视图在摘要后追加「预览已截断」。（FR-012）
2. 给定 `truncated=false` 或字段缺失，两个界面都不显示该标记。（FR-013）
3. 管理台工具条目同样只在 `truncated=true` 时显示该标记，成功 / 失败仍按 `success` 展示。（FR-014）

### 用户故事 4 — 运行结束后正文只显示一次（P1）

作为管理人，我希望运行结束后回答只出现一份，工具进度和完成统计仍留在运行面板里。

**优先级依据** 正文重复是肉眼可见的缺陷，也最容易在真实使用中触发；三处分支（成功 / 刷新失败 / 中断）都必须覆盖。

**独立验收** 正常完成一条、模拟历史刷新失败一条、运行中断一条，分别核对正文出现次数与提示文案。

**验收场景**

1. 给定正常完成且历史已载入本次回答，收起运行面板中的正文，保留工具进度与完成统计；正文只出现一次。（FR-015）
2. 给定历史刷新失败（`getSession` 报错）或刷新成功但历史里找不到本次回答，**不收起**已收到的文本。（FR-016）
3. 给定运行中断（未拿到 `COMPLETED`，或 `partialOutputIncomplete=true`），保留已收到的文本并显示「输出未完成」。（FR-017）
4. `SessionsPage` 与 `AgentDetailPage` 两处同口径。（FR-018）

## Requirements

### 功能需求

- **FR-001** 新增非终态事件类型 `MODEL_REQUESTED`，排在 `RUN_TERMINAL` 之前；`isTerminal()` 仍只对 `RUN_TERMINAL` 为真。
- **FR-002** `ReActLoop` 在每次真正发起模型调用之前发布 `MODEL_REQUESTED`（负载含 `turn`），非恢复路径位于预算组装之后、`chatStream` 之前。
- **FR-003** 032 恢复路径的每个物理尝试前同样发布；`ProviderRecoveryCoordinator` 增加可选的前置回调重载，既有四参调用行为不变。
- **FR-004** 预算组装失败（`BudgetExceededException`）时零 `MODEL_REQUESTED` 发布。
- **FR-005** 无 `RunContext` / 无 `RunEventSink` 时静默跳过。
- **FR-006** CLI `RunEventRenderer` 在 DETAIL 视图渲染 `MODEL_REQUESTED` 为「正在请求模型」，同一阶段连续出现只打印一次。
- **FR-007** CLI DETAIL 视图把 `TOOL_STARTED` 渲染为「正在处理工具请求」，保留工具名、参数摘要与 TTY 配色；COMPACT 文案不变。
- **FR-008** CLI `RUN_WAITING` 按 `interactionType` 区分：`APPROVAL` → 「等待审批」，其余沿用「等待输入」。
- **FR-009** CLI `RUN_RESUMED` 按 `decisionStatus` 区分：`APPROVED` → 「已批准执行」，`DENIED` → 「已拒绝」，其余沿用「继续执行」。
- **FR-010** 管理台 `RunProgressPanel` 接收阶段值并渲染同一套文案，终态时只显示状态标签。
- **FR-011** CLI PLAIN 模式零 ANSI。
- **FR-012** CLI DETAIL 在 `truncated=true` 的 `TOOL_FINISHED` 摘要后追加「预览已截断」。
- **FR-013** `truncated` 缺失或为 `false` 时不添加标记。
- **FR-014** 管理台工具条目新增 `truncated` 字段并只在该字段为真时显示「预览已截断」。
- **FR-015** 运行成功且历史中已存在正文等价助手消息时，收起 `liveText`（渲染为空），保留 `liveTools` 与 `liveSummary`。
- **FR-016** 历史刷新失败或正文未在历史中出现时保留 `liveText`。
- **FR-017** 未拿到 `COMPLETED` 或 `partialOutputIncomplete=true` 时保留 `liveText` 并显示「输出未完成」。
- **FR-018** `SessionsPage.vue` 与 `AgentDetailPage.vue` 的判定逻辑同口径。
- **FR-019** 消费方对未知事件类型保持跳过（018 既有契约），`MODEL_REQUESTED` 不参与终态判定。
- **FR-020** 不改 `RUN_TERMINAL` 的唯一性、不增删其负载键（035 `summary` 保持不变）。

### 关键实体

- **`RunEventType.MODEL_REQUESTED`**：非终态，负载 `{turn}`。
- **`ToolProgress.truncated`**（前端）：`TOOL_FINISHED.truncated` 的投影。
- **运行阶段值**（前端）：`MODEL_REQUESTED` / `TOOL_RUNNING` / `WAITING_APPROVAL` / `APPROVED_EXECUTING` / `DENIED` 五种，空串表示无阶段。

## Success Criteria

- **SC-001** 一条真实运行的事件流里，每轮模型调用前都有 `MODEL_REQUESTED`，且早于该轮 `TEXT_DELTA`；预算超限运行零发布。
- **SC-002** CLI DETAIL 与管理台对同一份事件流给出相同阶段文案，PLAIN 模式零 ANSI。
- **SC-003** 短结果与长结果两个用例下，CLI 与 Web 的截断标记一致且只在超限时出现。
- **SC-004** 三种结束场景（成功 / 刷新失败 / 中断）正文显示次数分别是 1 / 1（保留） / 1（保留 + 输出未完成）。
- **SC-005** `mvn -q -B verify -Dowasp.skip=true` 全绿，测试数 ≥ 基线 1683；`npm run build` 零错误，`static/admin/**` 已重建。

## Assumptions

- `TOOL_FINISHED.truncated` 由 `SensitiveDataSanitizer.summarizeToolResult` 按 500 字符上限给出，本规格不改该上限。
- 管理台没有前端单测框架，类型正确性由 `vue-tsc --noEmit`（`npm run build` 的前置步骤）保证；逻辑分支写进 `acceptance-report.md` 的验收矩阵。
- `MODEL_REQUESTED` 不写数据库、不新增 Flyway 迁移；它只走 018 的进程内事件总线。
- SSE 的 `event:` 名与 JSON 的 `type` 同名，前端按 JSON 解析（`parseFrame` 忽略 `event:` 行）。

## 范围之外

- 不做运行阶段的持久化或历史回放（断线重连仍只看终态快照）。
- 不改 `ToolExecutor.executeInteractive` 的挂起时序（审批工具挂起前仍不发 `TOOL_STARTED`）。
- 不改 035 的运行摘要口径与 `RUN_TERMINAL` 负载。
- 不改管理台整体的运行面板布局（仅新增阶段文案与截断标记两个信息位）。
