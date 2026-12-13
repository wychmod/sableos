# Tasks — 普通任务的断点续执行（057-run-checkpoint-resume）

**Status**: 已完成

> 按 [spec.md](./spec.md) 的 FR-001 ~ FR-018 拆分。[plan.md](./plan.md) 给出数据模型与恢复机制、
> [research.md](./research.md) 给出取舍。三个用户故事共享同一张 `run_checkpoints` 表与同一个
> `RunCheckpointService`，因此按 US1（写入与恢复主干）→ US2（取消）→ US3（只读入口）串行推进；
> 每步都能单独跑 `mvn -B -pl sableos-core,sableos-storage test -Dtest='RunCheckpoint*'`。

## 1. 开工与基线（H0）

- [x] T001 核对基线：本分支提交 `9f7d560`，现行迁移最高 V20（无 V21）；`runs` 表 / `RunStore` /
      `JpaRunStore.reconcileOrphanedRuns`（`JpaRunStore:85`）/ `RunCoordinator` / `ToolExecutor.executePipeline`
      / `AgentService`（`process`、`runLocked`、`resume`）/ `SessionTodoStore`（024）/ `TaskWorkspaceContext`（025）
      / 048 `ToolAuditArgumentMinimizer` 的口径。确认 **V22 归本 feature**、**零新依赖**、**frontend 零改动**。
- [x] T002 记录基线测试数（按 `target/surefire-reports/TEST-*.xml` 的 `tests` 累计 + Failsafe），作为验收下限。

## 2. 数据模型与迁移（阻塞后续全部任务）

- [x] T003 [P] `sableos-storage/src/main/resources/db/migration/sqlite/V22__run_checkpoints.sql`：
      建 `run_checkpoints`（`checkpoint_id` PK / `run_id` / `session_id` / `version` / `kind` / `status` /
      `terminal_phase` / `payload_json` / `created_at`），唯一索引 `(run_id, version)`，
      普通索引 `(session_id, created_at DESC)` / `(run_id, version DESC)` / `(run_id, created_at DESC)`。
- [x] T004 [P] `sableos-storage/src/main/resources/db/migration/postgresql/V22__run_checkpoints.sql`：与 T003 同语义，
      `VARCHAR` / `BIGINT` / `TIMESTAMPTZ` 方言改写。
- [x] T005 `sableos-core/.../checkpoint/` 新增领域枚举与 record：`CheckpointKind`、`CheckpointStatus`、
      `CheckpointTerminalPhase`、`ToolActionSideEffect`（`NONE` / `FILE_WRITE` / `NOTIFY` / `SHELL` / `UNKNOWN`）、
      `ToolActionOutcome`（`CONFIRMED` / `UNKNOWN`）、`ToolActionState`、`CheckpointPayload`、`RunCheckpoint`、
      `ResumableRun`。`CheckpointPayload` 用紧凑构造器做 `List.copyOf` 与字段长度上限。
- [x] T006 `sableos-core/.../checkpoint/RunCheckpointStore.java`（端口）：
      `append(RunCheckpoint)` / `findLatestByRunId(String)` / `findResumableBySessionId(String)`。
      `append` 返回 `boolean`（是否真正写入；`COMPLETE` 后的 `RUNNING` 返回 `false`）。
- [x] T007 `sableos-storage/.../checkpoint/RunCheckpointEntity.java` + `RunCheckpointRepository.java` +
      `JpaRunCheckpointStore.java`：
      - `append` 在 `TransactionTemplate` 内先 `select max(version)`，再插入；先读最新 `status`，`COMPLETE` 时拒绝 `RUNNING`；
      - `(run_id, version)` 冲突按既有先例重试一次（换新事务重读）；
      - `findLatestByRunId` 按 `version DESC` 取第一条；`findResumableBySessionId` 按 `created_at DESC` 去重到每个 run 的最新快照。

## 3. US1 — 快照写入与恢复主干（P1，FR-001 ~ FR-010、FR-017）

- [x] T008 [US1] `sableos-core/.../checkpoint/RunCheckpointCollector.java`：从 `Session` / `SessionTodoStore` /
      `RunContext` / `TaskWorkspaceContext` / `SuspendedRunState` 采集 `CheckpointPayload`：
      - 原任务：长度 + SHA-256 + 前 32 字符经 `SensitiveDataSanitizer` 的预览（**绝不存原文**）；
      - 待办：`SessionTodoStore.get(sessionId)` 原样映射；
      - 待处理调用：`toolCallId` / `toolName` / `ToolAuditArgumentMinimizer.minimize(...)`；
      - 已确认结果：`SensitiveDataSanitizer.summarizeToolResult(...).summary()`，只保留最近 20 条；
      - 剩余预算：`RunCoordinator.remainingActiveBudgetMs(runId)`；
      - `workspaceId`、`approvalBinding` 摘要（有则带，无则 null）。
