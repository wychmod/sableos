# 验收报告 — shell 实时发布脱敏后的命令输出（045）

**Feature**: `045-shell-live-output` · **Flyway**: **无新增迁移**（最高仍为 V20） · **验收日期**: 2026-12-11

**分支**: `wychmod/spec-045`（worktree `spec-045`）

## 1. 交付范围

| 层 | 交付物 |
| --- | --- |
| core | `RunEventType.TOOL_OUTPUT`（非终态，位于 `TOOL_FINISHED` 之后、`RUN_TERMINAL` 之前）；`ToolOutputStream` / `ToolOutputPublisher` / `ToolOutputContext` 三个端口类型；`RunEventToolOutputPublisher`（`SensitiveDataSanitizer` 脱敏 + `RunEventSink` 发布，异常停用）；`ToolExecutor.withAgentContext` 执行期安装发布口；`RunCoordinator.emit` 对 `TOOL_OUTPUT` 跳过 `runs.last_seq` 更新 |
| tool | `StreamingOutputPump`（按行切分、跨读合并、超长行 4 KiB 分块 + 256 字节 carry、发布上限、尾段只发一次）；`ShellTools` 两路排空各接一个泵、在保留裁剪**之前**喂原始字节、三条收尾路径都先 close 再组装结果；`ShellToolProperties.publish-max-bytes`（默认 32768，< 16 启动期失败，三参兼容构造器 + `@ConstructorBinding`） |
| channel-cli | `RunEventRenderer`：`TOOL_OUTPUT` 仅 DETAIL 按 `[stdout] ` / `[stderr] ` 前缀逐行渲染；无换行残段在该工具 `TOOL_FINISHED` 时补一行、`RUN_TERMINAL` 兜底清空；COMPACT 不新增输出；PLAIN 零 ANSI |
| web | `RunProgressPanel` 工具条目「实时输出」折叠块（每通道保留最后 4096 字符）；`SessionsPage` / `AgentDetailPage` 投影 `TOOL_OUTPUT`；`en.ts` 补 2 条英文文案；**零 `v-html`** |
| 配置 | `application.yaml` 的 `sableos.tools.shell.publish-max-bytes: 32768` 与「两个独立的界」说明 |
| 入库产物 | `sableos-web/src/main/resources/static/admin/**` 已用 `npm ci && npm run build` 重建 |

未新增 Maven 模块、未新增第三方依赖、未新增前端依赖；`ArchitectureTest` 4/4 通过（端口定义在 core、tool 消费，
不新增 `core → tool` 边）。

## 2. 关键设计口径

### 2.1 为什么端口在 core，而不是在 tool

`sableos-tool/pom.xml` **本就** compile 依赖 `sableos-core`（`FileTools`、`DelegationTools`、
`RunAwareUserInteraction` 都在用 `com.sableos.core.run.RunContext`），`ArchitectureTest` 禁止的是反向边
`core → tool`。把 `ToolOutputPublisher` 放在 `com.sableos.core.tool`：

- 脱敏规则只有一份（`SensitiveDataSanitizer` 在 core），工具侧不抄第二套、不会漂移；
- `ToolExecutor` 是唯一能可靠判断「这次有没有运行事件口」的地方，上下文安装点自然落在它的
  `withAgentContext`（与 30 节 `ToolExecutionContext`、025 `TaskWorkspaceContext` 同一先例）；
- 换发布通道（SSE / JSONL / 测试替身）不需要动工具。

### 2.2 跨块凭据：切分在流端，脱敏在发布端

漏洞出在**切分点**：`token: sk-` 与 `abcdefghijklmnop` 分属两块时，逐块匹配 `sk-[A-Za-z0-9_\-]{12,}`
两边都匹配不上。因此：

1. **切分**由 `StreamingOutputPump` 做（它在有流的一端）：遇到 `\n` 才把整行交给发布口；
2. **脱敏**由 `RunEventToolOutputPublisher` 做：整行一次 `sanitize`，跨块凭据落在同一行内，整体替换。

超长行（无换行、超过发布上限）按 `CARRY = 256` 字节保留尾部再切块——覆盖全部内置模式的最长可能匹配
（`ghp_` + 16、`AKIA` + 16、`authorization: bearer …` 均 < 128 字节）。单行超过「发布上限 + carry」时切点仍
可能把凭据拦腰截断；`-----BEGIN … PRIVATE KEY-----` 这类跨行模式也只在同一行内有效——这两条写进了
[spec.md](./spec.md) 的 Clarifications 与「范围之外」，不夸大承诺。

### 2.3 两个独立的界

| 界 | 配置 | 默认 | 决定什么 |
| --- | --- | --- | --- |
| 保留上限（039） | `stdout-max-bytes` / `stderr-max-bytes` | 64 KiB / 通道 | 模型最终看到的结果 JSON |
| 发布上限（045） | `publish-max-bytes` | 32 KiB / 通道 | 事件流里推出去的增量 |

