# 功能规格 — PR #50 复审遗留整改（P-1 与 N-1 ~ N-8）

**Feature**: `049-review-followups`

**Created**: 2026-12-11

**Status**: Implemented

**Input**: `review-050` 独立审核报告。PR #50 已合并进 `main@62b74c7`，本规格处理它留下的
**1 项 pre-existing（P-1）**与 **8 项 nit（N-1 ~ N-8）**。

## 背景与目标

PR #50（041–048 批次）合并后，独立复审留下九条问题。它们都不是新功能，而是「已交付能力在两个边界上不对」：

- **P-1（pre-existing，最重要）**：`PromptBuilder` 在有 ACTIVE 会话摘要、但本轮可用历史预算连摘要段都装不下时，
  `usableSection` 返回 `null`，**覆盖边界却仍然前移**。于是 `selectRecentHistory` 从该边界起装历史，
  覆盖区那段既没进摘要、也没进历史——**静默丢段**。同一时刻诊断把这些单元标成 `SUMMARY_COVERED`，
  读诊断的人会以为「内容已进摘要」，与事实相反。`f867e0c` 基线同样如此，属 019 起的既有缺陷。
- **N-1 ~ N-8** 是同一批交付里的措辞、可观测性、通道语义、文档口径与线程上下文恢复问题。

本规格**逐条处置**，每条都要有可验证的落点。

## Clarifications

### Session 2026-12-11

- **Q：P-1 选哪条修法——回退覆盖边界，还是压缩摘要段？**
  **A：回退覆盖边界（方案 ①）**。改动小、语义最直白：摘要段没注入，那段历史就重新走 `selectRecentHistory`
  的裁剪路径，`coveredUnitCount` 退到 0。方案 ②（按缩减阶梯压缩摘要注入）会**引入一条新的压缩路径**，
  并让「摘要正文被截断」成为一个需要额外解释的状态；而且摘要本身的压缩已经有 019 的有界裁剪兜底
  （未覆盖历史 + 摘要失败时退回纯裁剪）。选 ① 之后「覆盖区会不会消失」变成可机械验证的问题：
  **每个被覆盖单元要么在上下文里、要么被诊断为 `SUMMARY_NOT_INJECTED`**。
- **Q：方案 ① 会不会破坏 019 的三重锚定？** **A：不会，且这一点在实跑中已验证**。
  三重锚定（`covered_until_index` + `covered_digest` + `history_version`）锚的是**落库记录**，
  `applySummary` 只决定「本轮怎么渲染」。本规格不改 `saveActive` 的写入参数、不改 `isValid` 的校验、
  也不改 `HistoryUnit.digest`。`SummaryCoverageConsistencyTest` 原有 4 条与新增 1 条全部通过。
- **Q：诊断原因要新增枚举值，读取侧会不会不兼容？** **A：不会**。`reason` 在各层都是
  `enum.name()` 拼成的字符串（`ContextDiagnosticsView.Decision.reason`），新增值只出现在新数据里；
  旧语义不变——`SUMMARY_COVERED` 仍在「摘要段真的注入」时使用。
- **Q：N-5 的 `replaceAllFlags` 是布尔数组，会不会违反「最小化」？** **A：不会**。
  布尔值不含正文，也不携带可还原正文的信息；它是 048 Clarification 已经**承诺过**的字段
  （「条数 + 每条 `replaceAll`」），实现初版漏掉，属实现向规格补齐。非布尔取值折 `false`，
  原值一律不透传——否则模型写 `replaceAll: "<正文>"` 就能从标志位漏正文。
- **Q：N-7 只改文档不改实现，够吗？** **A：够，且这是 046 已声明的取舍**。046 明确「去重按相对路径文本判等，
  不做 `toRealPath`」，理由是规则文件不跟随软链、避免热路径 IO。真正缺的是**把代价写清楚**，
  于是本规格在 046 spec 与 `ContextLoader` 类注释里都写明「同一文件的相对 / 绝对两种写法不去重」。
- **Q：N-6 要不要加签名？** **A：不要**。加 MAC / 版本签名会引出密钥管理与轮换，超出本批范围；
  本规格只把「三键是提高门槛、不是完整性校验」写进注释与 spec。
- **Q：N-3 为什么要逐行加前缀？** **A：两路输出在同一折叠块里交错时，块级标签滚出视口就失效**。
  CLI 侧 `RunEventRenderer` 是逐行 `[stdout]` / `[stderr]` 前缀，管理台对齐它。

## User Scenarios & Testing

### 用户故事 1 — 摘要装不下时覆盖区不消失（P1，P-1）

