# 功能规格 — 单次运行区分正常完成 / 部分完成 / 提前停止（显式新版输出）

**Feature**: `056-single-run-structured-outcome`

**Created**: 2026-12-13

**Status**: Implemented

**Input**: [阶段一待办 §6.14](../../docs/reports/SableOS-阶段一待办与-PRD-核查.md) 第三条：

> **让脚本能区分正常完成、部分完成和提前停止。** 在兼容现有调用方的前提下，为单次运行的 JSON 与 JSONL 终态提供明确的
> 停止原因和任务完成情况。区分达到轮数上限、重复失败、必要子任务未完成、取消、超时和执行失败。部分完成时保留可用结果，
> 列明未完成原因及关联任务。保留旧版输出和退出码约定，新增结果格式需显式选择，避免占用现有输入错误码 `2`。
>
> 验收：模拟主 Agent 声称完成但必要子任务仍在排队、达到轮数上限、连续失败和正常完成。新版脚本只读结构化结果就能分辨，
> 不需搜索中文回答或解析 `stderr`。用户取消或超时优先保留对应状态。核对旧版 JSON 契约不变，新版 JSON 只有一份结果，
> JSONL 只有一个终态事件。

## 背景与目标

033 交付了 `sableos run` 的 `--output text|json|jsonl`，035 给终态补上了 `terminalReason` 与 `summary`。但
**`terminalReason` 只走 stderr 诊断，不进入 stdout 契约**（035 有意保持 12 / 13 字段不变），于是脚本能拿到的结构化结果里：

- `status` 只有 `COMPLETED` / `FAILED` / `TIMED_OUT` / `CANCELLED` / `REJECTED` 五个取值，
  「模型自然答完」与「撞满轮数被强制收尾」都显示 `COMPLETED`、退出码都是 `0`；
- 「连续失败提前收尾」（035 `REPEATED_FAILURE`）同样落在 `COMPLETED`，脚本无法与真正完成区分；
- 运行结束时模型自己写下的待办清单（024 `session_todos`）里还有 `pending` / `in_progress` 的项，也没有任何结构化出口；
- 旧格式没有「任务完成情况」的概念，`partialOutputIncomplete` 只表示「失败前是否吐过字」，不代表任务是否做完。

本规格**不改运行状态机、不加数据库列、不加迁移**，只在终态视图上新增一个**显式选择**的结构化结果：

- **A. 统一「运行结果」模型（core）**：`SingleRunOutcome` 六值枚举（由既有 `RunStatus` + `terminalReason` 推导），
  `SingleRunOutcomeDetail`（停止原因 + 任务完成情况 + 未完成原因 + 关联任务），`SingleRunIncompleteReason`。
- **B. 显式新版输出**：`--output json2` / `jsonl2`。旧 `json` / `jsonl` / `text` 的字段集合、顺序与退出码**逐字节不变**；
  v2 JSON = 旧 13 字段原样 + 第 14 个 `outcome` 对象；v2 JSONL = 唯一 `RUN_TERMINAL`，payload 追加 `outcome`。
- **C. 退出码**：旧码全部保留；`PARTIAL` 默认仍为 `0`（脚本读 `outcome`），新增 opt-in `--exit-on-partial` → `3`
  （只与 v2 搭配），**不占用 `INPUT_ERROR=2`**。

## Clarifications

### Session 2026-12-13

- **Q：「主 Agent 声称完成但必要子任务仍在排队」在当前架构下可达吗？**
  **A：委派维度不可达，待办维度可达。** 023 的 `delegate_task` 是**同步工单**：`DefaultDelegationServiceImpl.dispatch`
  在 `runWithPermit → execute` 里启动子运行并 `awaitChild` 阻塞等待，父运行返回时该工单必然已收敛到终态
  （`COMPLETED` / `FAILED` / `TIMED_OUT` / `CANCELLED`）。`DelegationMode.ASYNC` 虽在策略层放行，但执行路径仍走同一段
  同步 `execute`，没有「先返回、后台跑」的分支；`parallelWriteEnabled` 只决定写工具是否进交集与是否分配 025 工作区，
  不改变同步性。因此**「父运行 COMPLETED 且仍有排队工单」在本版本不可构造**——该维度按 `subtasks: "NOT_APPLICABLE"`
  显式输出，不伪造 `relatedTaskIds`，也不新增工单查询装配。
  与此同时，**模型的必要子任务在 024 `session_todos` 里是有持久化表达的**：`todo_write` 写下的清单在终端时刻仍可只读回看。
  本版把「声称完成但清单未做完」实现为：`outcome=COMPLETED` 且 `completed=false` + `SESSION_TODO_INCOMPLETE` 原因项，
  脚本据此无需读中文回答就能分辨。