- [x] T009 [US1] `sableos-core/.../checkpoint/RunCheckpointService.java`：异步写入编排（虚拟线程执行器，
      **不注册 `TaskDecorator`**，用 `RuntimeContextSnapshot` 显式传播），提供
      `taskStarted / preTool / postToolResult / terminal / cancelled` 五个入口 + `isConfirmed(runId, toolCallId)`；
      所有入口吞掉异常只记日志，返回 `boolean`。
- [x] T010 [US1] `RunCoordinator` 接入：
      - `accept(request, explicitRunId, remainingBudgetMs)` 新增重载；`activate` 后写 `TASK_START`；
      - `finish(...)` 赢得唯一终态后写 `TERMINAL`（`terminal_phase` 按 `RunStatus` 映射）；
      - 保持既有 `accept(request)` / `accept(request, runId)` 签名零破坏（内部委托新重载）。
- [x] T011 [US1] `ToolExecutor` 接入：在 `evaluatePreExecutionGuard` 通过之后、`tool.execute()` 之前写 `PRE_TOOL`；
      在 `finishExecuted` 里写 `POST_TOOL_RESULT`（带 `toolCallId` / `sideEffect` / `outcome=CONFIRMED`）；
      `ToolExecutor` 构造函数加可选 `RunCheckpointService`（**追加参数 + 旧构造委托**，既有 30+ 测试零改动）。
- [x] T012 [US1] `ToolExecutor` 恢复兜底：`PRE_TOOL` 前若 `RunCheckpointService.isConfirmed(runId, toolCallId)` 为真，
      直接返回 `ToolResult.failure("[[SKIPPED:ALREADY_CONFIRMED]]", false)` 并写审计 `NOT_EXECUTED`，**零次 `execute()`**。
- [x] T013 [US1] `ReActLoop` 新增 `resumeFromHistory(Session, Profile)`：不 `appendUserMessage`，从
      `runIterations(session, profile, 1, List.of(), 0, List.of(), false, newState(profile))` 进入。
- [x] T014 [US1] `AgentService.resumeFromCheckpoint(session, runId)`：读最新快照 → `ResumePreflight.check` →
      取会话中最后一条 USER 消息 → 复用同一套锁 / 刷新 / `ProfileContext` / `TraceContext` → `resumeFromHistory`。
- [x] T015 [US1] `ResumePreflight` SPI + `DefaultResumePreflight`（058 预留，默认全部通过；返回
      `ResumeDecision(pass, reasonCode, pendingCount)`）。
- [x] T016 [US1] 测试 `RunCheckpointServiceTest`（版本单调 / `COMPLETE` 后拒绝 `RUNNING` / 异步失败隔离 /
      `isConfirmed` 命中）。
- [x] T017 [US1] 测试 `RunCheckpointCollectorTest`（假 token `sk-test-SECRET-123` 不出现在 `payload_json` 任何字段；
      `toolActions` 的 `sideEffect` / `outcome` 正确；待办原样）。
- [x] T018 [US1] 测试 `RunCheckpointMigrationAndStoreTest`（真 SQLite + 真 Flyway V22）：建表 / 唯一索引 /
      `findLatestByRunId` / `findResumableBySessionId` 排序 / 双轨脚本静态核对。
- [x] T019 [US1] 集成测试 `RunCheckpointResumeIT`（两个独立 Spring 上下文 + 真 SQLite + Mock provider）：
      「读 → 改 → 跑测试」在改完后中断 → 重启 → 恢复 → 断言目标文件只写一次、测试命令只执行一次、预算未重置。
- [x] T020 [US1] 测试普通「继续」仍走新一轮对话（同一 `RunCheckpointResumeIT` 加 `<em>continueStartsNewDialog</em>`）：
      发送「继续」后新 `runId`、不触发恢复入口。

## 4. US2 — 取消时保存最后一份完整快照（P2，FR-011 ~ FR-014）

- [x] T021 [US2] `RunCoordinator.cancel` 路径：终态迁移成功后写 `CANCEL` 快照（`status=COMPLETE`、
      `terminal_phase=CANCELLED`），并把有 `PRE_TOOL` 但无 `POST_TOOL_RESULT` 的调用标 `outcome=UNKNOWN`。
