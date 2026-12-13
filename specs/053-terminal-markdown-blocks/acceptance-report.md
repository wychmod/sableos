# 验收报告 — 终端识别代码块与表格，保留代码原文并按块缓冲（053）

**Feature**: `053-terminal-markdown-blocks`

**Date**: 2026-12-13

**Branch**: `wychmod/spec-053`

**Scope**: 阶段一待办 §6.13 的两条未勾项——「识别代码块和表格，保留代码原文」与
「普通文字逐行显示，代码块和表格按块缓冲」。

## 结论

两条全部交付并有自动化留证。`mvn -q -B verify -Dowasp.skip=true` 全绿，Surefire **1918**
（基线 1901，新增 **17** 条）、Failsafe **8**，失败 0、skipped 1（`ArtifactRetentionPostgresIT`
无 PostgreSQL 时 `assumeTrue`，与基线同一处）。
**零新增 Flyway 迁移、零新增第三方依赖、零前端改动。**

## 命令与结果

| 命令 | 结果 |
| --- | --- |
| `mvn spotless:apply` | 通过（格式自动修复后再验证） |
| `mvn -q -B verify -Dowasp.skip=true` | BUILD SUCCESS；Surefire 1918 / 0 失败 / skipped 1；Failsafe 8 / 0 失败 |
| `mvn -B -o -pl sableos-channel-cli -Dtest=MarkdownBlockRendererTest test` | 11 条通过 |
| `mvn -B -o -pl sableos-channel-cli -Dtest=RunEventRendererBlockBufferingTest test` | 6 条通过 |
| `mvn -B -o -pl sableos-channel-cli test` | 48 条通过（31 条既有 + 17 条新增） |
| Checkstyle / PMD（`mvn verify` 内置） | 10 个模块全部 `0 violations` |

测试数按 `target/surefire-reports/TEST-*.xml` 的 `tests` 属性汇总（不读 `.txt`，`@Nested` 会漏计）。

> **环境备注**：最终一轮之前有两次 `mvn verify` 因**主机内存不足**被 JVM 原生 OOM 打断
> （`hs_err_pid*.log`：`Native memory allocation ... failed`），宿主上同时跑着其他工作区的 Maven
> （`spec-050` / `spec-054` / `spec-055`）。这不是代码失败：把 Maven 自身堆压到
> `MAVEN_OPTS="-Xmx384m -XX:MaxMetaspaceSize=256m"` 并等兄弟构建退出后重跑，`EXIT=0` 全绿；
> 崩溃日志已删除，未入库。CI 独立 runner 不存在该竞争。

## 真实终端输出（验收场景实跑）

同一段回答（Python 代码块 + 两列中文表格）经 `RunEventRenderer` 按 `TEXT_DELTA` 逐行喂入，
`TTY_RICH` 与 `PLAIN` 两种模式的输出（`\u001B` 以可见字符表示）：

```text
====== TTY_RICH ======
下面是示例：
[36m# example[0m
[36mdef power():[0m
[36m[0m
[36m    result = 2 ** 3[0m
[36m    return result[0m
| [1m名称  [0m | [1m说明[0m |
| ------ | ---: |
| 依赖   |    3 |
| spring |   12 |

hasAnsi=true

====== PLAIN ======
下面是示例：
# example
def power():
<空行>
    result = 2 ** 3
    return result
| 名称   | 说明 |
| ------ | ---: |
| 依赖   |    3 |
| spring |   12 |

hasAnsi=false
```

（上表 `[36m` / `[0m` / `[1m` 是 `\u001B` 转义的字面展示；实际输出是真正的 ANSI 序列。）

要点：

- `# example` 与 `result = 2 ** 3` 在两种模式下**原文不变**（修复前 plain 会得到 `example` 与 `result = 2 3`）。
- 空行与 4 空格缩进保留。
- 表格行可见宽度一致（中文列按 2 列计），右对齐列紧贴右边框。
- PLAIN 输出 **零** `\u001B`。
- TTY 剥掉 ANSI 后与 PLAIN **逐字节相等**（由 `codeBlockTtyEqualsPlainAfterStrippingAnsi` 与
  `ttyMatchesPlainAfterStrippingAnsi` 钉住）。