- **Q：`completed` 到底表示「运行完成」还是「任务完成」？**
  **A：表示任务完成情况。** 运行是否正常收尾由 `outcome` 表达（`COMPLETED` 才可能是正常收尾），`completed` 额外要求
  「没有已知未完成任务」，即 `outcome == COMPLETED && 无 SESSION_TODO_INCOMPLETE 原因`。这样「声称完成但清单未做完」
  是 `outcome=COMPLETED` + `completed=false`，唯一可机器判定，且与旧字段不冲突。
- **Q：待办清单是「本次运行写的」还是「会话当前的」？复用 `--session` 会不会误报？**
  **A：会话当前的清单（与 `read_todos` 同一快照），不按运行过滤。** `SessionTodoItem` 没有写入时间也没有运行归属，
  按运行过滤需要新列（本版零迁移）。复用同一会话时，上一条运行遗留的未完成项会被计入——这与 `read_todos` 的口径一致，
  属于「会话当前事实」而不是「本次运行产物」，所以 `taskSource` 明确写 `SESSION_TODOS`；在 `spec` 与验收报告中点名该退化。
- **Q：`session_todos` 没有 `id`，`relatedTaskIds` 填什么？**
  **A：`todo:<n>`。** `SessionTodoItem` 只有 `content` / `status` / `activeForm`，没有稳定 ID。终端视图是一次**快照**，
  因此用清单中的 1 起序号 `todo:1`、`todo:2` 作为该快照内的稳定引用；条目内容放在同一条原因项的 `message` 里
  （脱敏 + CRLF 净化 + 截断），保证「列明未完成原因及关联任务」既可机器读取也可人读。
- **Q：为什么选 `--output json2|jsonl2` 而不是 `--schema-version 2`？**
  **A：显式选择、零组合爆炸。** `--schema-version` 会与 `text` 叠加出无意义组合，还要在每条输出路径上二次判定；
  `json2` / `jsonl2` 是**格式级**开关，沿用 `SingleRunOutputFormat.fromCli` 的唯一解析点，`text` 完全不参与。
  同时保留 `json` / `jsonl` 字面量逐字节旧语义，不存在「默认升级」。
- **Q：`--exit-on-partial` 与旧格式同用怎么办？**
  **A：阶段 A 直接拒绝（退出码 2，`INVALID_ARGUMENT`）。** 该开关只服务 v2 脚本；旧格式的退出码契约（`COMPLETED=0`）
  不因任何新增参数而改变，避免「同一命令加上开关就变码」的隐性破坏。
- **Q：`STOPPED` 要不要引入？**
  **A：不引入。** 当前没有「用户显式停止但运行继续」的状态：取消走 `RunStatus.CANCELLED`（`USER_CANCELLED`），
  超时走 `TIMED_OUT`（`DEADLINE_EXCEEDED`），失败走 `FAILED`。造一个没有状态机支撑的 `STOPPED` 会让 `outcome`
  与 `RunStatus` 对不上；本版 `SingleRunOutcome` 只有 `COMPLETED` / `PARTIAL` / `CANCELLED` / `TIMED_OUT` /
  `FAILED` / `REJECTED`，**不新增运行状态**。
- **Q：`REJECTED` 为什么要进 `SingleRunOutcome`（任务书建议的六值里没有它）？**
  **A：既有输出本来就有 `REJECTED`。** 前置拒绝（未知 Agent、会话不存在、无人值守交互不支持等）是 `01` 承袭的第六种
  `SingleRunOutput.status`、退出码 `2`，它**不是** `RunStatus` 的取值，也不是「执行失败」。把它映射成 `FAILED` 会
  把「输入错误」与「执行失败」在 v2 里重新搅混；映射成 `null` 会让 v2 JSON 出现缺失对象、破坏「只有一份结果」。
  因此 `REJECTED` 作为**派生态**进入枚举，并单独说明它只来自 `status=REJECTED`。

## User Scenarios & Testing

### 用户故事 1 — 脚本只读结构化结果就能分辨「怎么结束的」（P1）

作为 CI / 运维脚本作者，我希望一次运行的终态直接给出「正常完成 / 部分完成 / 取消 / 超时 / 失败 / 输入拒绝」，
而不是靠退出码 `0` 或搜索中文回答。

