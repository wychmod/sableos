# 实现计划 — 普通任务的断点续执行（057-run-checkpoint-resume）

**Branch**: `wychmod/spec-057` | **Date**: 2026-12-13 | **Spec**: [spec.md](./spec.md)

**Input**: Feature specification from `/specs/057-run-checkpoint-resume/spec.md`

## Summary

在 018 运行模型之上新增**带版本的运行快照表 `run_checkpoints`（Flyway V22，双轨）**，由新增的 `RunCheckpointService`（core 端口 + storage JPA 适配器）在 `TASK_START` / `PRE_TOOL` / `POST_TOOL_RESULT` / `TERMINAL` / `CANCEL` 五处写入脱敏快照；取消与终态写最后一份 `COMPLETE` 快照，并把无法确认的在外副作用标 `UNKNOWN`。启动对账按「最新快照是否 `COMPLETE`」区分恢复策略，只有 `RUNNING` 快照的 run 保留快照、标 `RECOVERABLE=UNKNOWN`。恢复入口：CLI `sableos run --resume <runId>`（经 058 SPI，默认全部通过）复用 `AgentService` 的 `runLocked` 链路续跑，**不重放已确认工具调用、不重置预算**；Web 侧只提供两个只读端点（最新快照 / 可恢复列表）。

## Technical Context

**Language/Version**: JDK 21（Maven 多模块，Spring Boot 3.5.16）

**Primary Dependencies**: Spring Boot 3.x、Spring Data JPA、Flyway、Picocli（CLI）、Jackson；**零新增依赖**

**Storage**: SQLite（默认）与 PostgreSQL（部署档）双轨 Flyway；本 feature 新增 **V22**

**Testing**: JUnit 5 + AssertJ + Mockito（Surefire）+ 多上下文 Flyway 集成用例；无 key、无外网

**Target Platform**: 单实例服务端（重启恢复）；单二进制 fat JAR

**Project Type**: Maven 多模块单体（core / storage / web / cli / boot / channel-cli / tool / provider / memory）

**Performance Goals**: 快照写入**异步、虚拟线程、独立事务**，主路径不等待；单次快照写入 ≤ 一次 INSERT

**Constraints**: 禁止 `synchronized` 包裹阻塞调用（用 `ReentrantLock`）；跨线程只用 `RuntimeContextSnapshot`；禁止 `InheritableThreadLocal`；禁止第二个 `TaskDecorator`；不改 `TraceIds` 抑制；CRLF 净化保持 `replaceAll("[\r\n]", "_")` 字面量；信封 5 字段不动；`ddl-auto` 不改结构

**Scale/Scope**: 单实例；一次运行最多数十个快照；`payload_json` 单条 ≤ 32 KiB（超限截断摘要而非原文）

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-check after Phase 1 design.*

| 原则 / 约束 | 本 feature 的落点 | 结论 |
| --- | --- | --- |
| I. JDK 21 + Boot 3.x 单体 | 只用 JDK 21 API（虚拟线程、record、`ThreadLocal`），零新依赖 | ✅ |
| II. 自实现 ReAct | 恢复复用 `AgentService` + `ReActLoop`，不引入任何 Spring AI Agent 抽象 | ✅ |
| III. Spring AI 只用一半 | 不触碰 Provider 层；不启用自动 tool 执行 | ✅ |
| IV. Provider 显式映射 | 不涉及 | ✅ |
| V. Tool 三档且单模块 | 不新增工具模块；快照服务在 core，JPA 适配在 storage | ✅ |
| VI. 审计 day one 落库 | 快照本身是新增的持久化记录；不替代 `tool_invocations` / `llm_calls` | ✅ |
| VII. Sandbox 接口先行 | 快照写入不绕过沙箱；参数摘要复用 048 最小化 | ✅ |
| VIII. 范围收敛 | 只做普通任务断点续执行；不做跨实例 / 多租户恢复 | ✅ |
| IX. 每 story 可演示 | 三个 user story 各有独立可跑用例（见 tasks） | ✅ |
| §5.1 表结构唯一权威 = Flyway 双轨 | V22 双轨脚本；`ddl-auto: none` | ✅ |
| §5.2 禁 `synchronized` 阻塞调用 | 快照写入用虚拟线程执行器；协调器内锁用 `ReentrantLock` | ✅ |
| §5.2 禁 `InheritableThreadLocal` / 第二个 `TaskDecorator` | 快照任务用 `RuntimeContextSnapshot` 显式传播，不注册第二个 `TaskDecorator` | ✅ |
| §5.2 traceId 用 `TraceIds` | 快照只读 `TraceContext.traceId()`，不生成新 id | ✅ |
| §5.3 信封 5 字段 | 新增两个只读端点均返回既有 `ApiResponse` | ✅ |
| §10-C 硬约定（021/022/025/027） | 恢复不重放已确认调用；不伪造工具结果；预算不重置 | ✅ |

