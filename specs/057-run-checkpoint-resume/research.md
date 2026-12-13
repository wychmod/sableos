# 研究记录 — 057 断点续执行

**Feature**: `057-run-checkpoint-resume` | **Date**: 2026-12-13

## R-1 写入点为什么收口在 RunCoordinator / ToolExecutor

`ReActLoop` 已有 022 的 `snapshotState`（挂起快照），但那是「主动等人」的语义：它记录的是 `pendingToolCalls` / `currentToolCallIndex` / `completedToolResults`，恢复时由 `applyInteraction` 继续。断点续执行需要的是**另一种数据**：

- 跨进程可读的「已确认结果 → `toolCallId` 映射」；
- 与取消 / 终态条件写协调的 `COMPLETE` 标记；
- 不包含「等待中的人工决定」。

两者混在 `ReActLoop` 会让「挂起」与「中断」两条语义彼此污染。因此：

- `TASK_START` 在 `RunCoordinator.accept()` 成功后（`publishAccepted` 前）写；
- `PRE_TOOL` / `POST_TOOL_RESULT` 在 `ToolExecutor.executePipeline` 的 `tool.execute()` 前后写（只有 `REAL` 路径）；
- `TERMINAL` / `CANCEL` 在 `RunCoordinator.finish()` 与 `cancel()` 写。

`ReActLoop` 零改动，022 语义完全不变。

> **偏差记录（实现期）**：`POST_TOOL_RESULT` 的写入点若放在 `ToolExecutor`，此时 `Session.appendToolResult` 尚未发生（它在 `ReActLoop`）。因此实际实现取「`ToolExecutor` 返回结果后、`ReActLoop` 回填前」——即 `ToolExecutor` 只负责 `PRE_TOOL` 与「结果已确认」的动作状态记录，`POST_TOOL_RESULT` 由 `RunCoordinator.emit` 在 `TOOL_FINISHED` 事件时触发（此时 `Session` 已回填，且与事件顺序一致）。详见 plan 修订与 acceptance-report 的偏差章节。

## R-2 异步写入、错误隔离、不拖慢主路径

- `RunCheckpointService` 持一个**专用虚拟线程执行器**（`Executors.newVirtualThreadPerTaskExecutor()`），**不注册 `TaskDecorator`**（AGENTS §5.2 第一坑）。
- 提交时用 `RuntimeContextSnapshot.capture()` 抓上下文，工作线程 `openInCurrentThread()` 安装，`finally` 恢复。
- 每次 `append` 用 `TransactionTemplate` 开短事务（与 `JpaSessionTodoStore` 同一先例）；异常只记日志，返回 `false`。
- 主路径不 `get()` 异步结果——**fire-and-forget**；需要「保存成功与否」的地方（取消提示）用 `Future` 的 `isDone + get` 带**有界超时**（≤ 500ms）判定，超时按「未知 / 未保存」提示。

## R-3 版本与 COMPLETE 语义

- `version = max(version) + 1`，在同一事务内 `select max` → `insert`；`(run_id, version)` 唯一约束兜底并发。
- `append(..., status=RUNNING)` 前先查最新快照：`status=COMPLETE` → 直接返回 `false`（不写库）。
- 终态 / 取消的 `append` 固定写 `status=COMPLETE`；同一 run 至多一条 `COMPLETE`（由前置查询保证，第二写会被拒绝）。
- 「旧 `RUNNING` 延迟写入」的测试：先写 `COMPLETE`，再写 `RUNNING`，断言后者返回 `false` 且库中最新仍是 `COMPLETE`。

## R-4 恢复路径不重建 ReAct

`AgentService` 新增 `resumeFromCheckpoint`，内部复用 `runLocked` 的**同一套锁 / 刷新 / ProfileContext / TraceContext**，只把 `ReActLoop.runWithReason(session, userMessage, profile)` 换成新增的 `ReActLoop.resumeFromHistory(session, profile, resumePrompt)`：

```java
// ReActLoop
public ReActOutcome.Finished resumeFromHistory(Session session, Profile profile, String resumeNote) {
  // 不 append 用户消息；历史里已有该 USER 与其后的工具配对。
  return runIterationsFromHistory(session, profile, resumeNote);
}
```

`resumeNote` 作为一条**系统提示**（不进 `Session.messages`）交给 `PromptBuilder` 的可选提示段——若 `PromptBuilder` 当前无此入口，则退化为「不注入任何提示，直接让模型从历史续跑」，并在 acceptance-report 记录该取舍。

## R-5 `resumePrompt` 的来源

快照只存用户消息摘要（长度 + SHA-256 + 首 32 字符脱敏预览），**不存原文**。恢复时从 `Session.messages()` 按 `role=USER` 倒序取最后一条 `content` 作为 `userMessage`。找不到 → 拒绝恢复（`RESUME_NO_USER_MESSAGE`）。这条路径纯读会话，不需要用户重新输入。

