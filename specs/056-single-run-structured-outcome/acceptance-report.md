# 验收报告 — 单次运行区分正常完成 / 部分完成 / 提前停止（056）

**Feature**: `056-single-run-structured-outcome` · **Flyway**: **无新增迁移**（最高仍为 V20） · **验收日期**: 2026-12-13

**分支**: `wychmod/spec-056`（worktree `spec-056`，基于 `wychmod/feat-spec-kit-todo@9f7d560`）

## 1. 交付范围

| 层 | 交付物 |
| --- | --- |
| core（派生态） | `com.sableos.core.run`：`SingleRunOutcome`（六值枚举 + `from(RunStatus, terminalReason)` 唯一推导入口）、`SingleRunTaskSource`、`SingleRunSubtaskState`、`SingleRunIncompleteCode`、`SingleRunIncompleteReason`、`SingleRunOutcomeDetail`、`SingleRunOutcomeResolver`（只读 `session_todos` + 脱敏 + 有界） |
| core（既有类型扩展） | `SingleRunOutputFormat` 增 `JSON_V2("json2")` / `JSONL_V2("jsonl2")` 与 `isVersion2` / `isJsonDocument` / `isJsonLines`，`cliValue` 改为显式字段；`SingleRunRequest` 增 `Boolean exitOnPartial`（保留 6/7 参兼容构造 + `stageOneInputError` 组合校验）；`SingleRunOutput` 增 `SingleRunOutcomeDetail outcome`（第 16 分量，保留 12/13/14/15 参兼容构造）；`SingleRunExitCode` 增 `PARTIAL(3)`（`fromStatus` 不变） |
| core（编排） | `DefaultSingleRunService` 新增 12 参构造（可选 `SessionTodoStore`）；**只有 v2 才推导 outcome**（旧格式零额外 IO）；v2 + `--exit-on-partial` 时 `PARTIAL → 3`；`enrich` 在 v2 的唯一 `RUN_TERMINAL` payload 追加 `outcome` |
| boot | `AgentConfiguration.singleRunService` 注入 `ObjectProvider<SessionTodoStore>` |
| cli | `RunCommand` 接受 `--output json2|jsonl2` 与 `--exit-on-partial`；阶段 A 拒绝「开关 + 旧格式」；`SingleRunOutputWriter` 仅对 `JSON_V2` 追加第 14 字段 |

**零新增第三方依赖、零新增模块、零 Flyway 迁移、零新增运行状态、零新增审计写入。** `ArchitectureTest` 全绿：新增类型全部在
`com.sableos.core.run`，无新的 `core → *` 边。

## 2. 关键口径

### 2.1 派生态，不是新状态

`SingleRunOutcome.from(status, terminalReason)` 是唯一推导入口：

| RunStatus | terminalReason | outcome |
| --- | --- | --- |
| `COMPLETED` | `COMPLETED` / null / 未知 | `COMPLETED` |
| `COMPLETED` | `MAX_ITERATIONS` | `PARTIAL` |
| `COMPLETED` | `REPEATED_FAILURE` | `PARTIAL` |
| `CANCELLED` | `USER_CANCELLED` | `CANCELLED`（即使原因写着 MAX_ITERATIONS 也不改写） |
| `TIMED_OUT` | `DEADLINE_EXCEEDED` | `TIMED_OUT` |
| `FAILED` | 任意 | `FAILED` |
| 非终态 / null | 任意 | `FAILED`（不伪造「进行中」） |
| 前置拒绝（`status=REJECTED`） | `REJECTED` | `REJECTED` |

**不引入 `STOPPED`**：没有状态机支撑，造出来必然与 `RunStatus` 对不上。

### 2.2 `completed` 是「任务完成」，不是「运行结束」

```text
completed = (outcome == COMPLETED) && incompleteReasons 中没有 SESSION_TODO_INCOMPLETE
```

所以「主 Agent 声称完成但待办仍有 `pending` / `in_progress`」= `outcome=COMPLETED` + `completed=false`，
脚本只读这两个字段即可判定，无需搜索中文回答或解析 `stderr`。

### 2.3 任务来源的边界

| 场景 | taskSource | 是否读 `session_todos` |
| --- | --- | --- |
| `COMPLETED` / `PARTIAL`，清单可用 | `SESSION_TODOS` | 是（1 次主键读） |
| `COMPLETED` / `PARTIAL`，存储未装配或读失败 | `NOT_AVAILABLE` | 否 / 读失败降级（不抛） |
| `CANCELLED` / `TIMED_OUT` / `FAILED` / `REJECTED` | `NOT_CHECKED` | **否**（取消 / 超时优先保留状态） |

会话待办没有稳定 ID → `relatedTaskIds = ["todo:<n>"]`（终端快照内 1 起序号）；条目内容写进 `message`
（`SensitiveDataSanitizer` → `replaceAll("[\r\n]", "_")` → 240 字符截断）。未完成项最多列 50 条，超出追加一条
`NOT_LISTED`「另有 N 条未列出」提示。

