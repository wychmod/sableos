# 功能规格 — 普通任务的断点续执行

**Feature**: `057-run-checkpoint-resume`

**Created**: 2026-12-13

**Status**: Implemented

**Input**: [阶段一待办 §6.12](../../docs/reports/SableOS-阶段一待办与-PRD-核查.md#612-普通任务中断后的恢复与核对) 第一条（含子项「取消任务时保存最后一份完整快照」）。

## 背景与目标

现状：重启后可以找回会话，等待提问 / 审批的运行有挂起快照（022），但**普通运行被进程中断后只会被启动对账收成 `FAILED / RESTART_INTERRUPTED`**，用户在原会话里发送「继续」只能发起一轮全新对话——已经确认的写入会被重做，预算从满额重新开始，工具调用的成果与「跑到哪一步」全部丢失。

本 feature 交付**普通任务的断点续执行**：在任务开始、工具执行前、工具结果写入历史后、任务停止（终态 / 取消）时保存**带版本的运行快照**，重启后在原会话提供「恢复中断任务」入口，展示上次进度与待核对项，由用户显式选择恢复；恢复在**不重放已确认工具调用、不重置预算**的前提下接着跑。

**本条只做第一条待办**（快照 + 取消快照 + 恢复入口与首版恢复策略）。§6.12 第二条「恢复前核对现场」与子项「恢复时给缺失工具结果的调用补上中断说明」归 058，本 feature **只定义 SPI 并给出默认实现「全部通过」**，不做真实现场核对。

## User Scenarios & Testing

### 用户故事 1 — 中断后恢复并只执行一次（P1）

作为运维，我在「读取文件 → 修改文件 → 运行测试」跑到一半（改完、测试尚未开始）时服务被中断；重启后我在原会话看到可恢复的运行，选择恢复，系统接着跑测试，且**文件只写了一次**。

**优先级依据** 这是本节的核心价值：普通运行中断后不再从零重来，也不重复产生副作用。

**独立验收** 用真实（或测试替身）工具跑「读 → 改 → 跑测试」三段，在 `POST_TOOL_RESULT`（改文件的结果已回填会话）之后、`TERMINAL` 之前中断；重启后恢复；断言目标文件内容只被写入一次、测试命令实际执行一次、剩余预算沿用中断前的值。

**验收场景**

1. 给定一次普通运行在「写文件成功且结果已回填、下一轮模型尚未开始」时被中断，当重启后在原会话选择恢复时，系统应校验通过后接着跑，文件只写一次、测试实际执行一次、预算不重置。（FR-001、FR-007、FR-011）
2. 给定同一次运行，当用户不做任何恢复、只是普通发送「继续」时，系统应发起一轮**全新对话**，不触发断点恢复、不自动重跑已完成的任务。（FR-013）
3. 给定一个已经 `COMPLETED` 的运行，当用户发送「继续」或调用恢复入口时，系统应拒绝自动重跑（恢复入口返回不可恢复），仅按新一轮对话处理。（FR-013、FR-014）

### 用户故事 2 — 取消时保存最后一份完整快照（P2）

作为运维，我取消一次正在执行的运行后，系统应立即停止派发新工具、通知子任务停止，并把已经确认的结果、消息、待办与用量保存成**最后一份完整快照**；已经开始但无法确认结果的写入 / 通知 / 脚本必须标为 `UNKNOWN`，让我在恢复前知道该核对什么。

**优先级依据** 取消是最常见的中断来源；没有终态快照，取消后的进度与「可能已生效的副作用」就无从判断。

**独立验收** 分别覆盖正常取消、旧快照延迟写入、保存失败、强制退出；断言 `UNKNOWN` 标记正确、旧 `RUNNING` 快照不覆盖最终快照、保存失败时如实提示「进度未保存」。

**验收场景**

1. 给定一次运行正在执行一个写类工具，当用户取消时，系统应停止派发新工具、写一份 `TERMINAL`（`terminal_phase=CANCELLED`）完整快照，并把无法确认结果的在外副作用标为 `UNKNOWN`。（FR-008、FR-009）
2. 给定最终快照已写为 `COMPLETE`，当一个更早的 `RUNNING` 快照延迟到达时，系统应拒绝该写入，最终快照保持不变。（FR-010）
3. 给定快照写入失败，当取消返回时，系统应**分两路提示**：任务已取消、进度未保存（不得伪装成功）。（FR-012）

### 用户故事 3 — 只读恢复入口与可恢复运行列表（P3）

作为运维 / 管理台，我需要在恢复前查看某次运行的最新快照（进度、待核对项），以及某会话下可恢复的运行列表，按最新快照排序。

**优先级依据** 恢复入口的可见性先于恢复动作；这也是 058 核对与前端展示的数据基础。

**独立验收** 对已中断运行调用 `GET /api/v1/runs/{runId}/checkpoints/latest` 与 `GET /api/v1/sessions/{sessionId}/resumable-runs`，断言鉴权口径（401 / 403 / 404）、返回字段与排序。

**验收场景**

1. 给定一条只有 `RUNNING` 快照的中断运行，当已认证属主查询最新快照时，系统应返回该快照的进度与待核对项（`resumable=UNKNOWN`）。（FR-014、FR-015）
2. 给定一个会话下有多条不同时间的可恢复运行，当查询可恢复列表时，系统应按最新快照时间倒序返回。（FR-015）
3. 给定未认证 / 越权主体，当调用上述只读端点时，系统应分别返回 401 / 403；运行或会话不存在时返回 404。（FR-016）

### Edge Cases

- **旧 `RUNNING` 快照延迟写入**：终态快照已 `COMPLETE` 后，任何 `RUNNING` 写入必须被拒绝（条件写入），且不得覆盖最终快照。
- **保存失败**：快照落库失败时保留上一份完整快照，取消 / 终态提示必须区分「任务已取消」与「进度是否保存成功」。
- **强制退出（断电 / kill -9）**：只留下 `RUNNING` 快照的中断运行，启动对账后标记 `RECOVERABLE=UNKNOWN` 并**保留快照不删除**；恢复前仍须核对（058）。
- **有 `COMPLETE` 终态快照的运行**：启动对账保持既有语义（收成 `FAILED / RESTART_INTERRUPTED`），不提供自动恢复。
- **被中断的 `PRE_TOOL` 但无 `POST_TOOL_RESULT`**：该工具动作状态标 `UNKNOWN`（可能已执行），恢复时不得自动重放。
- **快照自身不可解析 / 版本过高**：按「不可恢复」处理并给出稳定原因码，绝不猜。
- **同一 `runId` 并发写快照**：`(run_id, version)` 唯一约束兜底，版本号单调递增。
- **payload 含密钥**：用户消息原文可含敏感信息，快照里**只留长度 / 摘要与规范化 SHA-256**，不落原文；工具参数走 048 的最小化口径。

## Requirements

### Functional Requirements

**快照模型与写入点**

- **FR-001** 系统 MUST 在以下**至少四处**写入带版本的运行快照，且写入点集中在 `RunCoordinator` / 新增的 `RunCheckpointService`，**不得散落在 `ReActLoop` 之外的新组件里**：① `TASK_START`（`accept` 成功后）；② `PRE_TOOL`（`ToolExecutor` 每次**真正**进入 `tool.execute()` 之前，拒绝 / 未执行不写）；③ `POST_TOOL_RESULT`（工具结果写回 `Session` 之后、下一轮模型调用之前）；④ `TERMINAL` / `CANCEL`（终态或取消时写最后一份完整快照）。
- **FR-002** 快照 MUST 记录：原任务（用户消息的**摘要**而非原文）、消息数与最后一条消息索引、`session_todos` 快照（`content` / `status` / `activeForm`，与 024 一致）、待处理工具调用（`toolCallId` / `toolName` / 参数摘要）、已确认结果引用（`toolCallId` → 结果摘要）、剩余预算（`remainingActiveBudgetMs`）、`workspaceId`（025）、审批前中断时的 `approvalBinding` 摘要。
- **FR-003** 系统 MUST 按 `toolCallId` 单独记录工具调用动作状态：`sideEffect`（`NONE` / `FILE_WRITE` / `NOTIFY` / `SHELL` / `UNKNOWN`）+ `outcome`（`CONFIRMED` / `UNKNOWN`）。
- **FR-004** 快照 MUST **脱敏、无密钥**：用户消息原文置 `null` 或只留哈希 + 摘要；工具参数摘要 MUST 复用 048 的最小化口径；任何凭据类字段一律不落。
- **FR-005** 同一 `runId` 的 `version` MUST 单调递增，并在库层以 `(run_id, version)` 唯一约束兜底。
- **FR-006** 快照写入 MUST 在**虚拟线程 / 独立事务**中执行，且**不得拖慢主路径**；快照 IO 失败只记日志，不改变运行结果与终态判定。

**恢复与预算**

- **FR-007** 系统 MUST 提供**恢复入口**，经 058 提供的现场校验 SPI（本 feature 默认实现「全部通过」）后才进入恢复；校验不通过时暂停恢复并给出原因（058 的核对逻辑本身不在本条）。
- **FR-008** 恢复 MUST **不重放已确认的工具调用**：`PRE_TOOL` 已 `CONFIRMED` 且有 `POST_TOOL_RESULT` 的 `toolCallId` **绝不重做**；具体机制须可测（见 plan 的「恢复时只读重放策略」）。
- **FR-009** 恢复 MUST **不重置预算**：续执行沿用 `remainingActiveBudgetMs`，从快照的剩余预算继续，而不是重新给满默认值。
- **FR-010** 「普通发送继续」MUST 仍走**新一轮对话**，不自动触发断点恢复；已完成的任务不会自动重跑。

**取消与终态**

- **FR-011** 收到取消请求后，系统 MUST 停止派发新工具、通知子任务停止，并保留已确认的结果、消息、待办与用量。
- **FR-012** 已经开始但无法确认结果的写入 / 通知 / 脚本 MUST 标 `UNKNOWN`。
- **FR-013** 同一 `runId` 的旧 `RUNNING` 快照 MUST NOT 覆盖最终快照（`status=COMPLETE` 后禁止再写 `RUNNING`）。
- **FR-014** 取消 / 终态 MUST 分两路提示：任务已取消、进度是否保存成功（保存失败不得伪装成功）。

**只读入口与对账**

- **FR-015** 系统 MUST 提供只读 `GET /api/v1/runs/{runId}/checkpoints/latest`（018 `AccessAuthorizer`；401 / 403 / 404）。
- **FR-016** 系统 MUST 提供只读 `GET /api/v1/sessions/{sessionId}/resumable-runs`，列出可恢复 run，按最新快照排序。
- **FR-017** 启动对账 `reconcileOrphanedRuns` MUST 与断点续执行协调：对「有 `COMPLETE` 终态快照」的 run 保持既有语义；对「只有 `RUNNING` 快照」的 run 标 `RECOVERABLE=UNKNOWN` 并**保留快照（不删除）**，恢复前必须走 058 的核对。
- **FR-018** CLI MUST 提供显式恢复入口（`sableos run --resume <runId>`），首版恢复策略见 plan；恢复后仍受同一运行预算约束。

### Key Entities

- **RunCheckpoint（运行快照）**：`checkpoint_id`、`run_id`、`session_id`、`version`、`kind`（`TASK_START` / `PRE_TOOL` / `POST_TOOL_RESULT` / `TERMINAL` / `CANCEL`）、`status`（`RUNNING` / `COMPLETE`）、`terminal_phase`（`CANCELLED` / `FAILED` / `COMPLETED`，可空）、`payload_json`、`created_at`。主键 `checkpoint_id`；唯一 `(run_id, version)`；索引 `(session_id, created_at DESC)`、`(run_id, version DESC)`。
- **CheckpointPayload**：原任务摘要、消息数 / 最后消息索引、待办快照、待处理调用、已确认结果引用、剩余预算、`workspaceId`、`approvalBinding` 摘要。
- **ToolActionState**：`toolCallId` + `sideEffect` + `outcome`。

## Success Criteria

### Measurable Outcomes

- **SC-001** 「读文件 → 改文件 → 跑测试」在改完、测试未开始时中断，重启恢复后：文件只写一次、测试实际执行一次、预算未重置（可自动化断言）。
- **SC-002** 取消运行后，最终快照 `status=COMPLETE`、`terminal_phase=CANCELLED`，无法确认的在外副作用 100% 标 `UNKNOWN`。
- **SC-003** 任何「旧 `RUNNING` 快照」在最终快照之后到达时，最终快照保持不变（0 例覆盖）。
- **SC-004** 「普通发送继续」在 0 例上触发断点恢复；已完成任务 0 例自动重跑。
- **SC-005** 迁移 V22 在真 SQLite + 真 Flyway 上从零执行成功；PostgreSQL 脚本静态核对通过。
- **SC-006** `mvn -q -B verify -Dowasp.skip=true` 全绿，测试数 ≥ 1901。

## Assumptions

- 复用 018 运行模型（`runs`）、022 挂起快照（`SuspendedRunState`）、024 会话待办（`session_todos`）、025 任务工作区（`task_workspaces`）、048 参数最小化口径；**不新增模块、零新依赖**。
- 新增迁移 **V22**（当前最高 V20；V21 归 054，本 feature 不抢号）。
- 恢复在**原会话**内进行，运行标识沿用被中断的 `runId`（原运行与恢复记录通过同一 `runId` + 新快照版本关联）。
- 快照 `payload_json` 的内容可容忍丢失「非关键过程信息」；恢复只依赖待办、已确认结果、剩余预算与现场校验结论。
- 060 起才考虑跨 Agent / 多实例恢复；核心阶段只保证单实例重启。

## Clarifications

> 按 `/speckit-clarify` 的思路，把本 feature 必须自答的不明确处直接写在这里，不停下来等用户。

### C-1 原任务原文：置 null 还是留摘要？

**结论**：置 `null`，只留**长度 + 规范化 SHA-256 摘要 + 首 32 字符脱敏预览**（预览经 `SensitiveDataSanitizer` 处理）。
**理由**：用户消息原文可能含凭据 / 个人数据（FR-004 硬约束）；恢复不需要原文——`AgentService.process` 的 `userMessage` 用「恢复说明串 + 会话历史里已有的用户消息」重建，不消费快照里的原文。

### C-2 恢复时如何避免重放已确认工具调用？

**结论**：**不重建 ReAct，不复用 `SuspendedRunState` 的挂起快照线**，而是走「会话历史已经在」的续跑：
1. 恢复不重新 append 用户消息；`AgentService` 增加 `resumeFromCheckpoint(session, resumePrompt)`，内部仍调用 `AgentService.process` 的**同一条 `runLocked` 链路**，但**跳过 `appendUserMessage`**（历史里已经有该用户消息，且工具结果已经回填）。
2. `ReActLoop` 从**下一轮模型调用**开始（等价于 022 的 `resume` 但无待应用的交互）；已确认工具结果已在 `Session.messages()` 中，`PromptBuilder` 直接把它们当作历史工具配对发送——**不会重复执行**。
3. 快照中的 `PRE_TOOL` + `CONFIRMED` 但**无** `POST_TOOL_RESULT` 的调用（在外副作用未知）由 058 拦截；本条默认 SPI 对这类状态也返回「全部通过」，但恢复路径**不会**补齐结果（不补造成功结果），只标注 `UNKNOWN`。

### C-3 `remainingActiveBudgetMs` 从哪取？

**结论**：`POST_TOOL_RESULT` 快照写 `RunCoordinator.remainingActiveBudgetMs(runId)`（内存态）；恢复时若内存态缺失（重启），用「原 `deadline_at - 中断时刻」回落，且**不重新给满**。恢复后的运行首次 `markRunning` 就把剩余预算写进 `RunContext.activeBudgetMs`。

### C-4 快照版本号如何保证单调且不覆盖最终快照？

**结论**：`version = max(现有 version) + 1`（库层 `unique (run_id, version)`），写入用**条件插入**；final 写入 `status=COMPLETE` 后，任何 `status=RUNNING` 的插入在同一 `runId` 下被 `RunCheckpointStore.append` 拒绝（先查最新快照 `status`，若 `COMPLETE` 则直接返回 `false`，不写库）。并发场景由唯一约束 + 条件更新兜底。

### C-5 后端对账如何区分「有 COMPLETE 终态快照」与「只有 RUNNING 快照」？

**结论**：`reconcileOrphanedRuns` 的 JPA 实现改为**先查快照**：
- 最新快照 `status=COMPLETE` → 保持既有语义（收成 `FAILED / RESTART_INTERRUPTED`，`partialOutputIncomplete=lastSeq>1`），**不提供自动恢复**；
- 最新快照 `status=RUNNING` → 同样收成 `FAILED / RESTART_INTERRUPTED`，但**保留快照**，并在 `runs.errorMessage` 里记 `RECOVERABLE=UNKNOWN`，同时 `findResumable` 能列出该 run。
- 无任何快照 → 完全保持既有语义（收成失败，无恢复）。
`RunStore` 接口新增 `int reconcileOrphanedRuns(Instant now, String terminalReason, String errorMessage)` 的**兼容实现**保持不变，**新增** `Set<String> findRecoverableRunIds()` 或在 `JpaRunStore` 内部处理——具体见 plan（不改契约的前提下用 `RunCheckpointStore.findRunsWithRunningSnapshot()`）。

### C-6 「继续」入口在 CLI 还是 Web？

**结论**：**CLI 显式入口 `sableos run --resume <runId>`**（033 `RunCommand` 扩展），Web 侧通过 `GET /api/v1/runs/{runId}/checkpoints/latest` + `GET /api/v1/sessions/{sessionId}/resumable-runs` 只读查询，**不新增 Web 恢复动作端点**（保持「恢复是 CLI 显式动作、Web 只读展示」的边界，与 033 的「非交互单次执行」对齐）。

### C-7 子任务（023）被中断时是否自动恢复？

**结论**：**不恢复**。子运行被中断后其父运行已经是 `FAILED`，父任务的 `--resume` 恢复父运行，**不自动重派子工单**（重派等于重复副作用，且 023 的工单有幂等键，无法确认结果时由 058 拦截）。子任务的快照仍写入并保留，供 058 核对与审计。

### C-8 与 022 挂起快照的关系？

**结论**：**并存不互相替代**。022 的 `SuspendedRunState` 用于「主动挂起等人工」，`run_checkpoints` 用于「普通运行中断」。两者通过 `runId` 关联，但快照 `kind` 明确区分（`TASK_START` / `PRE_TOOL` / `POST_TOOL_RESULT` / `TERMINAL` / `CANCEL`），不混用。