## R-6 预算不重置

- 快照 `remainingActiveBudgetMs` 取 `RunCoordinator.remainingActiveBudgetMs(runId)`；重启后内存态缺失时用 `runs.deadline_at - 中断时刻` 回落。
- 恢复受理时 `RunCoordinator` 新增重载 `accept(request, explicitRunId, Long remainingBudgetMs)`：`ActiveRun.activeBudgetMs = remainingBudgetMs`（而不是 `budgetSpan(record)` 的默认 60 秒）。
- 测试：中断时剩余 42000ms，恢复后 `RunContext.activeBudgetMs() == 42000`，且 40 秒后 sweep 收成 `TIMED_OUT`（而不是重新给满 60 秒）。

## R-7 启动对账

`JpaRunStore.reconcileOrphanedRuns` 当前一次性把所有 `ACCEPTED` / `RUNNING` 收成 `FAILED`。改为：

```java
for (RunEntity row : rows) {
  Optional<RunCheckpoint> latest = checkpointStore.findLatestByRunId(row.getRunId());
  boolean recoverable = latest
      .map(cp -> cp.status() == CheckpointStatus.RUNNING)
      .orElse(false);
  row.setStatus(FAILED);
  row.setTerminalReason(reason);
  row.setErrorMessage(recoverable ? "RECOVERABLE=UNKNOWN" : errorMessage);
  ...
}
```

`RunStore` 接口**不改**：快照查询走 `RunCheckpointStore`，由 `JpaRunStore` 构造注入（可为 `null`，测试替身零破坏）。

## R-8 Web 只读端点

- `GET /api/v1/runs/{runId}/checkpoints/latest` → `RunCheckpointView`（含 payload 的 `progress` 与 `pendingVerification` 摘要）。
- `GET /api/v1/sessions/{sessionId}/resumable-runs` → `List<ResumableRunView>`，按最新快照 `created_at DESC` 排序。
- 复用 `AccessAuthorizer.requireAuthenticated` + `requireRunAccess(READ)` / `requireSessionAccess(READ)`；未认证 401、越权 403、不存在 404（`ResourceNotFoundException`）。
- 只读：**不提供** Web 恢复动作端点（恢复是 CLI 显式动作，见 spec C-6）。

## R-9 payload 大小与截断

`payload_json` 单条目标 ≤ 32 KiB：

- `pendingToolCalls[].argumentsSummary` 直接复用 048 `ToolAuditArgumentMinimizer.minimize`（已经是最小化形态，通常 < 1 KiB）；
- `confirmedResults[].resultSummary` 取 `SensitiveDataSanitizer.summarizeToolResult(...).summary()`（已有 ≤ 200 字符上限）；
- `todos` 按 024 的 `content / status / activeForm` 原样（列表通常 < 20 项）；
- 超限时**截断 `confirmedResults` 的较早条目**（只保留最近 20 条）并加 `truncated=true`，**绝不截断 `toolActions`**（恢复安全依赖它）。

## R-10 测试策略（无 key）

| 层次 | 用例 | 关键断言 |
| --- | --- | --- |
| core 单元 | `RunCheckpointServiceTest` | 版本单调、`COMPLETE` 后拒绝 `RUNNING`、异步失败隔离 |
| core 单元 | `RunCheckpointCollectorTest` | payload 脱敏（假 token 不出现）、`toolActions` 的 `sideEffect` / `outcome` 正确 |
| core 单元 | `ReActLoop.resumeFromHistory` | 不重复 append 用户消息、不重放已回填工具 |
| storage 集成 | `RunCheckpointMigrationAndStoreTest` | 真 SQLite + 真 Flyway V22；`(run_id, version)` 唯一；`findResumable` 排序 |
| storage 静态 | `RunCheckpointMigrationAndStoreTest#dualTrackMigrationsPresent` | 两轨 V22 均含建表与唯一索引 |
| boot 集成 | `RunCheckpointResumeIT`（两个独立上下文模拟重启） | 「读→改→跑测试」在改完后中断 → 重启 → `--resume` → 文件只写一次、测试一次、预算未重置 |
| boot 集成 | `RunCheckpointCancelIT` | 取消后 `COMPLETE / CANCELLED`、`UNKNOWN` 标记、旧 `RUNNING` 不覆盖、保存失败提示 |
| web 集成 | `RunCheckpointApiControllerTest` | 401 / 403 / 404；`resumable-runs` 排序 |
| cli 单元 | `RunCommandResumeTest` | `--resume` 与 `--message` / `--stdin` 互斥；无快照时退出码 2 |

## R-11 零新依赖

只用既有：Jackson（core 已有传递依赖）、Spring Data JPA（storage）、`java.util.concurrent`（虚拟线程执行器）。**不引入**任何快照 / 序列化新库。