- [x] T022 [US2] 子任务停止：取消时遍历 `RunStore.findByParentRunId`（若接口无此方法则在 `JpaRunStore` 内加只读查询）
      逐一 `cancel`；失败只记日志。
- [x] T023 [US2] 取消提示分两路：`RunCoordinator.CancelOutcome` 追加 `progressSaved` 字段
      （`Boolean`，`null` 表未知）；CLI / Web 各自渲染「任务已取消」与「进度已保存 / 未保存 / 未知」。
- [x] T024 [US2] 测试 `RunCheckpointCancelTest`（core）：正常取消 → `COMPLETE / CANCELLED`；旧 `RUNNING` 延迟写入被拒；
      `UNKNOWN` 标记正确；保存失败时 `progressSaved=false`。
- [x] T025 [US2] 集成测试 `RunCheckpointCancelIT`（真 SQLite）：强制退出（只留 `RUNNING` 快照）→ 重启 →
      对账后有 `RECOVERABLE=UNKNOWN` 且快照仍在。

## 5. US3 — 只读恢复入口（P3，FR-015、FR-016、FR-018）

- [x] T026 [US3] `GET /api/v1/runs/{runId}/checkpoints/latest`：`RunApiController` 新增方法 + `RunCheckpointView` DTO；
      未认证 401 / 越权 403 / 不存在 404；无快照返回 404 加稳定原因。
- [x] T027 [US3] `GET /api/v1/sessions/{sessionId}/resumable-runs`：新增方法 + `ResumableRunView` DTO，
      按最新快照倒序；会话不存在 404。
- [x] T028 [US3] `JpaRunStore.reconcileOrphanedRuns` 改为按最新快照区分：`COMPLETE` → 既有语义；
      `RUNNING` → 收成 `FAILED` 且 `errorMessage="RECOVERABLE=UNKNOWN"`，快照保留；无快照 → 既有语义。
- [x] T029 [US3] CLI `sableos run --resume <runId>`：`RunCommand` 新增 `--resume`，与 `--message` / `--stdin` 互斥；
      新增 `ResumeRunService`（core 端口）+ CLI 适配，复用 `SingleRunService` 的会话 / 事件 / 退出码口径。
- [x] T030 [US3] 测试 `RunCommandResumeTest`：互斥校验、无快照退出码 2、恢复成功后走 CHECKPOINT_RESUMED 诊断行（stderr）。
- [x] T031 [US3] 测试 `RunCheckpointApiControllerTest`：401 / 403 / 404、`resumable-runs` 排序、无快照行为。

## 6. 装配与验收（H6）

- [x] T032 `sableos-boot/.../checkpoint/CheckpointConfiguration.java`：装配 `RunCheckpointService`、
      `RunCheckpointStore`（`JpaRunCheckpointStore`）、异步执行器；`RunCoordinator` 与 `ToolExecutor` 注入。
- [x] T033 `RunConfiguration.agentService` / `singleRunService` 补 `ResumeRunService` 与 `ResumePreflight`。
- [x] T034 `mvn spotless:apply`；`mvn -q -B verify -Dowasp.skip=true` 全绿，测试数 ≥ 基线（本分支实测基线 **1916** Surefire + 8 Failsafe；任务书的 1901 是 052 合入前的数字）。
      按 `target/surefire-reports/TEST-*.xml` 汇总。
- [x] T035 产出 `acceptance-report.md`：结论、四件产物、用例数（Surefire / Failsafe）、命令与结果、
      与 spec 的偏差、已知遗留。
- [x] T036 交回协调者：`docs/reports/SableOS-阶段一待办与-PRD-核查.md` §6.12 的勾选与落点、`AGENTS.md` §10
      由**协调者统一更新**（本任务不改这两处，避免并行分支冲突）。

## 完成判据

- 「读 → 改 → 跑测试」中断恢复后：文件只写一次、测试实际执行一次、预算未重置（T019）；
- 取消后最后一份快照 `status=COMPLETE / terminal_phase=CANCELLED`，无法确认的在外副作用全标 `UNKNOWN`（T024）；
- 旧 `RUNNING` 快照 0 例覆盖最终快照（T024）；
- 普通「继续」0 例触发恢复、已完成任务 0 例自动重跑（T020）；
- V22 双轨迁移在真 SQLite + 真 Flyway 上从零执行成功，PG 脚本静态核对通过（T018）；
- `mvn -q -B verify -Dowasp.skip=true` 全绿，测试数 ≥ 1901（T034）；
- **零新增依赖**；不修改 `AGENTS.md`、`docs/reports/`、`static/admin/**`、`sableos-web/src/main/frontend/`。
