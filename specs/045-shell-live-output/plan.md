# Implementation Plan: shell 实时发布脱敏后的命令输出

**Branch**: `wychmod/spec-045` | **Date**: 2026-12-11 | **Spec**: [spec.md](./spec.md)

**Input**: Feature specification from `/specs/045-shell-live-output/spec.md`

## Summary

三条待办共用一条链路：**工具侧按通道切分 → core 侧脱敏并发布 → 018 事件总线 → CLI / 管理台渲染**。

1. **core（端口与适配）**：新增非终态 `RunEventType.TOOL_OUTPUT`；新增 `ToolOutputPublisher` 端口与
   `ToolOutputStream` 枚举；新增 `ToolOutputContext`（普通 `ThreadLocal`，携带 `toolCallId` / `toolName` / 发布口）；
   新增 `RunEventToolOutputPublisher`（用 `SensitiveDataSanitizer` 脱敏后经 `RunEventSink` 发事件）。
   `ToolExecutor.withAgentContext` 在执行工具前安装上下文、`finally` 恢复原值（与 `ToolExecutionContext` 同一先例）。
2. **tool（`ShellTools`）**：每路排空线程各持一个 `StreamingOutputPump`：按 `\n` 切行、超长行保留 `CARRY` 字节
   再切块、超发布上限只发一次截断提示、读到 EOF / 调用方收尾时把残段发一次。发布口缺失时 pump 根本不建，
   039 路径零变化。
3. **CLI（`sableos-channel-cli`）**：`RunEventRenderer` 在 DETAIL 视图按 `[stdout] ` / `[stderr] ` 前缀逐行渲染，
   残段在 `TOOL_FINISHED` 到达时补一行；COMPACT 不新增输出；PLAIN 零 ANSI。
4. **Web（`sableos-web/src/main/frontend`）**：`RunProgressPanel` 工具条目增加实时输出块（每通道保留最后
   4096 字符），`SessionsPage` / `AgentDetailPage` 投影 `TOOL_OUTPUT` 并按 `toolCallId` 回填。

## Technical Context

**Language/Version**: JDK 21（`maven.compiler.release=21`）；前端 TypeScript 5.7 `strict` + Vue 3.5。

**Primary Dependencies**: 零新增第三方依赖；零新增前端依赖。

**Storage**: **零新增表、零新增 Flyway 迁移**（当前最高 V20）。`TOOL_OUTPUT` 只走进程内 `RunEventBus`；
高频增量事件**不写 `runs.last_seq`**（每次行级 `noteProgress` 都是一次 UPDATE，10k 行命令会把库打爆），
序号仍单调递增，`TOOL_FINISHED` 会把 `last_seq` 一次性追上。

**Testing**: JUnit 5 + AssertJ；`sableos-tool` 的 `ShellToolsOutputPublisherTest`（真实进程 + 回调时序）、
`sableos-core` 的 `RunEventToolOutputPublisherTest`（脱敏 / 负载形状 / 无 sink 静默）、
`sableos-channel-cli` 的 `RunEventRendererToolOutputTest`。前端由 `npm run build` 的 `vue-tsc --noEmit` 证明类型正确，
逻辑分支写进 `acceptance-report.md`。

**Target Platform**: Linux / Windows / macOS 单机与 CI。

**Project Type**: Maven 多模块单体（9 模块，不新增模块）。

**Performance Goals**: 每行输出一次事件（合并在行边界，不做逐字节发布）；发布上限默认 32 KiB/通道；
发布路径的异常被吞掉并停用该通道（发布是旁路）。

**Constraints**:

- `ArchitectureTest` 红线：**不得**新增 `core → tool` 依赖边；端口在 core 定义、tool 消费（与 021 / 025 同向）。
- 跨线程一律显式传引用：`StreamingOutputPump` 由 `shell()` 创建并作为参数传给 `drain(...)`，
  不用 `InheritableThreadLocal`、不新增 `TaskDecorator`。
- 不得用 `synchronized` 包阻塞调用；pump 内部用 `ReentrantLock`，且锁内只做内存拷贝与小段发布。
- 039 的 `drain(InputStream, int)` 有界保留、截断标记与统一 deadline **语义零改动**；既有 17 条
  `ShellToolsTest` 与 `ShellToolProperties` 三参构造调用**一行不改**（新增分量通过兼容构造器保留）。