发布超限时只发一条 `truncated=true` 的「后续输出不再发布」提示，之后丢弃后续输出——**仍在 039 的排空路径上读**，
所以命令不会因写阻塞被误判超时，`stdoutTruncated` / `exitCode` / `terminationStatus` 口径零变化
（`publishLimitIsBoundedAndIndependentOfRetention` 钉住）。

### 2.4 高频事件不写 `runs.last_seq`

`RunCoordinator.emit` 原本每条事件都 `store.noteProgress(...)`（一次 UPDATE）。行级增量会让 10k 行命令变成
10k 次写库，而 `last_seq` 只服务「重连 / 重启后判断是否有部分输出」——下一次 `TOOL_FINISHED` 就会把它追上。
因此 `TOOL_OUTPUT` 走「分配序号 → 发布 → 跳过进度回写」，其余事件类型行为不变。

### 2.5 尾段只发一次

`StreamingOutputPump.close()` 在 `ReentrantLock` 内把 `closed` 置位并发布残段，第二次调用直接返回。
四条路径都会调它：排空线程读到 EOF（正常退出）、调用方在超时 / 中断 / 「已退出但管道被攥着」三条失败路径上
收集完输出后（`KILL_GRACE` 之后）。因为调用方在**组装 `CommandResult` 之前** close，尾段事件必然早于
`TOOL_FINISHED`；`newlineLessTailsArePublishedExactlyOnce` 同时断言「各出现一次」与「结果 JSON 仍带尾段」。

## 3. 验收矩阵

### 3.1 US1 — 命令执行过程中就能看到输出

| 场景 | 用例 | 断言 |
| --- | --- | --- |
| 分两次输出 | `ShellToolsOutputPublisherTest.firstSegmentIsPublishedBeforeExit` | 首段发布前子进程**被文件门闩卡住**；`latch.await(10s)` 成功即证明首段在进程退出前到达（发布没发生 → 超时失败；发布晚于退出 → 子进程永远等不到标记，同样失败） |
| 两路标记与序号 | `bothStreamsAreTaggedWithPerChannelSequence` | stdout / stderr 各自成流，`seq` 按通道从 1 递增 |
| 结果契约不变 | `resultContractIsUnchanged` | 返回 JSON 仍是 039 的固定六键，`exitCode=0` |
| 事件负载形状 | `RunEventToolOutputPublisherTest.publish_emitsFixedPayload` | `containsOnlyKeys(toolCallId, toolName, stream, seq, text, redacted)` |
| 无 sink 静默 | `publish_withoutSinkIsSilent` | 不抛、不发 |

### 3.2 US2 — 发布前脱敏，跨片段不漏

| 场景 | 用例 | 断言 |
| --- | --- | --- |
| 跨两次写入拼出的 `sk-…` | `splitCredentialIsSanitizedOnceLineIsComplete` | 真实子进程分两次写 `token: sk-` / `abcdefghijklmnop`；发布文本含 `[REDACTED]`、不含可拼接原文 |
| 行内凭据 | `publish_redactsCredentialInSingleChunk` | `redacted=true`，原文不出现 |
| 配置密钥字面量 | `publish_redactsConfiguredSecret` | `s3cr3t-value-42` 被替换 |
| 普通文本不改写 | `publish_keepsPlainTextAndFlagFalse` | 文本逐字不变、`redacted=false` |
| 跨读合并同一行 | `StreamingOutputPumpTest.accept_joinsLineAcrossReads` | 未遇到换行前不发布，凑齐后整行一次 |

### 3.3 US3 — 发布量有界

| 场景 | 用例 | 断言 |
| --- | --- | --- |
| 超限只提示一次 | `accept_emitsSingleTruncationNotice` / `accept_truncationNoticeIsOnce` | 提示后不再发布 |
| 发布字节有界 | `accept_publishedBytesStayBounded` | 总量 ≤ 上限 + 提示段 |
| 单行 carry | `accept_keepsCarryForLongLine` | 先发 4 KiB 块，尾部 carry 留在缓冲 |
| 与保留上限独立 | `publishLimitIsBoundedAndIndependentOfRetention` | `exitCode=0`、`stdoutTruncated=false`、提示是 stdout 最后一条 |

### 3.4 US4 — 无换行尾段

| 场景 | 用例 | 断言 |
| --- | --- | --- |
| 两路各一段无换行 | `newlineLessTailsArePublishedExactlyOnce` | `tail-stdout` / `tail-stderr` 各出现一次、通道正确、早于结果返回 |
| 重复 close | `close_emitsTailExactlyOnce` | 两次 close 只发一次 |

### 3.5 US5 — 零回归