### 2.4 「主 Agent 声称完成但必要子任务仍在排队」— 与任务书前提的差异

**委派维度不可达。** 023 的 `delegate_task` 是**同步工单**：`DefaultDelegationServiceImpl.dispatch` 经
`runWithPermit → execute → awaitChild` 阻塞等待子运行收敛，父运行返回时该工单必然已终态。`DelegationMode.ASYNC` 虽在策略层
放行，但执行路径仍走同一段同步 `execute`，没有「先返回、后台跑」的分支。因此本版以 `subtasks: "NOT_APPLICABLE"` 显式输出，
**不伪造 `relatedTaskIds`，也不新增工单查询装配**。

**待办维度可达。** 024 `session_todos` 是模型必要任务在终端时刻的持久化表达：`todo_write` 写下的清单在运行结束后仍可只读回看。
本版把「声称完成但清单未做完」实现为 `outcome=COMPLETED` + `completed=false` + `SESSION_TODO_INCOMPLETE` 原因项——
任务书要求的「只读结构化结果就能分辨」由这一条满足。

**已知退化**：清单是「会话当前的」，不按运行过滤（`SessionTodoItem` 无写入时间与运行归属，按运行过滤需新列 = 违反零迁移）。
复用 `--session` 时上一条运行遗留的未完成项会被计入，这与 `read_todos` 口径一致，`taskSource=SESSION_TODOS` 已明示。

### 2.5 输出形状

旧格式（逐字节不变）：

```text
json  : status, exitCode, agent, runId, sessionId, traceId, reply, error, usage, summary,
        durationMs, partialOutputIncomplete, finishedAt                 （13 字段）
jsonl : 事件集合与顺序不变，RUN_TERMINAL payload 键不变（无 outcome）
text  : stdout 只有正文，摘要行与 MAX_ITERATIONS 诊断仍走 stderr
```

v2（显式选择）：

```text
json2 : 旧 13 字段同值同序 + 第 14 字段 outcome
jsonl2: 事件集合与顺序不变，唯一 RUN_TERMINAL 的 payload 追加 outcome
```

`outcome` 对象：

```text
outcome, stopReason, completed, taskSource, subtasks, incompleteReasons[], partialOutputIncomplete
```

### 2.6 退出码

| outcome | 旧格式 / v2 默认 | v2 + `--exit-on-partial` |
| --- | --- | --- |
| `COMPLETED` | 0 | 0 |
| `PARTIAL` | 0 | **3** |
| `FAILED` | 1 | 1 |
| `REJECTED` | 2 | 2 |
| `TIMED_OUT` | 124 | 124 |
| `CANCELLED` | 130 | 130 |

`INPUT_ERROR=2` 永不被 `PARTIAL` 占用；`--exit-on-partial` 与 `text` / `json` / `jsonl` 同用时阶段 A 拒绝（退出码 2，零运行）。
JSON 里的 `exitCode` 与进程退出码同源（`SingleRunOutput.exitCode`）。

## 3. 验收矩阵

### 3.1 US1 — 只读结构化结果就能分类

| 场景 | 用例 | 断言 |
| --- | --- | --- |
| 自然完成 / 轮数上限 / 连续失败 | `SingleRunOutcomeTest.completedStatusDerivesFromStopReason` | `COMPLETED` / `PARTIAL` / `PARTIAL` |
| 缺原因 / 未知原因 | `completedWithoutReasonIsNatural` / `unknownReasonOnCompletedIsNotPartial` | 仍 `COMPLETED`，不误判为 PARTIAL |
| 取消 / 超时 / 失败优先 | `nonCompletedStatusesMapDirectly` | `CANCELLED` / `TIMED_OUT` / `FAILED` 不被原因改写 |
| 非终态 / null | `nullAndNonTerminalFallBackToFailed` | `FAILED` |
| 拒绝视图 | `SingleRunOutcomeResolverTest.rejectedDetailHasNoTaskInfo` | `REJECTED` / `NOT_CHECKED` / 空原因 |

### 3.2 US2 — 部分完成时列出没做完的事

| 场景 | 用例 | 断言 |
| --- | --- | --- |
| 清单全完成 | `naturalCompletionWithAllTodosDone` | `completed=true`、原因空 |
| 声称完成但未做完 | `claimedCompletionWithUnfinishedTodos` | `COMPLETED` + `completed=false`、`todo:2` / `todo:3` |
| 轮数上限 | `maxIterationsAddsStopReasonAndTodos` | 两条原因（`MAX_ITERATIONS` + `SESSION_TODO_INCOMPLETE`） |
| 连续失败 | `repeatedFailureAddsStopReason` | `REPEATED_FAILURE` 原因 |
| 取消 / 超时 / 失败 | `nonCompletedStatesDoNotReadTodos` | `NOT_CHECKED`，`verify(store, never())` |
| 存储缺失 / 异常 | `missingStoreDegradesToNotAvailable` / `storeFailureDegradesToNotAvailable` | `NOT_AVAILABLE`，不抛、不改 `completed` |
| 脱敏与净化 | `todoMessageIsSanitized` | 无 `sk-…`、无换行、含 `[REDACTED]` |
| 有界 | `tooManyTodosAreBounded` | 3 条原因 + 1 条 `NOT_LISTED`「另有 2 条」 |