**结论**：无违反项，`Complexity Tracking` 留空。

## Project Structure

### Documentation (this feature)

```text
specs/057-run-checkpoint-resume/
├── spec.md              # 本 feature 规格（含 Clarifications）
├── plan.md              # 本文件
├── tasks.md             # 任务拆分与勾选
└── acceptance-report.md # 验收报告（实现完成后）
```

### Source Code (repository root)

```text
sableos-core/src/main/java/com/sableos/core/
├── checkpoint/                                  # 新增：快照领域模型与端口
│   ├── RunCheckpoint.java                       # record：checkpointId / runId / sessionId / version / kind / status / terminalPhase / payloadJson / createdAt
│   ├── CheckpointKind.java                      # TASK_START / PRE_TOOL / POST_TOOL_RESULT / TERMINAL / CANCEL
│   ├── CheckpointStatus.java                    # RUNNING / COMPLETE
│   ├── CheckpointTerminalPhase.java             # CANCELLED / FAILED / COMPLETED（可空）
│   ├── CheckpointPayload.java                   # record：原任务摘要 / 消息数 / 待办快照 / 待处理调用 / 已确认结果 / 剩余预算 / workspaceId / approvalBinding 摘要
│   ├── ToolActionState.java                     # record：toolCallId / sideEffect / outcome
│   ├── ToolActionSideEffect.java                # NONE / FILE_WRITE / NOTIFY / SHELL / UNKNOWN
│   ├── ToolActionOutcome.java                   # CONFIRMED / UNKNOWN
│   ├── RunCheckpointStore.java                  # 端口：append / findLatest / findResumable
│   ├── RunCheckpointCollector.java              # 从 Session / SessionTodoStore / RunContext / TaskWorkspaceContext 采集快照内容
│   ├── RunCheckpointService.java                # 编排：异步写入、版本/COMPLETE 前置检查、错误隔离
│   ├── ResumeContext.java                       # 恢复所需的校验结论 + 进度/待核对项
│   ├── ResumePreflight.java                     # SPI：058 预留；默认实现 ReturnAllPass
│   ├── DefaultResumePreflight.java              # 默认「全部通过」实现
│   └── ResumableRun.java                        # record：runId / sessionId / latestVersion / resumable
└── agent/AgentService.java                      # 新增 resumeFromCheckpoint(...)

sableos-storage/src/main/java/com/sableos/storage/checkpoint/
├── RunCheckpointEntity.java                     # run_checkpoints 表映射
├── RunCheckpointRepository.java                 # Spring Data JPA
├── JpaRunCheckpointStore.java                   # append（条件插入）/ findLatest / findResumable
└── DbRunCheckpointCollector.java                # 可选：从 JPA 侧批量读待办与审批摘要（若 core 侧取不到）

sableos-storage/src/main/resources/db/migration/sqlite/V22__run_checkpoints.sql
sableos-storage/src/main/resources/db/migration/postgresql/V22__run_checkpoints.sql

sableos-core/src/main/java/com/sableos/core/tool/ToolExecutor.java   # 在 tool.execute() 前后接入快照（PRE_TOOL / POST_TOOL_RESULT）
sableos-core/src/main/java/com/sableos/core/react/ReActLoop.java     # 不改写入点，不改循环；只在 AgentService 内调用服务
sableos-core/src/main/java/com/sableos/core/run/RunCoordinator.java   # 在 accept 成功后、finish() 终态后、cancel() 路径上注入快照回调
sableos-storage/src/main/java/com/sableos/storage/JpaRunStore.java   # reconcileOrphanedRuns：按最新快照区分
sableos-web/src/main/java/com/sableos/web/api/RunApiController.java  # 两个只读端点 + DTO
sableos-web/src/main/java/com/sableos/web/api/dto/RunCheckpointView.java
sableos-web/src/main/java/com/sableos/web/api/dto/ResumableRunView.java
sableos-cli/src/main/java/com/sableos/cli/command/RunCommand.java    # --resume <runId>
sableos-cli/src/main/java/com/sableos/cli/run/ResumeRunService.java  # 复用 DefaultSingleRunService 的装配，改为从快照恢复
sableos-boot/src/main/java/com/sableos/boot/checkpoint/CheckpointConfiguration.java  # 装配快照服务与异步执行器
sableos-boot/src/main/java/com/sableos/boot/run/RunConfiguration.java                # 把快照服务装进 RunCoordinator
sableos-core/src/main/java/com/sableos/core/run/RunStore.java        # 新增 findRecoverableRunIds（默认空实现，保持旧实现零破坏）
```