**优先级依据** 这是本待办的核心：没有稳定的结果判定，后面「列明未完成原因」无处挂载。

**独立验收** `--output json2` 分别跑正常完成、撞满轮数、连续失败、取消、超时、前置拒绝六种收尾，只读 `outcome` 对象。

**验收场景**

1. 给定一次自然答完的运行，当以 `json2` 输出时，`outcome.outcome` 为 `COMPLETED`、`stopReason` 为 `COMPLETED`、`completed` 为 `true`。（FR-001、FR-002）
2. 给定一次撞满 `maxIterations` 的运行，当以 `json2` 输出时，`outcome.outcome` 为 `PARTIAL`、`stopReason` 为 `MAX_ITERATIONS`、`completed` 为 `false`，且 `incompleteReasons` 含 `MAX_ITERATIONS` 原因项。（FR-002、FR-003）
3. 给定一次连续只读失败提前收尾的运行，当以 `json2` 输出时，`outcome.outcome` 为 `PARTIAL`、`stopReason` 为 `REPEATED_FAILURE`。（FR-002、FR-003）
4. 给定一次取消或超时的运行，`outcome` 保持 `CANCELLED` / `TIMED_OUT`，不被「有未完成待办」改写成 `PARTIAL`。（FR-002、FR-006）
5. 给定一次前置拒绝（未知 Agent、`SESSION_BUSY` 等），`outcome.outcome` 为 `REJECTED`、`stopReason` 为 `REJECTED`，退出码仍为 `2`。（FR-007）

### 用户故事 2 — 部分完成时列出没做完的事（P1）

作为运维人员，我希望运行提前停下或声称完成时，结果里直接写出「哪几项任务没做完」，以及它们是待办清单里的哪几条。

**优先级依据** 这是「部分完成保留可用结果」的落点；没有它，`PARTIAL` 只能说明「停了」，不能说明「差什么」。

**独立验收** 在会话里先 `todo_write` 写三条（一条完成、两条未完成），再分别制造正常完成、撞满轮数、取消三种收尾。

**验收场景**

1. 给定终端时刻会话清单里有 `pending` / `in_progress` 项，当输出 v2 结果时，`incompleteReasons` 为每一项产出一条 `SESSION_TODO_INCOMPLETE`，`relatedTaskIds` 形如 `todo:2`，`message` 含脱敏后的条目内容。（FR-003、FR-004）
2. 给定清单全部为 `completed`，则没有 `SESSION_TODO_INCOMPLETE` 项，`completed` 为 `true`。（FR-003）
3. 给定模型声称完成但清单仍有未完成项，`outcome=COMPLETED` 且 `completed=false`——脚本无需读回答即可判定「声称完成但没做完」。（FR-004）
4. 给定 `SessionTodoStore` 未装配或读取抛异常，`taskSource` 为 `NOT_AVAILABLE`、`incompleteReasons` 不因此多出条目，`outcome` 与 `completed` 不受影响。（FR-005）

### 用户故事 3 — 旧调用方零改动，新结果显式选择（P1）

作为既有脚本维护者，我希望升级后 `--output json` / `jsonl` / `text` 的 stdout、字段顺序和退出码**逐字节不变**。

**优先级依据** 「在兼容现有调用方的前提下」是本待办的第一句；破坏旧契约的收益再大也不可取。

**独立验收** 对旧格式做快照断言；对同一运行分别以 `json` 与 `json2` 输出并对比字段。

**验收场景**

1. 给定同一次运行，当以 `--output json` 输出时，stdout 恰好 13 个字段、顺序不变、不含 `outcome`；与升级前快照逐字节相等。（FR-008、FR-010）
2. 当以 `--output json2` 输出时，前 13 个字段与旧格式**同值同序**，第 14 个字段是 `outcome` 对象。（FR-009）
3. 当以 `--output jsonl2` 输出时，终端事件恰好一条 `RUN_TERMINAL`，其 payload 追加 `outcome`；其余事件与旧格式完全一致。（FR-009、FR-011）
4. 给定 `--output text`，stdout 仍只有答复正文，摘要行仍走 stderr。（FR-010）

### 用户故事 4 — 退出码：默认不打扰，需要时区分部分完成（P2）

作为脚本作者，我希望默认沿用旧退出码，只有在显式要求时才把 `PARTIAL` 变成独立退出码，且绝不复用输入错误码 `2`。

**优先级依据** 退出码是旧契约的一部分，只能 opt-in 扩展。