- CRLF 净化的 `replaceAll("[\r\n]", "_")` 字面形态不动（本规格不改任何净化点）。
- 前端禁用 `v-html`；`static/admin/**` 是入库构建产物，必须手工 `npm ci && npm run build`。

**Scale/Scope**: 1 个新枚举值、4 个新 core 类型、1 个 tool 侧 pump、1 个 CLI 渲染分支、3 个 Vue 文件 + 2 个页面。

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-check after Phase 1 design.*

| 原则 | 判定 | 依据 |
| --- | --- | --- |
| I. JDK 21 + Boot 3.x 单体 | ✅ PASS | 不新增模块、不新增依赖；虚拟线程沿用既有 `DRAINER` |
| II. 自实现 ReAct 循环 | ✅ PASS | 事件从工具层经既有 `RunEventSink` 发布，不引入 Spring AI Agent 抽象 |
| III. Spring AI 只用一半 | ✅ PASS | 不触碰 `internalToolExecutionEnabled`；工具调度仍由 `ReActLoop` + `ToolExecutor` 独占 |
| IV. Provider 显式映射 | ✅ PASS | 不改 `ProviderService` |
| V. Tool 单模块 + Agent 目录归 core | ✅ PASS | pump 落在 `sableos-tool`，端口在 `sableos-core`，无新模块 |
| VI. 审计 day one 落库 | ✅ PASS | `tool_invocations` 写入路径零改动；只跳过高频事件的 `runs.last_seq` 更新 |
| VII. Sandbox 接口先行 | ✅ PASS | 不触碰沙箱与白名单 |
| VIII. 范围收敛 | ✅ PASS | 只是运行事件的呈现能力，不引入治理功能 |
| IX. 每个 US 可演示 | ✅ PASS | US1~US4 由后端单测与 CLI 测试演示；US5 由 039 既有 17 条用例演示零回归 |

**Verdict**: **PASS**（无宪章违例，无需豁免）。

## Project Structure

### Documentation (this feature)

```text
specs/045-shell-live-output/
├── spec.md              # 本特性规格（含 Clarifications）
├── plan.md              # 本文件
├── tasks.md             # 任务与勾选
└── acceptance-report.md # 验收结论、用例数、命令与结果
```

### Source Code (repository root)

```text
sableos-core/src/main/java/com/sableos/core/
├── run/RunEventType.java                       # 修改：新增 TOOL_OUTPUT（TOOL_FINISHED 之后、RUN_TERMINAL 之前）
├── run/RunCoordinator.java                     # 修改：TOOL_OUTPUT 不写 runs.last_seq（高频增量）
└── tool/
    ├── ToolOutputPublisher.java                # 新增：发布口端口（core 定义、tool 消费）
    ├── ToolOutputStream.java                   # 新增：STDOUT / STDERR（payload 里写小写）
    ├── ToolOutputContext.java                  # 新增：普通 ThreadLocal，携带 toolCallId + toolName + 发布口
    ├── RunEventToolOutputPublisher.java        # 新增：SensitiveDataSanitizer + RunEventSink 适配
    └── ToolExecutor.java                       # 修改：withAgentContext 内安装 / 恢复 ToolOutputContext

sableos-tool/src/main/java/com/sableos/tool/builtin/
├── StreamingOutputPump.java                    # 新增：按行切分 + carry + 发布上限 + 尾段兜底
├── ShellTools.java                             # 修改：两路 drain 各接一个 pump；收尾时 close
└── ShellToolProperties.java                    # 修改：新增 publish-max-bytes（保留三参兼容构造器）

sableos-channel-cli/src/main/java/com/sableos/channel/cli/
└── RunEventRenderer.java                       # 修改：DETAIL 渲染 TOOL_OUTPUT，残段在 TOOL_FINISHED 收口

sableos-web/src/main/frontend/src/
├── components/RunProgressPanel.vue             # 修改：工具条目实时输出块（每通道 4096 字符）
├── pages/SessionsPage.vue                      # 修改：投影 TOOL_OUTPUT
├── pages/AgentDetailPage.vue                   # 修改：投影 TOOL_OUTPUT
└── i18n/messages/en.ts                         # 修改：新增文案英文条目

sableos-boot/src/main/resources/application.yaml # 修改：sableos.tools.shell.publish-max-bytes 注释与默认值
sableos-web/src/main/resources/static/admin/**   # 重建产物
```