## 新增用例（17 条）

### US1 + US2 — 块渲染（`sableos-channel-cli/.../MarkdownBlockRendererTest.java`，11 条）

| 用例 | 钉住的分支 |
| --- | --- |
| `codeBlockPlainKeepsSourceVerbatim` | `# example` / `def power():` / 空行 / 4 空格缩进 / `2 ** 3` 逐字节保留；零 ANSI |
| `codeBlockTtyEqualsPlainAfterStrippingAnsi` | TTY 每行 `\u001B[36m` 前缀；剥 ANSI 后与 plain 逐行相等 |
| `tildeFenceAndLongerFenceAreRecognized` | `~~~` 围栏；4 反引号围栏内 3 反引号不提前闭合 |
| `unterminatedFenceFlushesVerbatim` | 未闭合围栏 `flush()` 按原文输出、幂等（第二次 flush 为空） |
| `tableAlignsColumnsCountingWideCharacters` | 中文列按 2 列；分隔行等宽；**每行可见宽度相等**；右对齐贴右边框 |
| `tableTtyBoldsHeaderWithoutBreakingAlignment` | 表头粗体；剥 ANSI 后与 plain 相等 |
| `tableFlushesBeforeFollowingTextLine` | 表格被正文打断时先整块排版再输出正文，顺序不变 |
| `singlePipeLineIsNotATable` | 只有表头没有分隔行 → 原样输出，不伪造表格 |
| `escapedPipeDoesNotSplitCells` | `a \| b` 是一格（转义竖线不切列） |
| `indentedFenceLikeLineIsTextNotFence` | 前导 4 空格的反引号行不是围栏，**不再整行丢成空串** |
| `displayWidthCoversCommonRanges` | ASCII 1 / 中文 2 / 全角 2 / 组合符 0 / 空串 0 / null 0 |

### US3 — 事件流按块缓冲（`sableos-channel-cli/.../RunEventRendererBlockBufferingTest.java`，6 条）

| 用例 | 钉住的分支 |
| --- | --- |
| `splitDeltasKeepOrderAndEmitEachBlockOnce` | 5 段 `TEXT_DELTA` 分别切在围栏中间与表格分隔行中间；首行正文先出、每块只出一次、顺序正确、plain 零 ANSI |
| `toolEventFlushesOpenFenceBeforeRendering` | 围栏中间来 `TOOL_STARTED`：未闭合围栏先按原文吐出，工具行在其后，代码行只出现一次 |
| `unterminatedFenceIsFlushedOnTerminal` | `RUN_TERMINAL` 时未闭合围栏按原文输出，不丢字不重复 |
| `newRunDoesNotInheritPreviousBlock` | 新 `runId` 前先把上一轮未闭合块收尾，下一轮不混入 |
| `ttyMatchesPlainAfterStrippingAnsi` | 整条链路（正文 + 代码块 + 中文表格）TTY 剥 ANSI 后与 plain 逐字节相等 |
| `blockRenderingIsViewModeIndependent` | COMPACT 与 DETAIL 的正文块输出逐字节相等 |

## 回归（零改动、全绿）

| 用例类 | 条数 | 说明 |
| --- | --- | --- |
| `CliRunEventRenderingAndInputTest` | 12 | 026 的渲染 / 输入仲裁；`## 进度`、`第一段 **高亮**`、工具行与「再见。」全部不变 |
| `RunEventRendererToolOutputTest` | 5 | 045 的 `TOOL_OUTPUT` 渲染（逐行、carry、截断提示、终态兜底） |
| `CliChannelTest` | 7 | 交互循环与会话切换 |
| `CliCompletionAndShortcutAuthzTest` | 3 | 补全与快捷命令授权 |
| `CliInteractiveSessionSelectTest` | 4 | 会话选择 |
| **合计** | **31** | 一行未改 |