作为维护者，我要保证「摘要说覆盖了前 N 条」不等于「那 N 条可以从上下文里消失」。

**独立验收** 造一条长 ACTIVE 摘要 + 紧预算，断言覆盖区单元要么回到上下文、要么被显式诊断为未注入。

**验收场景**

1. 给定 ACTIVE 摘要通过有效性校验、但摘要段估算超过本轮可用历史预算，当组装上下文时，
   `request().content()` 不含摘要正文，且覆盖区至少有一个单元回到上下文。（FR-001）
2. 同一情形下，诊断的 `summaryCoveredUntilIndex` 为 0，且**没有**任何 `SUMMARY_COVERED`。（FR-002）
3. 同一情形下，每个最终不在上下文里的覆盖区单元都记 `SUMMARY_NOT_INJECTED`，
   其 `[startIndex, endIndex)` 与 `HistoryUnit` 边界逐项相等。（FR-003）
4. 摘要段能正常注入时行为完全不变：覆盖区记 `SUMMARY_COVERED`、`summaryCoveredUntilIndex` 等于 ACTIVE 边界。（FR-004）

### 用户故事 2 — 拒绝理由说清「是位置错了，不是没登记」（P2，N-1）

作为运维，我要能照着拒绝理由改对配置。

**验收场景**

1. `git status -C /repo`：拒绝理由含「全局选项」「必须位于子命令」「之前」，且**不含**「未获准选项」。（FR-005）
2. 子命令之后出现一个**既不是全局选项也不是子命令选项**的 token：理由仍是「未获准选项」。（FR-006）

### 用户故事 3 — 守卫异常可观测（P2，N-2）

**验收场景**

1. 守卫抛异常时，`ToolExecutor` 记一条 WARN，含异常简单类名与净化后的 message，且不含任何参数原文。（FR-007）
2. message 里的换行被净化成 `_`，日志仍是单行。（FR-008）

### 用户故事 4 — 管理台两路输出分通道（P2，N-3）

**验收场景**

1. `TOOL_OUTPUT` 的 `stream` 决定追加到哪个通道；两路各自保留最后 4096 字符，互不挤占。（FR-009）
2. 渲染时两路分别带 `[stdout]` / `[stderr]` 前缀（逐行）。（FR-010）
3. `stream` 缺失或未知：忽略该事件，不猜成 stdout。（FR-011）

### 用户故事 5 — 文档口径对齐（P3，N-4 / N-6 / N-7 / N-5）

**验收场景**

1. 042 与 048 的 spec 各写一条交叉说明：预览含文件变更行、已脱敏但不保证不含业务数据；048 的最小化只覆盖审计表。（FR-012）
2. 048 spec 与 `ToolAuditArgumentMinimizer` 注释写明三键「提高门槛、不是完整性校验」。（FR-013）
3. 046 spec 与 `ContextLoader` 类注释写明「相对 / 绝对两种写法不去重」。（FR-014）
4. `multi_edit` 的 `input_json` 含 `replaceAllFlags`；非布尔取值折 `false`。（FR-015）

### 用户故事 6 — 嵌套执行恢复外层调用标识（P3，N-8）

**验收场景**

1. 内层 `ToolExecutor.execute` 返回后，外层仍能读到自己的 `toolCallId`。（FR-016）
2. 最外层退出后 `toolCallId` 为 `null`（线程复用不串台）。（FR-017）

### 边界情形

- **`applySummary` 走「新摘要已落库但本轮装不下」分支**：仍保持旧边界；旧边界若也装不下，同样按 FR-001 回退。
- **`regeneration.section()` 为 `null`**：等价于「没有可注入的摘要段」，同样回退覆盖边界（不新增第三种状态）。
- **诊断关闭（默认）**：P-1 的回退仍然生效（它影响的是上下文内容，不是诊断）。

## Requirements

### 功能需求

- **FR-001** `applySummary` 在摘要段装不下时返回的 `coveredUnitCount` 为 **0**；`selectRecentHistory`
  从 0 起装历史，覆盖区单元因此回到裁剪路径。
- **FR-002** 覆盖区回退时诊断的 `summaryCoveredUntilIndex` 为 **0**，且不产生 `SUMMARY_COVERED`。
- **FR-003** 新增 `ContextDiagnostics.Reason.SUMMARY_NOT_INJECTED`：摘要未注入时，属于 ACTIVE 覆盖区、
  又因预算没能进入上下文的单元记此原因。
