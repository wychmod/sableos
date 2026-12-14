# Implementation Plan: 终端识别代码块与表格，保留代码原文并按块缓冲

**Branch**: `wychmod/spec-053` | **Date**: 2026-12-13 | **Spec**: [spec.md](./spec.md)

**Input**: Feature specification from `/specs/053-terminal-markdown-blocks/spec.md`

## Summary

两条待办共用一条渲染链路：**`TEXT_DELTA` → 行切分 → 块状态机 → 排版输出**。

1. **块状态机（新增 `MarkdownBlockRenderer`）**：正文 / 围栏代码块 / 表格三态。正文仍走既有行内规则；
   围栏内原文逐字节保留（TTY 只加统一颜色）；表格按可见宽度对齐（东亚宽字符按 2 列）。
2. **可见宽度（新增 `TerminalDisplayWidth`）**：自实现常用 East Asian Width 区间，零依赖。
3. **行内规则开放复用**：`AnsiMarkdownFormatter` 把 `inlineTty` / `inlinePlain` 由 `private` 提为包内可见，
   块渲染器直接调，**行内规则仍只有一份**。
4. **按块缓冲（改 `RunEventRenderer`）**：`renderTextLine` 改为把整行交给块渲染器并输出其返回的行；
   `flushPending()` 在吐出未换行残段之后**再** flush 未闭合块——工具事件与运行终态仍先 flush 再渲染，
   及时性语义不变。

## Technical Context

**Language/Version**: JDK 21（`maven.compiler.release=21`）。

**Primary Dependencies**: **零新增第三方依赖**；只用 `java.util.regex`、`java.util.ArrayList`、`Character`。

**Storage**: **零新增表、零新增 Flyway 迁移**（最高仍 V20）。排版只影响终端显示，不落库、不改会话与审计原文。

**Testing**: JUnit 5 + AssertJ。`MarkdownBlockRendererTest`（10 条，纯块渲染）+
`RunEventRendererBlockBufferingTest`（6 条，事件流与缓冲）。既有 31 条渲染相关用例零改动。

**Target Platform**: Linux / Windows / macOS 的等宽终端；`--plain` 与重定向场景同样正确（零 ANSI）。

**Project Type**: Maven 多模块单体（9 模块，不新增模块）。

**Performance Goals**: 每条 `TEXT_DELTA` 只做行切分与状态判定；表格排版 O(行数 × 列数) 的宽度扫描，
块结束后一次完成。无第三方解析器、无回溯正则。

**Constraints**:

- **只改 `sableos-channel-cli`**，不新增模块、不改 `sableos-core` 契约。
- 前端零改动（**不碰** `sableos-web/src/main/frontend/`）。
- CRLF 净化保持 `value.replaceAll("[\r\n]", "_")` 字面写法（本规格不改任何净化点）。
- 不用 `synchronized` 包任何调用：块渲染器非线程安全，由 `RunEventRenderer` 已有的 `ReentrantLock` 写锁独占。
- 不引入非 JDK 21 特性；PMD 以 Java 17 语法解析，避免 Java 18–21 的 `*语法*`。
- PMD / Checkstyle / Spotless 门槛全部要在新增文件上过；宽字符区间常量不得写成魔法值。

**Scale/Scope**: 2 个新类（`MarkdownBlockRenderer`、`TerminalDisplayWidth`）、2 处小改动
（`AnsiMarkdownFormatter` 两个方法可见性、`RunEventRenderer` 的一处方法体）、2 个新测试类、16 条新用例。

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-check after Phase 1 design.*

| 原则 | 判定 | 依据 |
| --- | --- | --- |
| I. JDK 21 + Boot 3.x 单体 | ✅ PASS | 不新增模块与依赖；只用 JDK 21 集合与 `String.repeat` |
| II. 自实现 ReAct 循环 | ✅ PASS | 不触碰循环引擎；只改终端渲染 |
| III. Spring AI 只用一半 | ✅ PASS | 不涉及 provider 与 tool 调度 |
| IV. Provider 显式映射 | ✅ PASS | 不改 `ProviderService` |
| V. Tool 单模块 + Agent 目录归 core | ✅ PASS | 不新增模块 |
| VI. 审计 day one 落库 | ✅ PASS | 只改显示，`sessions.messages_json` 与审计原文零改动 |
| VII. Sandbox 接口先行 | ✅ PASS | 不触碰沙箱 |
| VIII. 范围收敛 | ✅ PASS | 纯终端呈现能力，不引入治理功能；只影响 `sableos chat` |
| IX. 每个 US 可演示 | ✅ PASS | US1 / US2 由纯块渲染测试演示；US3 由事件流测试演示 |

**Verdict**: **PASS**（无宪章违例，无需豁免）。

## Project Structure

### Documentation (this feature)