### 3.3 US3 — 旧格式零破坏 + 显式 v2

| 场景 | 用例 | 断言 |
| --- | --- | --- |
| 旧 JSON 逐字节 | `SingleRunOutputWriterTest.legacyJsonIsByteExactlyUnchanged` | 与固定字符串完全相等（13 字段 + 固定顺序 + `\n`） |
| v2 = 旧 13 + outcome | `jsonV2AppendsOutcomeAfterTheUnchangedThirteenFields` | 前 13 个字段名与旧格式逐一相等，第 14 个是 `outcome` |
| 拒绝也带 outcome | `jsonV2RejectedStillEmitsOutcomeObject` | 14 字段，`REJECTED` / `NOT_CHECKED` |
| 旧 JSONL payload | `DefaultSingleRunServiceTest.jsonV1TerminalPayloadHasNoOutcome` | 唯一 `RUN_TERMINAL` 且 `doesNotContainKey("outcome")` |
| v2 JSONL payload | `jsonV2TerminalPayloadCarriesOutcomeAndStaysExitZero` | payload 含 `outcome`，值与 output 同源 |
| TEXT | `SingleRunOutputWriterTest.textWritesOnlySuccessfulReplyWithSingleTrailingNewline`（既有） | 字节不变 |

### 3.4 US4 — 退出码

| 场景 | 用例 | 断言 |
| --- | --- | --- |
| PARTIAL 默认 0 | `jsonV2TerminalPayloadCarriesOutcomeAndStaysExitZero` | `exitCode=0` |
| PARTIAL + 开关 = 3 | `DefaultSingleRunServiceTest.exitOnPartialMapsPartialToThree` / `RunCommandTest.exitOnPartialReturnsThree` | 服务层与 CLI 均为 3，JSON `exitCode=3` |
| 旧格式 + 开关被拒 | `RunCommandTest.exitOnPartialWithLegacyFormatIsRejected` / `DefaultSingleRunServiceTest.legacyFormatWithExitOnPartialIsRejected` | 退出码 2、零运行 |
| 2 不被占用 | `partialNeverUsesInputErrorCode` | `INPUT_ERROR=2`、`PARTIAL=3`，三种旧格式全拒 |
| 既有五码 | `callReturnsEachDeterministicExitCode`（既有） | 0 / 1 / 2 / 124 / 130 不变 |

## 4. 命令与结果

```text
mvn spotless:apply
mvn -B -o verify -Dowasp.skip=true -DskipTests=false
→ BUILD SUCCESS（9 modules；PMD / Checkstyle / SpotBugs / Find Security Bugs 全绿）
```

测试计数（读 `target/*-reports/TEST-*.xml` 的 `tests` 属性）：

| 项 | 本分支 | 本任务新增 | Failsafe |
| --- | --- | --- | --- |
| Surefire | **2074**（failures 0 / errors 0 / skipped 1） | **+31** | — |
| Failsafe | **8**（0 失败） | 0 | **8** |

新增用例逐文件：`SingleRunOutcomeTest` 6、`SingleRunOutcomeResolverTest` 11、`DefaultSingleRunServiceTest` +6、
`RunCommandTest` +5、`SingleRunOutputWriterTest` +3，合计 **31 条**。按 `tests` 属性口径 2074 − 31 = 2043 是本工作区
HEAD（已含 053 / 055 合并）的改动前计数，仍高于任务书给出的 1901 基线（任务书基线是 `9f7d560` 口径，本工作区实际基线已前移）。

skipped 1：`ArtifactRetentionPostgresIT` 无 PostgreSQL 时 `assumeTrue`（既有基线同一项）。

## 5. 已知遗留

1. **清单按会话而非按运行**：`SessionTodoItem` 无运行归属，复用 `--session` 时上一条运行的未完成项会被计入。已由
   `taskSource=SESSION_TODOS` 明示；按运行过滤需新列，违反本任务「零迁移」。
2. **子任务仍在排队不可构造**：023 同步语义决定，v2 以 `subtasks=NOT_APPLICABLE` 显式输出，不猜测。未来若引入异步工单，
   应扩展 `SingleRunSubtaskState` 并接入工单查询。
3. **旧构造路径的 outcome**：`SingleRunOutput` 的 12/13/14/15 参兼容构造会以状态名与终态原因推导 `outcome`
   （`taskSource=NOT_CHECKED`）；通过 `DefaultSingleRunService` 的正常路径只在 v2 下推导（旧格式 `outcome=null`，writer 不读）。
4. **`docs/` 与 `AGENTS.md` 未改动**：§6.14 勾选与 §10-B 索引按 055 先例交协调者在合并时统一更新。