**Structure Decision**: 快照领域模型与端口全部在 `sableos-core/checkpoint/`（依赖倒置，storage 只提供 JPA 适配器；与 024/025/028 的「契约在 core、实现 storage、装配 boot」一致）。快照写入点集中在 `RunCoordinator` 与 `ToolExecutor` 两个既有边界，**不新建写入散点**；`ReActLoop` 零改动。

## Phase 0：研究与取舍

见 [research.md](./research.md)，要点：

- **R-1 为什么快照不用 `ReActLoop` 内散点**：`ReActLoop` 已有 022 的 `snapshotState`，但它只用于「主动挂起」；断点续执行需要的是「按调用编号记录已确认结果」的持久化序列，且必须与取消 / 终态条件写协调。写入点收口在 `RunCoordinator`（受理 / 终态 / 取消）与 `ToolExecutor`（工具边界），`ReActLoop` 零改动，避免两套快照语义混在一起。
- **R-2 异步写入与错误隔离**：`RunCheckpointService` 用**独立单线程虚拟线程执行器**（不注册 `TaskDecorator`，用 `RuntimeContextSnapshot` 显式传播），`append` 内部用 `TransactionTemplate` 开短事务；写入异常只记日志，返回 `false`，**绝不**影响主运行。
- **R-3 版本与 COMPLETE 语义**：`append` 先查最新快照，若其 `status=COMPLETE` 则拒绝任何 `RUNNING` 写入；`version` 在**同一事务内**取 `max(version)+1` 并插入，`(run_id, version)` 唯一约束兜底；终态快照固定 `version` 为当前最大 + 1 且 `status=COMPLETE`。
- **R-4 恢复路径不重建 ReAct**：`AgentService.resumeFromCheckpoint` 走与 `runLocked` **同一条链路**，但使用 `ReActLoop.resumeFromHistory`（新增重载：跳过 `appendUserMessage`，进入 `runIterations` 时 `pending=false`），因此已回填的工具结果被 `PromptBuilder` 当作历史工具配对直接发送，**不重放**。
- **R-5 恢复时的 `resumePrompt` 从哪来**：快照只存用户消息摘要，不存原文。恢复用「会话历史里最后一条 USER 消息」重建 `userMessage`（`Session.messages()` 按 `role=USER` 倒序取第一条），若找不到则拒绝恢复（`RESUME_NO_USER_MESSAGE`）。
- **R-6 预算**：快照写 `remainingActiveBudgetMs`；恢复时 `RunCoordinator.prepare` 的 `timeout` 用该值（而不是 `defaultTimeout`），并让 `RunContext.activeBudgetMs` = 原预算 − 已用。
- **R-7 对账**：`JpaRunStore.reconcileOrphanedRuns` 先读快照（`RunCheckpointStore.findLatestByRunId`），最新为 `COMPLETE` 或无快照 → 既有语义；最新为 `RUNNING` → 同收成 `FAILED` 但写 `errorMessage="RECOVERABLE=UNKNOWN"` 并**不删除快照**。
- **R-8 Web 只读端点**：`GET /api/v1/runs/{runId}/checkpoints/latest`、`GET /api/v1/sessions/{sessionId}/resumable-runs`；复用 `AccessAuthorizer`（401/403/404），**不新增写端点**。

## Phase 1：数据模型与契约

### 数据模型（`run_checkpoints`，V22）