**独立验收** 跑退出码矩阵。

**验收场景**

1. 给定 v2 输出且未加 `--exit-on-partial`，`PARTIAL` 的退出码为 `0`。（FR-012）
2. 给定 v2 输出且加了 `--exit-on-partial`，`PARTIAL` 的退出码为 `3`，且 JSON 里的 `exitCode` 与实际进程退出码一致。（FR-012、FR-013）
3. 任何情况下 `INPUT_ERROR` 都是 `2`；`PARTIAL` 永远不会返回 `2`。（FR-012）
4. 旧格式下 `--exit-on-partial` 在阶段 A 被拒绝（退出码 `2`），不产生运行。（FR-013）

### Edge Cases

- 运行记录在受理后不可见（`find` 为空）：仍输出 v2 结果，`outcome=FAILED`、`stopReason=EXECUTION_FAILED`，退出码 `1`；不伪造任务信息（`taskSource=NOT_CHECKED`）。
- 审计不可用：`usage` / `summary` 仍为 `null`，`outcome` 不依赖审计，照常给出。
- `terminalReason` 为空（老运行行）：`COMPLETED` 状态按自然收尾处理（`stopReason=COMPLETED`），其余按 `RunStatus` 推导。
- 未完成待办超过输出上限：按清单顺序最多列出前 50 条，超出部分在最后一条原因的 `message` 里给出「另有 N 条未列出」——保证有界且不静默丢信息。
- 待办条目内容含换行或凭据样式字符串：先 `SensitiveDataSanitizer` 再 `replaceAll("[\r\n]", "_")` 再截断，禁止原样外泄。
- `json2` 的 `summary` 仍可能与旧格式一样为 `null`（审计不可用），`outcome` 不为 `null`。

## Requirements

### Functional Requirements

- **FR-001** 新增 `SingleRunOutcome` 枚举，取值 `COMPLETED` / `PARTIAL` / `CANCELLED` / `TIMED_OUT` / `FAILED` / `REJECTED`；**由既有 `RunStatus` + `terminalReason` 推导，不新增运行状态、不改状态机**。
- **FR-002** 推导规则固定：`COMPLETED` 状态 + `terminalReason=COMPLETED` → `COMPLETED`；`COMPLETED` 状态 + `terminalReason ∈ {MAX_ITERATIONS, REPEATED_FAILURE}` → `PARTIAL`；`CANCELLED` / `TIMED_OUT` / `FAILED` 按 `RunStatus`；前置拒绝（`status=REJECTED`）→ `REJECTED`。未知状态按 `FAILED`。
- **FR-003** 新增 `SingleRunOutcomeDetail`：`outcome`、`stopReason`（原始 `terminalReason`）、`completed`、`taskSource`、`subtasks`、`incompleteReasons[]`、`partialOutputIncomplete`。`incompleteReasons` 每项为 `code` / `message` / `relatedTaskIds[]`。
- **FR-004** `completed` = `outcome == COMPLETED` 且不存在 `SESSION_TODO_INCOMPLETE` 原因；模型「声称完成」但清单仍有 `pending` / `in_progress` 项时必须为 `false`。
- **FR-005** 任务来源只读：终端时刻按 `sessionId` 读 `SessionTodoStore`，**不写、不改清单**；存储不可用（未装配 / 抛异常）时 `taskSource=NOT_AVAILABLE`，不产生原因、不改变 `outcome` 与 `completed`；未受理（拒绝）时 `taskSource=NOT_CHECKED`。
- **FR-006** 取消 / 超时**优先保留** `CANCELLED` / `TIMED_OUT`，不因存在未完成待办或空 `terminalReason` 被改写。
- **FR-007** 前置拒绝视图同样携带 `SingleRunOutcomeDetail`（`REJECTED` / `NOT_CHECKED`），退出码保持 `2`。
- **FR-008** 旧 `--output json` 字段集合、顺序、缺失值输出方式与逐字节内容不变；旧 `jsonl` 的事件集合、唯一 `RUN_TERMINAL` 与 payload 键不变；旧 `text` 不变。
- **FR-009** 新增 `--output json2` / `jsonl2`：v2 JSON = 旧 13 字段同值同序 + 第 14 个 `outcome` 对象；v2 JSONL 只追加 `RUN_TERMINAL.payload.outcome`，事件仍只有一个终态。
- **FR-010** v2 是一份完整结果：JSON 模式 stdout 只有一个 JSON 文档；TEXT 模式不因本特性改变任何字节。
- **FR-011** JSONL v2 与非终态事件保持逐行 flush、终态唯一；`outcome` 只出现在唯一终态那条。
- **FR-012** 退出码：旧码 `0/1/2/124/130` 不变；`PARTIAL` 默认 `0`；新增 `SingleRunExitCode.PARTIAL=3`，仅在显式 `--exit-on-partial` 时返回，且 `INPUT_ERROR=2` 永不被占用。
- **FR-013** `--exit-on-partial` 只允许与 `--output json2|jsonl2` 同用；与 `text` / `json` / `jsonl` 同用时阶段 A 拒绝（`INVALID_ARGUMENT`，退出码 `2`），零运行、零落库。
- **FR-014** `SingleRunOutcomeDetail` 的所有文本（停止原因消息、待办条目）必须脱敏、CRLF 净化并截断，待办列表有界（最多 50 条）。
- **FR-015** 零 Flyway 迁移、零新依赖、零新增运行状态、零新增审计写入；`SingleRunOutput` / `SingleRunRequest` / `DefaultSingleRunService` 的既有构造器重载全部保留。