**Structure Decision**: 沿用既有 9 模块布局——端口在 `sableos-core`（依赖倒置，tool 已有 core 的 compile 依赖），
切分逻辑在 `sableos-tool` 的 `builtin`，呈现分别在 `sableos-channel-cli` 与 `sableos-web` 前端。

## 关键设计

### 1. 为什么端口在 core 而不是在 tool

`sableos-tool` 已经 compile 依赖 `sableos-core`（`FileTools` / `DelegationTools` 直接用 `RunContext`），
`ArchitectureTest` 禁止的是反向边。把 `ToolOutputPublisher` 放在 `com.sableos.core.tool` 有两个好处：
脱敏规则只有一份（`SensitiveDataSanitizer` 在 core），核心的 `ToolExecutor` 也才能安装上下文；
tool 侧只依赖接口，换发布通道（SSE / JSONL / 测试替身）不需要动工具。

### 2. 为什么先在 tool 侧切行、再在 core 侧脱敏

跨块凭据的漏洞出在**切分点**：`token: sk-` 与 `abcdefghijklmnop` 分属两块时，逐块匹配都匹配不上。
切分发生在有流的一方（`ShellTools` 的排空线程），因此行边界必须在**发布之前**确定；而一旦整行到达发布口，
脱敏就可以整行一次做。若在 tool 侧脱敏，规则会被抄第二份且必然与 core 漂移。

超长行（无换行、超过发布上限）按 `CARRY = 256` 字节保留尾部再切：`ghp_` + 16、`AKIA` + 16、
`authorization: bearer <token>` 等内置模式的最长可能匹配都远小于 256，切点不会把凭据拦腰截断。
单行超过「发布上限 + carry」时仍有理论窗口，规格的 Clarifications 与「范围之外」已写明，不夸大。

### 3. 两个独立的界

| 界 | 配置 | 默认 | 决定什么 |
| --- | --- | --- | --- |
| 保留上限（039） | `stdout-max-bytes` / `stderr-max-bytes` | 64 KiB / 通道 | **模型最终看到**的结果 JSON |
| 发布上限（045） | `publish-max-bytes` | 32 KiB / 通道 | **事件流里推出去**的增量 |

发布超限不改变保留路径：命令照常完整排空，`stdoutTruncated` / `exitCode` / `terminationStatus` 口径不变。

### 4. 尾段只发一次

`StreamingOutputPump.close()` 在锁内把 `closed` 置位并发布残段。三条路径都会调它：
排空线程读到 EOF（正常退出）、调用方在超时 / 中断路径收集完输出后（`KILL_GRACE` 之后）。
第二次调用直接返回。因为 `drain` 任务在未来完成之前就已经 `close`，正常路径下尾段必然早于
`TOOL_FINISHED`；超时路径由调用方在组装 `CommandResult` 之前 `close`，同样早于事件收尾。

### 5. 无发布口时零变化

`ShellTools.shell` 先读 `ToolOutputContext.current()`；为 `null` 时构造 `null` pump，`drain` 走 039 原路径
（不建 buffer、不计数、不发布）。这条判据同时覆盖单测直接调用、`sableos run` 之外的轻量入口与
`ToolExecutor` 无事件口的情形。

### 6. 高频事件不写 `runs.last_seq`

`RunCoordinator.emit` 每发一条事件都会 `store.noteProgress(...)`（一次 UPDATE）。行级增量会把
10k 行命令变成 10k 次 UPDATE，而 `last_seq` 只服务「重连 / 重启后判断是否有部分输出」——下一次
`TOOL_FINISHED` 就会把它追上。因此 `TOOL_OUTPUT` 走「分配序号、发布、跳过 `noteProgress`」分支，
其余事件类型行为不变。

## Complexity Tracking

无宪章违例，无复杂度豁免。