| 列 | SQLite | PostgreSQL | 语义 |
| --- | --- | --- | --- |
| `checkpoint_id` | `TEXT PRIMARY KEY` | `VARCHAR(64) PRIMARY KEY` | `ckp_` + 24 hex |
| `run_id` | `TEXT NOT NULL` | `VARCHAR(64) NOT NULL` | 关联 `runs.run_id`（非级联外键） |
| `session_id` | `TEXT NOT NULL` | `VARCHAR(255) NOT NULL` | 冗余存储，便于按会话查可恢复运行 |
| `version` | `INTEGER NOT NULL` | `BIGINT NOT NULL` | 同一 run 内单调递增 |
| `kind` | `TEXT NOT NULL` | `VARCHAR(32) NOT NULL` | `TASK_START` / `PRE_TOOL` / `POST_TOOL_RESULT` / `TERMINAL` / `CANCEL` |
| `status` | `TEXT NOT NULL` | `VARCHAR(16) NOT NULL` | `RUNNING` / `COMPLETE` |
| `terminal_phase` | `TEXT` | `VARCHAR(16)` | `CANCELLED` / `FAILED` / `COMPLETED`，可空 |
| `payload_json` | `TEXT NOT NULL` | `TEXT NOT NULL` | 脱敏快照正文（≤ 32 KiB） |
| `created_at` | `INTEGER NOT NULL` | `TIMESTAMPTZ NOT NULL` | 创建时刻 |

唯一：`(run_id, version)`；索引：`(session_id, created_at DESC)`、`(run_id, version DESC)`、`(run_id, created_at DESC)`。

### `payload_json` 结构（脱敏）

```json
{
  "schemaVersion": 1,
  "originalTask": {
    "length": 42,
    "sha256": "<64 hex>",
    "preview": "<前 32 字符，经 SensitiveDataSanitizer 处理>"
  },
  "messageCount": 5,
  "lastMessageIndex": 4,
  "todos": [{"content": "...", "status": "in_progress", "activeForm": "..."}],
  "pendingToolCalls": [
    {"toolCallId": "call-1", "toolName": "write_file", "argumentsSummary": "<048 minimize 输出>"}
  ],
  "confirmedResults": [
    {"toolCallId": "call-1", "resultSummary": "<≤ 200 字符，经脱敏>"}
  ],
  "toolActions": [
    {"toolCallId": "call-1", "sideEffect": "FILE_WRITE", "outcome": "CONFIRMED"}
  ],
  "remainingActiveBudgetMs": 42000,
  "workspaceId": "ws_xxx" | null,
  "approvalBinding": {"interactionId": "req_x", "logicalTarget": "...", "targetVersion": "args:<hash>"} | null
}
```

## 恢复时只读重放策略（FR-008 的可测机制）

1. `AgentService.resumeFromCheckpoint(sessionId, runId)`：
   - 读最新快照（不存在 → `RESUME_NO_CHECKPOINT`）；
   - 调 `ResumePreflight.check(...)`（默认返回 `pass=true`）；
   - 从 `Session.messages()` 取最后一条 USER 消息作为 `userMessage`（找不到 → `RESUME_NO_USER_MESSAGE`）；
   - 调 `ReActLoop.resumeFromHistory(session, profile, resumePrompt)`：**不 append 用户消息**，直接从 `runIterations(session, profile, 1, List.of(), 0, List.of(), false, newState(profile))` 进入——**等价于正常 `run` 但少了 `appendUserMessage`**，因此模型看到的历史里已有「USER → ASSISTANT(toolCalls) → TOOL(result)」，它会自然地从下一轮继续，而不会重做工具调用。
2. **测试钩子**：`ToolExecutor` 的 `PRE_TOOL` 快照记 `toolCallId`；恢复后若模型**再次**请求同一个已 `CONFIRMED` 的 `toolCallId`（理论不会，但为安全起见），`ToolExecutor` 在 `PRE_TOOL` 快照写入前检查 `RunCheckpointService.isConfirmed(runId, toolCallId)`——命中则**不执行**（返回 `[SKIPPED:ALREADY_CONFIRMED]`），这是「恢复时只读重放」的可测兜底。
3. 测试用「计数工具」断言：`write_file` 的 `execute()` 调用次数在恢复前后**均 1 次**。

## Complexity Tracking

> 无宪章违反项，本表留空。

| Violation | Why Needed | Simpler Alternative Rejected Because |
| --- | --- | --- |
| — | — | — |
