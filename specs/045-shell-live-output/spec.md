# 功能规格 — shell 实时发布脱敏后的命令输出

**Feature**: `045-shell-live-output`

**Created**: 2026-12-11

**Status**: Implemented

**Input**: [阶段一待办 6.11 命令执行结果与超时](../../docs/reports/SableOS-阶段一待办与-PRD-核查.md#611-命令执行结果与超时) 中尚未勾选的两条：实时发布脱敏后的命令输出、无换行尾段验收。

## 背景与目标

039 已把 `shell` 的结果、有界采集与统一截止时间做稳，但**输出只能在命令结束后一次性看到**：

- `ShellTools` 的两路排空线程（`DRAINER`）只做「头部 + 环形尾部」有界保留，读到的字节**不进任何事件流**；
  跑一次长构建、长测试时，CLI 与管理台只有一条 30 秒后才出现的 `TOOL_FINISHED`，看不到任何进度。
- 运行事件（018）里没有「工具增量输出」这一类：`TOOL_STARTED` / `TOOL_FINISHED` 只有参数摘要与结果摘要。
- 直接按块发布是**不安全**的：`SensitiveDataSanitizer` 的凭据模式（`sk-…`、`ghp_…`、`AKIA…`、`token=…`）
  在**跨块**时会漏检——第一块末尾是 `token: sk-`、第二块开头是 `abcdefghijklmnop`，逐块脱敏两半都匹配不上。
- 命令常在末尾写**不带换行**的一段文字（很多测试框架的最终统计行、`printf` 输出），若只在看到换行时发布，
  这一段会被吞掉。

本规格交付：**新的非终态运行事件 `TOOL_OUTPUT`**、**按通道缓冲 + 行/块边界 + 尾段兜底的发布管线**、
**独立的「发布上限」与「保留上限」两个界**、**CLI 详细视图与管理台的增量展示**。

## Clarifications

### Session 2026-12-11

- **Q：`sableos-tool` 能不能直接用 `com.sableos.core.run` 的类型？** A：**能**。`sableos-tool/pom.xml` 已有
  `sableos-core` 的 compile 依赖（`FileTools`、`DelegationTools`、`RunAwareUserInteraction` 都在用
  `com.sableos.core.run.RunContext`），`ArchitectureTest` 禁止的是**反向**边 `core → tool`。因此发布口接口与
  线程上下文都定义在 core（`com.sableos.core.tool`），`ShellTools` 只依赖这个接口，core 侧适配到
  `RunEventSink`——依赖方向仍是 core 定义端口、tool 消费端口，不新增任何模块边。
- **Q：增量事件叫什么、负载带什么？** A：新增非终态 `RunEventType.TOOL_OUTPUT`，紧跟在 `TOOL_FINISHED`
  之后声明（仍排在 `RUN_TERMINAL` 之前）。负载固定为 `toolCallId`、`toolName`、`stream`
  （`stdout` / `stderr`）、`seq`（**通道内**从 1 单调递增）、`text`（已脱敏）、`redacted`（布尔）。
  发布上限耗尽时额外发一条 `truncated=true` 的提示事件（`text` 固定为「后续输出未发布」）。
- **Q：脱敏放在哪一层？** A：**发布口（core 侧适配器）统一做**，工具侧只负责「按行/块切分 + 尾段兜底」。
  理由：脱敏规则只有一份（`SensitiveDataSanitizer`），工具侧再抄一套必然漂移；而切分必须在有流的一端做，
  否则跨块凭据在到达发布口之前就已经被切开。
- **Q：跨块凭据怎么保证？** A：**行边界优先**——按通道缓冲，遇到 `\n` 才把整行交给发布口，整行一次脱敏，
  跨块凭据自然落在同一行内。行超过「发布上限」时按「保留尾部 carry」切分：只发布 `已缓冲字节 - CARRY`
  （`CARRY = 256` 字节），剩余部分留到下一次，覆盖全部内置模式的最长可能匹配（`ghp_` + 16、`AKIA` + 16、
  `authorization: bearer` 等，均 < 128 字节）。**已知限制**：单行超过「发布上限 + carry」且凭据恰好在
  切分点被切断时不保证脱敏；`-----BEGIN … PRIVATE KEY-----` 这类跨大段的多行模式也只在同一行内有效
  （与现有逐条脱敏口径一致，规格不承诺更强语义）。
- **Q：「发布上限」与「保留上限」是什么关系？** A：**两个独立的界**。保留上限（`stdout-max-bytes` /
  `stderr-max-bytes`，039）决定**模型最终看到**的内容；发布上限（新增 `publish-max-bytes`，默认 32 KiB，
  **按通道**）决定**事件流里推出去**的内容。100 MB 的命令输出既不会撑爆工具结果，也不会把 SSE 推爆。
  发布超限时发一条 `truncated=true` 提示后不再发布，但**命令仍照常排空**（039 的约束不变）。
- **Q：无换行尾段怎么发？** A：排空线程读到 EOF 时调 `close()`；调用方在超时 / 中断路径上也会显式
  `close()`（幂等，带锁）。`close()` 把该通道缓冲里剩下的字节**整体脱敏后发布一次**，随后调用方才组装
  `CommandResult` 并抛/返回——因此尾段事件必然早于 `TOOL_FINISHED`。只发一次由 `closed` 标志 + 锁钉住。
- **Q：没有运行上下文（`sableos run` 之外、单测直接调工具）时？** A：`ToolOutputContext` 为空，
  `ShellTools` 连 pump 都不建，行为与 039 **完全一致**（零发布、零额外分配）。
- **Q：CLI 怎么渲染？** A：**仅 DETAIL 视图**，按通道前缀 `[stdout] ` / `[stderr] ` 逐行输出；PLAIN 模式同样带
  前缀但零 ANSI。COMPACT 视图**不新增任何行**（既有 026 / 041 的输出与测试不变）。`TOOL_FINISHED` 到达时
  把该通道未闭合的残行补一行输出。
- **Q：管理台怎么渲染？** A：`RunProgressPanel` 的工具条目增加「实时输出」折叠块，每通道**只保留最后
  4096 字符**（DOM 有界），`TOOL_FINISHED` 到达后收口为最终结果摘要并停止追加。
- **Q：并行调度会不会交错？** A：不会。`shell` 的 `ToolExecutionAttributes` 是 `SideEffectClass.WRITE`，
  021 的批计划只并行「连续且已验证的只读」调用，shell 恒为串行屏障；两路通道各自还有独立序号。

## User Scenarios & Testing

### 用户故事 1 — 命令执行过程中就能看到输出（P1）

作为使用 CLI 或管理台的人，我希望长命令在跑的过程中就能看到它打印了什么，而不是等 30 秒后一次性出现。

**优先级依据** 这是本规格的核心价值；没有它，后面两条都无从谈起。

**独立验收** 用一条「先写第一段、停顿、再写第二段」的命令，在命令退出**之前**断言已收到第一段事件。

**验收场景**

1. 给定一条分两次输出的命令，当第一段写到 stdout 时，应在进程退出前发布一条 `TOOL_OUTPUT`
   （`stream=stdout`、`seq=1`）。（FR-001、FR-002）
2. 给定同一命令继续向 stderr 写，应分别以 `stream=stderr` 发布，两路序号各自递增。（FR-003）
3. 事件按 `toolCallId` 关联到发起该命令的那次工具调用。（FR-004）
4. 命令结束后仍返回 039 的固定键结果 JSON（退出码、两路输出、终止状态），`TOOL_FINISHED` 结构不变。（FR-005）

### 用户故事 2 — 发布前脱敏，跨片段也不漏（P1）

作为安全负责人，我不希望把模型或命令打印出来的密钥推进事件流。

**优先级依据** 与 US1 同批交付——发布一条未脱敏的凭据到 SSE 是安全事故，不能留到后续补。

**独立验收** 用一条把 `sk-` 与后续字符分两次写出的命令，核对事件流里出现的是 `[REDACTED]` 而不是可拼接的原文。

**验收场景**

1. 给定一行内跨两次写入拼出的假凭据，发布的事件文本中该凭据整体被替换为 `[REDACTED]`。（FR-006）
2. 给定配置的密钥字面量（`SensitiveDataSanitizer` 构造参数），同样在发布前替换。（FR-007）
3. 同一行内的普通文本不受影响，`redacted` 标记只在该块真的被替换时为真。（FR-008）

### 用户故事 3 — 发布量有界（P2）

作为运维人员，我希望一条狂刷输出的命令不会把 SSE / 浏览器 DOM 推爆。

**优先级依据** 有界是硬要求，但与正确性相比可以后置一步实现；实现上只是多一个计数器。

**独立验收** 用远超发布上限的输出命令，核对发布总量受限、只多一条截断提示、命令仍正常结束。

**验收场景**

1. 给定超过 `publish-max-bytes` 的单通道输出，发布的事件文本总量不超过上限，且额外只有一条
   `truncated=true` 提示。（FR-009）
2. 未超发布上限的通道不出现该提示；另一通道不受影响。（FR-010）
3. 发布超限后命令仍被完整排空，`stdoutTruncated` / `exitCode` 等 039 结果不受影响。（FR-011）

### 用户故事 4 — 无换行尾段完整出现一次（P2）

作为排障的人，我希望命令最后那句不带换行的统计结果也能看到，且不会重复。

**优先级依据** 是 US1 的补全；不加会让「最后一行没有换行」的常见输出直接丢失。

**独立验收** 用一条在 stdout 与 stderr 各写一段**不带换行**文字后立即退出的命令，核对两段都完整出现一次。

**验收场景**

1. 给定两路各有一段无换行尾段的命令，命令退出时两路尾段都被发布，且**各只发布一次**。（FR-012）
2. 尾段事件早于该次调用的 `TOOL_FINISHED`，随后独立展示退出状态与最终工具结果。（FR-013）
3. 超过发布上限的通道不因尾段兜底而越过上限。（FR-009）

### 用户故事 5 — 没有运行上下文时零行为变化（P2）

作为维护者，我要确保既有 039 的 17 条用例、以及直接调用工具的单测完全不受影响。

**优先级依据** 回归底线；不做会让新特性变成既有功能的风险源。

**独立验收** 不安装 `ToolOutputContext` 直接调 `ShellTools.shell`，核对返回值与 039 逐字一致、零事件。

**验收场景**

1. 未配置发布口时，`shell` 的返回 JSON 与 039 完全一致，零 `TOOL_OUTPUT` 发布。（FR-014）
2. 发布口抛异常时，`shell` 本身不得失败（发布是旁路）。（FR-015）

## Requirements

### 功能需求

- **FR-001** 新增非终态 `RunEventType.TOOL_OUTPUT`，声明位置在 `TOOL_FINISHED` 之后、`RUN_TERMINAL` 之前；
  `isTerminal()` 仍只对 `RUN_TERMINAL` 为真。
- **FR-002** `TOOL_OUTPUT` 负载固定为 `toolCallId` / `toolName` / `stream`（`stdout`|`stderr`）/ `seq` / `text` / `redacted`；
  空文本不发布。
- **FR-003** `seq` 按**通道**从 1 单调递增（stdout 与 stderr 各自独立）。
- **FR-004** 事件按 `toolCallId` 关联；发布口由 `ToolExecutor` 在工具执行前后安装 / 清除（普通 `ThreadLocal`，
  不新增 `InheritableThreadLocal`、不新增 `TaskDecorator`）。
- **FR-005** 039 的固定键结果 JSON 与 `TOOL_FINISHED` 负载**零改动**。
- **FR-006** 发布前按行边界缓冲：遇到 `\n` 才发布整行，保证一行内的跨块凭据整体脱敏；行超过发布上限时
  保留 256 字节 carry 后再切分。
- **FR-007** 脱敏复用 `SensitiveDataSanitizer.sanitize`，配置密钥与内置模式同一口径。
- **FR-008** `redacted` 只在该块真的发生替换时为真。
- **FR-009** 每通道发布上限 `sableos.tools.shell.publish-max-bytes`（默认 32768；< 16 启动期快速失败），
  超限后只发一条 `truncated=true` 的「后续输出未发布」提示，之后不再发布。
- **FR-010** 发布上限按通道独立计数，未超限的一路不受影响。
- **FR-011** 发布与 039 的保留路径互不影响：命令照常完整排空，`stdoutTruncated` / `stderrTruncated` /
  `exitCode` / `terminationStatus` 口径不变。
- **FR-012** 各通道读到 EOF 或调用方显式收尾时，把缓冲剩余字节脱敏后发布**一次**（无换行尾段）；
  `close()` 幂等。
- **FR-013** 尾段事件早于 `TOOL_FINISHED`；超时 / 中断路径同样在组装结果前收尾。
- **FR-014** 无 `ToolOutputContext`（无运行事件口）时零发布、零额外分配，`shell` 行为与 039 一致。
- **FR-015** 发布路径的任何异常都不得让 `shell` 失败：捕获后停用该通道的发布，结果照常返回。
- **FR-016** CLI `RunEventRenderer` 仅在 DETAIL 视图按 `[stdout] ` / `[stderr] ` 前缀逐行渲染；
  COMPACT 不新增输出；PLAIN 模式零 ANSI。`TOOL_FINISHED` / `RUN_TERMINAL` 到达时补发残行。
- **FR-017** 管理台 `RunProgressPanel` 工具条目展示实时输出，每通道最多保留最后 4096 字符，
  `TOOL_FINISHED` 后收口为最终结果摘要。零 `v-html`。
- **FR-018** 未知事件类型的消费方跳过规则保持不变（018 契约），新增类型向后兼容。

### 关键实体

- **`RunEventType.TOOL_OUTPUT`**：非终态事件；负载见 FR-002。
- **`ToolOutputPublisher`**（core 端口）：`publish(stream, seq, text, truncated)`；由 core 的
  `RunEventToolOutputPublisher` 适配到 `RunEventSink` 并脱敏。
- **`ToolOutputContext`**（core，普通 `ThreadLocal`）：携带 `toolCallId` + 发布口；`ToolExecutor` 安装、执行后清除。
- **`StreamingOutputPump`**（tool 侧）：按通道缓冲、行/块切分、尾段兜底、发布上限计数。

## Success Criteria

- **SC-001** 「分两次输出」的命令：第一段在进程退出前被发布（`CountDownLatch` + 未完成标志断言，不靠 sleep 猜）。
- **SC-002** 跨两次写入拼出的假凭据在事件流里是 `[REDACTED]`；普通文本与 `redacted` 标记正确。
- **SC-003** 超发布上限的命令：发布文本总量 ≤ 上限 + 一条提示，`stdoutTruncated` 等 039 结果不变。
- **SC-004** 两路无换行尾段各出现一次且早于 `TOOL_FINISHED`。
- **SC-005** 无运行上下文时 039 的 17 条 `ShellToolsTest` 全绿、返回值逐字不变。
- **SC-006** `mvn -q -B verify -Dowasp.skip=true` 全绿，测试数 ≥ 基线；`npm run build` 零错误，产物入库。

## Assumptions

- 输出解码沿用 `Charset.defaultCharset()`（与 039 一致）；行切分按字节 `0x0A`，多字节字符不会把 `0x0A`
  当作续字节（UTF-8 续字节 ≥ 0x80，GBK 第二字节范围不含 0x0A）。
- `shell` 是写类工具，串行执行，两路通道的事件不存在跨调用交错。
- 发布是旁路：不改变 `tool_invocations.result_json`，不新增 Flyway 迁移（当前最高 V20）。
- 管理台没有前端单测框架，类型正确性靠 `npm run build`（`vue-tsc --noEmit`），逻辑分支写进验收矩阵。

## 范围之外

- 不做交互式 stdin、不做 PTY、不做二进制输出（仍按文本解码）。
- 不做运行事件持久化 / 历史回放：`TOOL_OUTPUT` 只走进程内 `RunEventBus`，不落库、不进 JSONL 之外的存储。
- 不改 039 的保留上限、截止时间与截断标记语义。
- 不改 022 审批名单、沙箱白名单与 argv 直传约定。
- 不承诺跨行 / 跨大段多行模式（PEM 私钥块）的流式脱敏强于现有逐行口径。