## 生产代码改动

| 文件 | 改动 |
| --- | --- |
| `sableos-channel-cli/.../TerminalDisplayWidth.java`（新增） | 可见宽度：常用 East Asian Width 区间（CJK / 假名 / 谚文 / 彝文 / 全角 / CJK 兼容 / Emoji / CJK 扩展 B）记 2，组合附加符号与零宽字符记 0，控制符 0，其余 1 |
| `sableos-channel-cli/.../MarkdownBlockRenderer.java`（新增） | 正文 / 围栏代码块 / 表格三态状态机；`acceptLine` / `flush`；表格等宽排版（动态分隔行、转义竖线、左中右对齐） |
| `sableos-channel-cli/.../AnsiMarkdownFormatter.java` | `inlineTty` / `inlinePlain` 由 `private` 提为包内可见（行内规则复用，不复制第二份）；**删除**「以 ``` 开头的行返回空串」——该判定会让前导 4+ 空格的行静默消失，与「不丢字」冲突 |
| `sableos-channel-cli/.../RunEventRenderer.java` | 新增 `blockRenderer` 字段（按 `renderMode` 定 TTY）；`renderTextLine` 委托块渲染器；`flushPending()` 在吐出未换行残段后 flush 未闭合块（七处非文本事件分支与换 `runId` 自动覆盖，事件结构零变化） |

## 与任务书的前提差异（以代码为准）

1. **任务书说「围栏）。「formatTty / formatPlain 遇到 ``` 行直接返回空串」**——已核实属实，且后果比描述更糟：
   判定用的是 `line.trim().startsWith("```")`，所以**前导 4 个以上空格的行也会命中**并整行消失。
   本规格删除了这条判定（块判定移到 `MarkdownBlockRenderer` 的「前导空格 ≤ 3」规则），
   新增 `indentedFenceLikeLineIsTextNotFence` 钉住「不再整行消失」。
2. **任务书说「不得改变 `TERMINAL` 视图（COMPACT）的既有输出」**——实现上按「工具进度行文案与出现时机不变」
   理解并落实（那些分支一行未改）；**正文块的排版在 COMPACT 与 DETAIL 下一致**，由
   `blockRenderingIsViewModeIndependent` 钉住。若理解为「COMPACT 不应用新的块排版」，那会退化成
   「同一段正文在两种视图下显示不同」，与 026 的既有行为（两种视图正文同样渲染）不符。
3. **任务书许可「`~~~` 围栏」**——已实现，且闭合要求同字符 + 长度不短于开启行。
4. **未改动 `docs/reports/SableOS-阶段一待办与-PRD-核查.md` 的勾选状态**，按协调者要求交回统一处理。

## 已知遗留（有意）

- **不做语法高亮**：引第三方库违反「零新依赖」，自写分词器本待办未要求且必然多语言失真。
  TTY 只给代码块套统一颜色（spec Clarification）。
- **宽字符不全表**：不搬 Unicode East Asian Width 全量区间表；Ambiguous 宽度的少量符号按 1 列，
  极端字体下个别符号可能差一列（取舍写在 `TerminalDisplayWidth` 类注释与 spec Clarification）。
- **表格不嵌套**：单元格内可以有行内代码，但不支持嵌套围栏；表格必须以 `|` 开头（GitHub 风格的
  无边框表格不支持）。
- **首行延迟的边界**：正文行「立即输出」，但**进入围栏/表格后的第一行要等块结束才出现**——
  这是「按块排版」的定义本身（spec Clarification 已写明并接受）。
- **`sableos run` 不受影响**：它走 `SingleRunOutputWriter` 直接写 `reply()` 原文，不经过 `RunEventRenderer`。
- **Web 管理台不在范围**：前端有独立的零依赖 Markdown token 渲染器（029 批次已交付），本规格未改动。
