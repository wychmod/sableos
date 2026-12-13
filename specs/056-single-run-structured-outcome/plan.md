# Implementation Plan: 单次运行区分正常完成 / 部分完成 / 提前停止（显式新版输出）

**Branch**: `wychmod/spec-056` | **Date**: 2026-12-13 | **Spec**: [spec.md](./spec.md)

**Input**: Feature specification from `/specs/056-single-run-structured-outcome/spec.md`

## Summary

零状态机改动、零迁移，四层各司其职：

1. **core（派生态与推导）**：`com.sableos.core.run` 新增
   `SingleRunOutcome`（六值枚举）、`SingleRunTaskSource`、`SingleRunSubtaskState`、
   `SingleRunIncompleteCode`、`SingleRunIncompleteReason`、`SingleRunOutcomeDetail`、
   `SingleRunOutcomeResolver`（读 `SessionTodoStore` + 脱敏，可空存储）。
   `SingleRunOutputFormat` 增 `JSON_V2("json2")` / `JSONL_V2("jsonl2")`，`cliValue` 改为显式字段。
   `SingleRunRequest` 增 `Boolean exitOnPartial`（保留 7 参兼容构造）；
   `SingleRunOutput` 增 `SingleRunOutcomeDetail outcome`（第 16 分量，保留 12/13/14/15 参兼容构造）；
   `DefaultSingleRunService` 增可选 `SessionTodoStore`、在 `toOutput` 推导 outcome、按 `exitOnPartial` 覆盖退出码、
   v2 JSONL 在唯一 `RUN_TERMINAL` 的 payload 追加 `outcome`。
   `SingleRunExitCode` 增 `PARTIAL(3)`（`fromStatus` 不变）。
2. **CLI（显式选择）**：`RunCommand` 接受 `--output json2|jsonl2` 与 `--exit-on-partial`；
   阶段 A 拒绝「`--exit-on-partial` + 旧格式」；格式描述与错误文案更新。
3. **输出（旧契约不变）**：`SingleRunOutputWriter` 只对 `JSON_V2` 追加第 14 字段 `outcome`；
   旧 `json` / `jsonl` / `text` 的字节与事件完全不变。

## Technical Context

**Language/Version**: JDK 21；无前端改动。

**Primary Dependencies**: 零新增第三方依赖（全部为既有 Jackson / AssertJ）。

**Storage**: **零新增表、零新增 Flyway 迁移**（当前最高 V20）。任务来源为既有 024 `session_todos`（只读）。

**Testing**: JUnit 5 + AssertJ。core：`SingleRunOutcomeTest`、`SingleRunOutcomeResolverTest`、
`DefaultSingleRunServiceTest` 追加；cli：`SingleRunOutputWriterTest` 追加、`RunCommandTest` 追加。

**Target Platform**: 与既有 CLI 相同的单机与 CI。

**Project Type**: Maven 多模块单体（9 模块，不新增模块）。

**Performance Goals**: 每次已受理且状态为 `COMPLETED` / `PARTIAL` 的运行多一次按主键的 `session_todos` 读；
其余状态不读。列表有界（前 50 条），无 N+1。

**Constraints**:

- **不新增运行状态**：`RunStatus` 与 `RunCoordinator` 零改动；`SingleRunOutcome` 是纯派生视图。
- **旧输出零破坏**：`json` 仍 13 字段、`jsonl` 仍唯一终态且 payload 键不变、`text` 仍只有正文。
- **不占用 `INPUT_ERROR=2`**：`PARTIAL` 只在 `--exit-on-partial` + v2 时返回 `3`。
- **取消 / 超时优先**：`CANCELLED` / `TIMED_OUT` 不读待办、不被改写。
- 无跨线程：全部在同一次调用栈内完成，不新增线程 / `TaskDecorator` / 上下文快照。
- 模块方向：`core` 定义全部类型，cli / boot 只消费；无新 `core → *` 边。

**Scale/Scope**: 6 个新 core 类型（3 个枚举 + 2 个 record + 1 个解析器）、2 个既有枚举扩展、3 个既有 record 扩展。

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-check after Phase 1 design.*

| 原则 | 判定 | 依据 |
| --- | --- | --- |
| I. JDK 21 + Boot 3.x 单体 | ✅ PASS | 不新增模块与依赖，只用 record / enum |
| II. 自实现 ReAct 循环 | ✅ PASS | 不触碰 `ReActLoop`，`MAX_ITERATIONS` / `REPEATED_FAILURE` 只读既有 035 终态原因 |
| III. Spring AI 只用一半 | ✅ PASS | 不引入任何 Spring AI Agent / tool 自动执行 |
| IV. Provider 显式映射 | ✅ PASS | 不涉及 Provider |
| V. Tool 单模块 + Agent 目录归 core | ✅ PASS | 不触碰 tool 模块与 Agent 加载 |
| VI. 审计 day one 落库 | ✅ PASS | 不新增审计写入；只读既有 `session_todos` 与既有终态视图 |
| VII. Sandbox 接口先行 | ✅ PASS | 不涉及文件读写 / 网络 / 命令 |
| VIII. 范围收敛 | ✅ PASS | 只是单次运行结果的视图扩展，不新增治理面 |
| IX. 每个 US 可演示 | ✅ PASS | US1~US3 由 core / cli 单测演示，US4 由退出码矩阵演示 |

**Verdict**: **PASS**（无宪章违例，无需豁免）。

## Project Structure

### Documentation (this feature)

```text
specs/056-single-run-structured-outcome/
├── spec.md              # 本特性规格（含 Clarifications）
├── plan.md              # 本文件
├── tasks.md             # 任务与勾选
└── acceptance-report.md # 验收结论、用例数、命令与结果
```

