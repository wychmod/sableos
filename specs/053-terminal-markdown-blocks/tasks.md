# Tasks — 终端识别代码块与表格，保留代码原文并按块缓冲（053-terminal-markdown-blocks）

**Status**: 全部实现，全量门禁绿

> 按 [spec.md](./spec.md) 的 FR-001 ~ FR-016 拆分。US1 / US2 共用同一个块状态机，因此串行推进：
> 可见宽度（T1）→ 块状态机（US1 / US2）→ 事件流按块缓冲（US3）→ 回归与门禁。
> 每一步都能单独跑 `mvn -pl sableos-channel-cli -Dtest=MarkdownBlockRendererTest test`。

## 1. 开工与基线（H0）

- [x] T001 核对现状：`AnsiMarkdownFormatter` 逐行渲染、只有标题 / 列表 / 粗体 / 行内代码四个正则；
      围栏行被直接返回空串，块内内容因此走行内规则（plain 会吃掉 `#` 与 `**`）。
      `RunEventRenderer.renderTextLine` 逐行输出、`flushPending()` 只处理未换行残段；
      七处非文本事件分支都已先 `flushPending()`。确认**零 Flyway 迁移**（最高 V20）、**零前端改动**。
- [x] T002 基线实测：`mvn -B verify -Dowasp.skip=true` 全绿，**Surefire 1901 + Failsafe 8**，0 失败、skipped 1。

## 2. 可见宽度（FR-007，阻塞表格）

- [x] T003 新增 `TerminalDisplayWidth`：`width(String)` / `codePointWidth(int)`；
      CJK / 假名 / 谚文 / 全角 / Emoji 记 2 列，组合附加符号与零宽字符记 0 列，控制符 0 列，其余 1 列。
      类注释写清「不搬全表、Ambiguous 按 1 列」的取舍。常量全部提取，避免 P3C 魔法值违规。

## 3. US1 — 围栏代码块保留原文（P1，FR-001 ~ FR-004）

- [x] T004 新增 `MarkdownBlockRenderer` 的三态骨架（TEXT / CODE / TABLE）与 `acceptLine` / `flush` 入口。
- [x] T005 围栏识别：前导空格 ≤ 3、``` 或 ~~~、至少 3 个字符；记录开启字符与长度。
- [x] T006 围栏内逐行缓冲、**原样输出**；闭合要求同字符且长度不短于开启行（块内较短的 ``` 不提前闭合）。
- [x] T007 TTY 每行套统一颜色前缀、plain 零 ANSI；`inlineTty` / `inlinePlain` 由 `private` 提为包内可见，
      行内规则不复制第二份。

## 4. US2 — 表格按列对齐（P1，FR-005 ~ FR-008）

- [x] T008 表格判定：连续 `|` 行 + 第二行为合法分隔行；否则原样逐行输出（不伪造表格）。
- [x] T009 单元格切分按未转义 `|`，`\|` 还原为字面竖线；首尾空段丢弃。
- [x] T010 列宽取可见宽度最大值；分隔行**按列宽动态生成**（左全横线 / 右末位冒号 / 居中两端冒号），
      保证分隔行与数据行等宽。
- [x] T011 TTY 表头加粗：先补齐后加样式，ANSI 不计入宽度；剥掉转义后与 plain 逐字节相等。
- [x] T012 表格被非表格行打断时：先排版输出整块，再把该行按正文规则处理，顺序不变。

## 5. US3 — 按块缓冲与收尾（P2，FR-009 ~ FR-014）

- [x] T013 `RunEventRenderer` 持有一个 `MarkdownBlockRenderer`（构造时按 `renderMode` 定 TTY）。
- [x] T014 `renderTextLine` 改为委托块渲染器并逐行输出其返回结果——完整正文行仍立即输出。
- [x] T015 `flushPending()` 追加块收尾：**先**吐未换行残段，**再** flush 未闭合块；
      七处非文本事件分支与换 `runId` 入口因此自动覆盖，事件处理结构零变化。
- [x] T016 未闭合围栏收尾按原文逐行输出（TTY 仍套颜色）；未结束表格「已成型则排版、未成型则原样」。
- [x] T017 换 `runId` 时块状态同 `pendingText` / `toolOutputCarry` 一起清空，下一轮不混入。

## 6. 测试与门禁

- [x] T018 [US1+US2] `MarkdownBlockRendererTest` 10 条：plain 原文逐字节、TTY 剥 ANSI 后相等、波浪号与长围栏、
      未闭合 flush、中文列对齐与等宽、TTY 表头对齐、表格后接正文、单行不伪造表格、转义竖线、可见宽度。
- [x] T019 [US3] `RunEventRendererBlockBufferingTest` 6 条：六段 `TEXT_DELTA` 切在围栏与分隔行中间、
      工具事件穿插不吞缓冲、未闭合围栏终态收尾、换 run 不混入、TTY 与 plain 剥 ANSI 后相等、两视图一致。
- [x] T020 回归：`CliRunEventRenderingAndInputTest` 12 条、`RunEventRendererToolOutputTest` 5 条、
      `CliChannelTest` 7 条、`CliCompletionAndShortcutAuthzTest` 3 条、`CliInteractiveSessionSelectTest` 4 条
      **一行未改、全绿**（模块合计 47 条）。
- [x] T021 `mvn spotless:apply` → `mvn -B verify -Dowasp.skip=true` 全绿：Surefire **1917**（基线 1901 + 16）
      + Failsafe **8**，0 失败、skipped 1；Checkstyle / PMD / SpotBugs 零违规。
- [x] T022 出 `acceptance-report.md`：验收结论、用例数、命令与结果、四组验收矩阵。

## 完成判据

- `mvn -q -B verify -Dowasp.skip=true` 全绿，测试数 ≥ 基线 1901；
- 四件产物齐全（spec / plan / tasks / acceptance-report）；
- **零 Flyway 迁移、零新依赖、零前端改动**；
- 代码块在 TTY 与 `--plain` 下逐字节一致，表格对齐且 plain 无颜色控制符。