### Key Entities

- **SingleRunOutcome**：六值枚举，由 `RunStatus` 与 `terminalReason` 推导的**派生态**，不是持久化状态。
- **SingleRunOutcomeDetail**：一次运行的「停止原因 + 任务完成情况」视图，仅出现在 v2 输出与 `RUN_TERMINAL`（v2）负载中。
- **SingleRunIncompleteReason**：一条未完成原因，`code` 取值 `MAX_ITERATIONS` / `REPEATED_FAILURE` / `SESSION_TODO_INCOMPLETE`；
  `relatedTaskIds` 对会话待办为 `todo:<n>`（终端快照内 1 起序号）。
- **运行结果格式**：`SingleRunOutputFormat` 新增 `JSON_V2("json2")` / `JSONL_V2("jsonl2")`，旧三值语义不变。

## Success Criteria

### Measurable Outcomes

- **SC-001** 六种收尾（正常 / 轮数上限 / 连续失败 / 取消 / 超时 / 拒绝）在 `json2` 下各给出唯一对应的 `outcome.outcome`，脚本只读该字段即可分类（FR-001、FR-002、FR-006、FR-007）。
- **SC-002** 「声称完成但清单未完成」「撞满轮数」「连续失败」「正常完成」四类场景在 `outcome` + `completed` + `incompleteReasons` 上两两可分（FR-003、FR-004、FR-005）。
- **SC-003** 旧格式快照断言逐字节相等；旧退出码矩阵全部不变（FR-008、FR-010、FR-012）。
- **SC-004** v2 JSON 只输出一份结果、v2 JSONL 只有一个终态事件；`INPUT_ERROR=2` 不被 `PARTIAL` 占用（FR-009、FR-011、FR-012）。
- **SC-005** 全量 `mvn -q -B verify -Dowasp.skip=true` 全绿，测试数不低于既有基线，零迁移、零新依赖（FR-015）。

## Assumptions

- `SessionTodoStore` 是「会话当前清单」的唯一权威，本特性只读复用；不新增按运行归属的待办查询。
- 委派工单在本版本是同步语义（023），因此「父运行完成时仍有排队子工单」不可达，v2 以 `subtasks: "NOT_APPLICABLE"` 显式说明而不是猜测。
- v2 消费者按字段名读取，不依赖额外的 `schemaVersion` 字段；格式选择本身（`json2` / `jsonl2`）就是版本声明。
- 待办内容可能由模型生成，属于不受信文本；输出前必须脱敏与净化，但不做语义过滤。

## 范围边界与规格衔接

- 运行状态、终态原因与唯一 `RUN_TERMINAL` 沿用 [018](../018-live-run-events/spec.md) / [035](../035-run-outcome-tool-diagnostics/spec.md)。
- 单次运行入口、阶段 A/B 校验、旧输出与退出码沿用 [033](../033-cli-single-run/spec.md)。
- 会话清单语义沿用 [024](../024-persistent-team-tasks/spec.md)、只读回看沿用 [036](../036-session-plan-progress/spec.md)。
- 委派同步语义沿用 [023](../023-controlled-agent-delegation/spec.md) / [052](../052-delegation-evidence-contract/spec.md)。
- 本特性**不改** `docs/` 与 `AGENTS.md`；§6.14 的勾选与 §10-B 索引由协调者在合并时统一更新（055 同一先例）。