| 场景 | 用例 | 断言 |
| --- | --- | --- |
| 无发布口 | `withoutPublisherBehavesLike039` | 返回 JSON 与 039 一致、零事件 |
| 发布口抛异常 | `throwingPublisherDoesNotFailTheCommand` | 命令照常成功 |
| 执行器安装 / 恢复 | `ToolExecutorOutputContextTest` 3 条 | 有 sink 才装、无 RunContext 不装、执行完恢复外层值 |
| 039 既有 17 条 | `ShellToolsTest` | **文件未改动**，17/17 通过 |

### 3.6 CLI

| 场景 | 用例 | 断言 |
| --- | --- | --- |
| DETAIL 逐行 | `RunEventRendererToolOutputTest.detailRendersPerChannelLines` | `[stdout]` / `[stderr]` 前缀、零 ANSI |
| COMPACT 不输出 | `compactIgnoresToolOutput` | 零输出 |
| 尾段补一行 | `carryIsFlushedOnceOnToolFinished` | 只出现一次 |
| 截断提示 | `truncationNoticeIsRenderedDistinctly` | 「实时输出已达上限」独立一行 |
| 终态兜底 | `terminalFlushesRemainingCarry` | 异常路径不丢文字 |
| 既有 12 条 | `CliRunEventRenderingAndInputTest` | 一行未改、全绿 |

## 4. 测试计数

| 套件 | 数量 | 说明 |
| --- | --- | --- |
| `RunEventToolOutputPublisherTest`（core） | 8 | 新增 |
| `ToolExecutorOutputContextTest`（core） | 3 | 新增 |
| `StreamingOutputPumpTest`（tool） | 8 | 新增 |
| `ShellToolsOutputPublisherTest`（tool） | 8 | 新增，真实子进程 |
| `RunEventRendererToolOutputTest`（channel-cli） | 5 | 新增 |
| 合计新增 | **32** | — |

## 5. 命令与结果

```text
mvn spotless:apply                       → 无差异
mvn -B -o verify -Dowasp.skip=true       → BUILD SUCCESS（全部 10 个模块）
```

| 指标 | 数值 |
| --- | --- |
| Surefire（`*/target/surefire-reports/TEST-*.xml` 的 `tests` 属性汇总） | **1767**，0 失败、0 错误、skipped 1（`ArtifactRetentionPostgresIT` 无 PostgreSQL 时 `assumeTrue`） |
| Failsafe（`*/target/failsafe-reports/TEST-*.xml`） | **8**，0 失败 |
| 基线（042 合入后，本分支） | Surefire 1735 + Failsafe 8 → **+32**，与新增用例数一致 |
| 前端 | `npm ci && npm run build` 零错误；`static/admin/**` 已重建 |

## 6. 与既有约束的对齐

| 约束 | 落实 |
| --- | --- |
| 禁止 `synchronized` 包阻塞调用 | pump 内部全部用 `ReentrantLock`；锁内只做内存拷贝与小段发布 |
| 跨线程显式传播 | pump 由 `shell()` 创建、作为参数传给 `drain(...)`，不用 `InheritableThreadLocal`、不新增 `TaskDecorator` |
| 模块依赖方向 | 端口在 core、tool 消费；`ArchitectureTest` 4/4 通过 |
| 禁止 `ddl-auto` / 新增迁移 | 零迁移；`TOOL_OUTPUT` 只走进程内总线 |
| CRLF 净化字面形态 | 未触碰任何净化点 |
| 前端 `v-html` | 零使用；实时输出走 `<pre>` 纯文本 |
| 039 结果契约 | 固定六键、成败只看退出码、两路截断标记零改动 |

## 7. 已知遗留

1. **单行超长 + 切点**：单行超过「发布上限 + carry（256 字节）」时，切点仍可能把凭据拦腰截断。规格的
   Clarifications 与「范围之外」已写明；如需更强保证，后续可改为「按模式前缀回溯」的切分策略。
2. **跨行模式**：`-----BEGIN … PRIVATE KEY-----` 这类跨行块只在同一行内匹配，与现有逐行脱敏口径一致。
3. **`TOOL_OUTPUT` 不进历史**：不落库、不支持断线回放；断线重连仍只看 `RUN_TERMINAL` 快照（018 既有语义）。
4. **`runs.last_seq` 不含增量行号**：`TOOL_OUTPUT` 不更新 `last_seq`，重启对账时用 `TOOL_FINISHED` 追上；
   这使「部分输出」判定粒度仍是工具级而非行级，属有意取舍（避免行级写库）。
5. **管理台无前端单测**：类型正确性由 `vue-tsc --noEmit`（`npm run build` 前置）保证，逻辑分支见 §3 矩阵。

## 8. 待协调者处理

按 039 的先例，以下两处由**协调者统一更新**，本任务未改，避免并行分支冲突：

- `docs/reports/SableOS-阶段一待办与-PRD-核查.md` §6.11 第 4、5 条（实时发布 / 无换行尾段）的勾选与落点；
- `AGENTS.md` §10-B 的已落地索引行。