```text
specs/053-terminal-markdown-blocks/
├── spec.md              # 本特性规格（含 Clarifications）
├── plan.md              # 本文件
├── tasks.md             # 任务与勾选
└── acceptance-report.md # 验收结论、用例数、命令与结果
```

### Source Code (repository root)

```text
sableos-channel-cli/src/main/java/com/sableos/channel/cli/
├── TerminalDisplayWidth.java     # 新增：可见宽度（East Asian Width 常用区间 + 组合符归零）
├── MarkdownBlockRenderer.java    # 新增：正文 / 围栏 / 表格三态块状态机
├── AnsiMarkdownFormatter.java    # 修改：inlineTty / inlinePlain 提为包内可见（行内规则复用）
└── RunEventRenderer.java         # 修改：hold 块渲染器；renderTextLine 委托；flushPending 收尾块

sableos-channel-cli/src/test/java/com/sableos/channel/cli/
├── MarkdownBlockRendererTest.java          # 新增：10 条（块渲染 + 宽度）
└── RunEventRendererBlockBufferingTest.java # 新增：6 条（事件流 + 缓冲 + 收尾）
```

**Structure Decision**: 全部落在既有的 `sableos-channel-cli` 模块里——这两条待办的对象就是该模块的
`AnsiMarkdownFormatter` 与 `RunEventRenderer`。不新增模块、不动 core 契约、不动前端。

## 关键设计

### 1. 为什么块渲染是独立类，而不是继续扩 `AnsiMarkdownFormatter`

`AnsiMarkdownFormatter` 的签名是「一个 `String` 进、一个 `String` 出」，表达不了「多行进、一块出」。
若把块状态放进静态字段，两条并发 CLI 订阅（DETAIL 与 COMPACT 或两个渲染器）会互相串味。
新类**实例持有**块状态，由 `RunEventRenderer` 在既有写锁内独占使用——线程模型与现在完全一致，
既有的 `@SuppressWarnings("PMD.SwitchStatementRule")` 与锁内顺序均不变。

行内规则没有复制第二份：`inlineTty` / `inlinePlain` 只把可见性从 `private` 提到包内，
`formatTty` / `formatPlain` 的单行入口与行为**零改动**（既有测试仍覆盖它们）。

### 2. 为什么块收尾挂在 `flushPending()` 上

`RunEventRenderer` 里「非文本事件先 flush 再渲染」的语义全部集中在一个方法上：
`RUN_ACCEPTED` / `TOOL_STARTED` / `TOOL_FINISHED` / `MODEL_REQUESTED` / `RUN_WAITING` / `RUN_RESUMED` /
`RUN_TERMINAL` 七个分支、加上换 `runId` 的入口，都调 `flushPending()`。把块收尾追加到该方法末尾，
一次改动就覆盖了「工具进度及时显示」「中断/结束不丢字」「换轮不混入」三条要求，且不需要在 switch 里
新增任何分支——**事件处理结构零变化**，回归面最小。

`flushPending()` 的两段顺序是有意的：**先**吐出 `pendingText` 的未换行残段（它是新的一行，可能是正文也可能
开启块），**再** flush 块。反过来会把残段错当成「块里的最后一行」之外的正文，顺序就错了。

### 3. 表格：判定行与等宽

表格的判定必须看第二行（分隔行）——这是「按块缓冲」的直接理由：只看第一行 `| a | b |` 无法区分
「表格表头」与「正文里恰好以竖线开头的一句话」。

分隔行生成规则刻意**按列宽动态生成**而不是固定 `---`：

| 对齐 | 生成 | 门槛 |
| --- | --- | --- |
| LEFT | `DASH.repeat(width)` | 任意 |
| RIGHT | `DASH.repeat(width - 1) + ":"` | width ≥ 2 |
| CENTER | `":" + DASH.repeat(width - 2) + ":"` | width ≥ 3 |

初版写成固定 `---` 时，右对齐列的边框会错位（实测：`| ------ | ----: |` 比数据行长一列），
已被「所有行可见宽度相等」的断言钉住。

### 4. 宽字符：常用区间而非全表

`TerminalDisplayWidth` 覆盖的区间与理由写进了类注释：不搬 Unicode East Asian Width 全表（上万行数据、
每次改动都要重新同步版本），只列终端表格真正会遇到的范围；Ambiguous 宽度的少量符号按 1 列，
属有意的精度取舍。组合附加符号按 0 列是必须的（`e` + U+0301 若按 2 列算，所有含组合符的列都会多一格）。

### 5. 零回归的边界

- `sableos run` 的 text / JSON / JSONL 走 `SingleRunOutputWriter`，不经过 `RunEventRenderer`——零影响。
- COMPACT / DETAIL 的**工具进度行**分支一行未改；正文块排版与视图无关（测试钉住两视图逐字节相等）。
- `TerminalViewMode`、`TerminalRenderMode`、`CliChannel` 零改动。

## Complexity Tracking

无宪章违例，无复杂度豁免。