### Source Code (repository root)

```text
sableos-core/src/main/java/com/sableos/core/run/
├── SingleRunOutcome.java             # 新增：COMPLETED / PARTIAL / CANCELLED / TIMED_OUT / FAILED / REJECTED（派生态）
├── SingleRunTaskSource.java          # 新增：SESSION_TODOS / NOT_AVAILABLE / NOT_CHECKED
├── SingleRunSubtaskState.java        # 新增：v1 只有 NOT_APPLICABLE（023 同步语义的显式结论）
├── SingleRunIncompleteCode.java      # 新增：MAX_ITERATIONS / REPEATED_FAILURE / SESSION_TODO_INCOMPLETE
├── SingleRunIncompleteReason.java    # 新增：code / message / relatedTaskIds
├── SingleRunOutcomeDetail.java       # 新增：outcome / stopReason / completed / taskSource / subtasks / reasons / partial
├── SingleRunOutcomeResolver.java     # 新增：读 session_todos（可空）+ 脱敏 + 有界 + 推导 completed
├── SingleRunOutputFormat.java        # 修改：新增 JSON_V2("json2") / JSONL_V2("jsonl2")，cliValue 显式化
├── SingleRunRequest.java             # 修改：新增 Boolean exitOnPartial（保留 7 参兼容构造）
├── SingleRunOutput.java              # 修改：新增 outcome 分量（第 16 项，保留 12/13/14/15 参兼容构造）
├── SingleRunExitCode.java            # 修改：新增 PARTIAL(3)；fromStatus 不变
└── DefaultSingleRunService.java      # 修改：可选 SessionTodoStore；toOutput 推导 outcome；v2 退出码与 JSONL payload

sableos-boot/src/main/java/com/sableos/boot/agent/AgentConfiguration.java
                                      # 修改：singleRunService 注入 ObjectProvider<SessionTodoStore>

sableos-cli/src/main/java/com/sableos/cli/command/RunCommand.java
                                      # 修改：--output json2|jsonl2、--exit-on-partial、阶段 A 组合校验、文案

sableos-cli/src/main/java/com/sableos/cli/run/SingleRunOutputWriter.java
                                      # 修改：JSON_V2 在旧 13 字段后追加 outcome；旧格式分支不动
```

**Structure Decision**: 沿用 033/035/055 的既有分层——结果模型在 `com.sableos.core.run`，格式化在
`sableos-cli/.../cli/run`，装配在 boot 的 `AgentConfiguration`。不新增模块，不新增包。

## Design Decisions

### D-1 派生态而不是新状态

`SingleRunOutcome.from(RunStatus, String terminalReason)` 是唯一的推导入口：

```text
COMPLETED + terminalReason=COMPLETED        -> COMPLETED
COMPLETED + terminalReason=MAX_ITERATIONS   -> PARTIAL
COMPLETED + terminalReason=REPEATED_FAILURE -> PARTIAL
CANCELLED / TIMED_OUT / FAILED              -> 同名
其它（ACCEPTED/RUNNING/WAITING_INPUT/null） -> FAILED（不伪造「进行中」的终态结果）
前置拒绝（status=REJECTED，非 RunStatus）    -> REJECTED
```

`STOPPED` 不引入：没有对应状态机，造出来必然与 `RunStatus` 不一致。

### D-2 `completed` 是「任务完成」，不是「运行结束」

`completed = (outcome == COMPLETED) && incompleteReasons 中没有 SESSION_TODO_INCOMPLETE`。
于是「模型声称完成但待办仍有 pending」= `outcome=COMPLETED` + `completed=false`，脚本读两个字段即可判定。

### D-3 任务来源与读取边界

- `COMPLETED` / `PARTIAL`：按 `sessionId` 读一次 `SessionTodoStore.get`，只取 `pending` / `in_progress`。
- `CANCELLED` / `TIMED_OUT` / `FAILED` / `REJECTED`：**不读**，`taskSource=NOT_CHECKED`，不给未完成原因。
- 存储未装配或抛异常：`taskSource=NOT_AVAILABLE`，不产生原因，不改变 `outcome` 与 `completed`。
- 每条待办原因 `relatedTaskIds = [todo:<1 起序号>]`（清单无稳定 ID，序号是终端快照内的稳定引用），
  `message` = 脱敏 + CRLF 净化后的「待办未完成：<content>（<status>）」。
- 最多 50 条；超出在最后追加一条 `NOT_LISTED` 提示（不静默丢信息）。

### D-4 v2 输出的形状

JSON v2（字段顺序固定）：

```text
status, exitCode, agent, runId, sessionId, traceId, reply, error, usage, summary,
durationMs, partialOutputIncomplete, finishedAt, outcome
```

`outcome` 对象：

```text
outcome, stopReason, completed, taskSource, subtasks, incompleteReasons[], partialOutputIncomplete
```

JSONL v2：事件集合与顺序不变，只有唯一 `RUN_TERMINAL` 的 `payload` 末尾追加 `outcome` 键。
旧 JSONL 保持旧 payload 键集合（由 `DefaultSingleRunService.enrich` 按 `format.isVersion2()` 分支）。

### D-5 退出码

```text
旧格式：COMPLETED=0 / FAILED=1 / INPUT_ERROR=2 / TIMED_OUT=124 / CANCELLED=130（不变）
v2 默认：PARTIAL=0（脚本读 outcome）
v2 + --exit-on-partial：PARTIAL=3；其它取值同上
```

`exitCode` 字段与实际进程退出码同源（都取自 `SingleRunOutput.exitCode`），不存在「JSON 说 0、进程返回 3」。

## Complexity Tracking

无宪章违例，无需记录。