- **FR-004** 摘要段能注入时行为不变：`SUMMARY_COVERED` / `summaryCoveredUntilIndex` / 覆盖边界与 047 一致。
- **FR-005** `ShellArgumentPolicy.check` 的子命令分支：token 命中 `global-options` 但不在子命令选项内时，
  理由为「全局选项 `<token>` 必须位于子命令 `<sub>` 之前」。
- **FR-006** 未命中全局选项的 token 仍走「子命令 `<sub>` 未获准选项 `<token>`」。
- **FR-007** `ToolExecutor.evaluatePreExecutionGuard` 捕获 `RuntimeException` 时记 `LOG.warn`，
  含工具名、异常简单类名、净化后的 message；**不含** `argumentsJson` 原文。
- **FR-008** 该日志的 message 经 `replaceAll("[\r\n]", "_")` 净化（字面形态，见 AGENTS.md §5.3）。
- **FR-009** `SessionsPage` / `AgentDetailPage` 按 `stream` 分流累积；每通道上限 `TOOL_OUTPUT_LIMIT`（4096）。
- **FR-010** `RunProgressPanel` 逐行渲染 `[stdout]` / `[stderr]` 前缀；任一通道有内容才展开折叠块。
- **FR-011** `stream` 缺失或非 `stdout`/`stderr` 时忽略该 `TOOL_OUTPUT` 事件。
- **FR-012** 042 / 048 spec 各补一条交叉说明（范围之外）。
- **FR-013** 048 spec 与 `ToolAuditArgumentMinimizer.isMinimized` javadoc 写明三键边界。
- **FR-014** 046 spec 与 `ContextLoader` 类注释写明相对 / 绝对路径不去重。
- **FR-015** `multi_edit` 的规则增加 `replaceAllFlags`（`CountMode.BOOLEAN_FLAGS`）。
- **FR-016** `ToolExecutor.withAgentContext` 保存进入前的 `toolCallId` 并在 `finally` 恢复。
- **FR-017** 最外层（进入前为 `null`）退出后 `toolCallId` 为 `null`。
- **FR-018** 不新增 Flyway 迁移（最高仍为 V20）；不改 019 三重锚定的落库与校验；core 不依赖 tool。

### 关键实体

- **`AppliedSummary`**（`PromptBuilder` 内部 record）：新增 `notInjectedCoveredUnitCount`。
- **`SummarySection`**（内部 record）：`text == null` 即「本轮没有可注入的摘要段」，调用方必须回退覆盖边界。
- **`ContextDiagnostics.Reason`**：新增 `SUMMARY_NOT_INJECTED`。
- **`ToolOutputState` / `ToolOutputChannel`**（前端）：两路输出的累积状态。
- **`ToolOutputStreamPayload`**（`types/api.ts`）：`TOOL_OUTPUT` 事件的固定形状。

## Success Criteria

- **SC-001** P-1 新增 1 条用例（`SummaryCoverageConsistencyTest`）：覆盖区回退 + 原因区分 + 不丢段。
- **SC-002** N-1 / N-2 / N-5 / N-8 各有新增或加强的断言；N-3 有 `npm run build`（含 `vue-tsc --noEmit`）零错误。
- **SC-003** N-4 / N-6 / N-7 只有文档与注释改动，`git diff` 可核对。
- **SC-004** `mvn -q -B verify -Dowasp.skip=true` 全绿，测试数 ≥ 基线（Surefire 1897 + Failsafe 8）。
- **SC-005** 零新增 Flyway 迁移、零新增第三方依赖、`ArchitectureTest` 通过。

## Assumptions

- P-1 的回退只在「摘要段装不下」时触发；摘要生成 / 落库失败沿用既有处理（保持原边界），不在此列。
- `SUMMARY_NOT_INJECTED` 只用于「本该被摘要承担、但因摘要未注入而缺席」的单元；普通预算不足仍是
  `BUDGET_INSUFFICIENT`。
- 管理台的 4096 上限是**页面上限**，与后端的发布上限（`sableos.tools.shell.publish-max-bytes`）是两个独立的界。
- 本批不改 `ToolInvocationContext` 的线程语义（仍是普通 `ThreadLocal`），只改恢复语义。

## 范围之外

- 不引入摘要段的压缩 / 摘要阶梯（方案 ② 被否决，见 Clarifications）。
- 不给审计行加 MAC 或版本签名（N-6 明确超出范围）。
- 不改 046 的去重键实现（N-7 只补文档）。
- 不改 `run_interactions.prompt_payload_json` 的落库内容（N-4 只补交叉说明）。
- 不改 `ToolAuditArgumentMinimizer` 的其余白名单条目。
- 不新增配置键、不新增 Flyway 迁移、不升级依赖。
