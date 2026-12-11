# Implementation Plan: PR #50 复审遗留整改

**Branch**: `fix/review-050-followups` | **Date**: 2026-12-11 | **Spec**: [spec.md](./spec.md)

**Input**: Feature specification from `/specs/049-review-followups/spec.md`

## Summary

九条整改，一条主线都不用新增迁移：**「已经声称做到的事，在边界条件下真的做到」**。

1. **P-1（core）** `PromptBuilder.applySummary` 在摘要段装不下时把 `coveredUnitCount` 退到 **0**，
   覆盖区重新走 `selectRecentHistory`；同时把「本该覆盖的单元数」透传给诊断，缺席的单元记
   `SUMMARY_NOT_INJECTED`。`summaryCoveredUntilIndex` 在未注入时为 0。
2. **N-1（tool）** `ShellArgumentPolicy` 子命令分支先判 `global-options`，命中即给「必须位于子命令之前」。
3. **N-2（core）** `ToolExecutor` 守卫异常补 `LOG.warn`（类型 + 净化 message，不带参数原文）。
4. **N-3（web 前端）** `TOOL_OUTPUT` 按 `stream` 分两路累积，各自 4096；面板逐行加通道前缀。
5. **N-4 / N-6 / N-7（文档）** 042 / 048 / 046 spec 与类注释补交叉说明，实现零改动。
6. **N-5（core）** `multi_edit` 白名单加 `replaceAllFlags`（布尔数组，非布尔折 `false`）。
7. **N-8（core）** `ToolExecutor.withAgentContext` 保存并在 `finally` 恢复进入前的 `toolCallId`。

## Technical Context

**Language/Version**: JDK 21（源码与字节码锁定 21；不用 record pattern / pattern switch，PMD 6.55 按 17 级解析）

**Primary Dependencies**: Spring Boot 3.5.16、Jackson 2、logback（测试用 `ListAppender`）；**无新增依赖**

**Storage**: SQLite（默认）+ PostgreSQL 双轨 Flyway（**本规格不新增迁移**）

**Testing**: JUnit 5 + AssertJ + Mockito（core / tool）、`npm run build`（`vue-tsc --noEmit` + vite）

**Target Platform**: 单二进制 fat JAR，Windows / Linux 开发机；管理台 SPA（构建产物入库）

**Project Type**: Maven 多模块单体后端 + 管理台 SPA

**Performance Goals**: 全部改动与既有路径同量级；P-1 的回退只是让历史选择从 0 起算，
**最坏情况多渲染一次被覆盖区**（原本这些单元会被静默跳过），不改变时间复杂度。

**Constraints**:

- 不得破坏 019 三重锚定：不改 `saveActive` 写入参数、不改 `isValid`、不改 `HistoryUnit.digest`
- 不得破坏 047 的默认关闭：P-1 的回退在诊断关闭时也生效（它改的是上下文内容）
- `sableos-core` 不得 import `sableos-tool`（`ArchitectureTest` 红线）
- CRLF 净化保持 `value.replaceAll("[\r\n]", "_")` 字面写法
- 前端禁用 `v-html`；改完必须 `npm ci && npm run build` 并入库产物
- 零新增 Flyway 迁移、零新增配置键

**Scale/Scope**: core 3 个文件（`PromptBuilder` / `ContextDiagnostics` / `ToolExecutor`）+ 1 个 minimizer；
tool 1 个策略类；web 1 个 DTO javadoc；前端 4 个文件；4 份既有 spec 的补充说明；新增 / 加强测试 6 条（core 4 / tool 1 / 前端构建 1）。

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-check after Phase 1 design.*

| 宪章条款 | 本规格的符合性 |
| --- | --- |
| I. JDK 21 + Spring Boot 3.x 单体 | ✅ 只用既有 API；无新依赖 |
| II. 自实现 ReAct | ✅ 不触碰 `ReActLoop`；只改 `PromptBuilder` 的取舍与 `ToolExecutor` 的上下文恢复 |
| III. Spring AI 只用一半 | ✅ 无关，未启用自动 tool 执行 |
| IV. Provider 显式映射 | ✅ 无关 |
| V. Tool 只有一个模块 | ✅ N-1 / N-5 分别在 tool / core，未拆模块；core 不 import tool |
| VI. 审计 day one 落库 | ✅ N-5 只改 `input_json` 的**内容**（加一个布尔数组），不改表结构、不加迁移 |
| VII. Sandbox 接口先行 | ✅ N-1 是参数策略的措辞修正，判定本身不变 |
| VIII. 范围收敛 | ✅ 全部是既有能力的边界修正，未引入新能力 |
| IX. 每个 user story 可演示 | ✅ 见各 US 的独立验收 |

**门禁结论：通过。** 特别核对「零新增 Flyway 迁移」：`db/migration/{sqlite,postgresql}/` 无改动。

## Project Structure

### Documentation (this feature)

```text
specs/049-review-followups/
├── spec.md              # 本功能规格
├── plan.md              # 本文件
├── tasks.md             # 任务拆分
└── acceptance-report.md # 验收报告
```

### Source Code (repository root)

```text
sableos-core/src/main/java/com/sableos/core/
├── prompt/PromptBuilder.java           # P-1：applySection / AppliedSummary / selectRecentHistory
├── prompt/ContextDiagnostics.java      # P-1：Reason.SUMMARY_NOT_INJECTED
├── tool/ToolExecutor.java              # N-2 日志、N-8 恢复外层 toolCallId
└── security/ToolAuditArgumentMinimizer.java  # N-5 布尔标志、N-6 注释

sableos-tool/src/main/java/com/sableos/tool/sandbox/
└── ShellArgumentPolicy.java            # N-1 全局选项位置理由

sableos-web/src/main/java/com/sableos/web/api/dto/
└── ContextDiagnosticsView.java         # P-1：reason 枚举取值文档

sableos-web/src/main/frontend/src/
├── types/api.ts                        # N-3：ToolOutputStreamPayload
├── components/RunProgressPanel.vue     # N-3：ToolOutputState / 逐行前缀
├── pages/SessionsPage.vue              # N-3：按 stream 分路
└── pages/AgentDetailPage.vue           # N-3：按 stream 分路

sableos-core/src/test/java/com/sableos/core/
├── prompt/SummaryCoverageConsistencyTest.java  # P-1 新用例
├── security/ToolAuditArgumentMinimizerTest.java # N-5 断言
├── tool/ToolExecutorGuardTest.java              # N-2 日志断言
└── tool/ToolExecutorTest.java                   # N-8 嵌套用例

sableos-tool/src/test/java/com/sableos/tool/sandbox/
└── ShellArgumentPolicyTest.java        # N-1 措辞断言

specs/042-*/spec.md · specs/046-*/spec.md · specs/048-*/spec.md · specs/047-*/spec.md
                                        # N-4 / N-6 / N-7 与 P-1 枚举语义的文档补充
```

## Phase 0：研究与判定

| 问题 | 结论 |
| --- | --- |
| P-1 选回退还是压缩？ | **回退**。压缩会引入第二条摘要路径，且需要解释「摘要被截断」这个新状态；回退的验收判据是机械的（每个覆盖单元要么在上下文、要么被诊断）。 |
| 回退会不会破坏三重锚定？ | 不会。锚定的是落库记录，本规格只改本轮渲染决策。`SummaryCoverageConsistencyTest` 实跑通过。 |
| 诊断新增枚举值兼容吗？ | 兼容。各层都用 `enum.name()` 字符串。 |
| `replaceAllFlags` 算不算最小化破口？ | 不算。布尔值不含正文；非布尔折 `false`，原值不透传。 |
| 管理台要不要改后端？ | 不用。后端 045 已经按 `stream` 发两路，管理台只是没分路。 |

## Phase 1：改动设计

### P-1 数据流

```text
flexible = availableInput − mandatory
currentTurn = renderCurrentTurn(...)
remaining = flexible − currentTurn.tokens
summary = applySummary(context, remaining)
  ├─ usableSection != null  → AppliedSummary(text, tokens, coveredUnits, applied, 0)
  └─ usableSection == null  → AppliedSummary(null, 0, 0, applied, coveredUnits)
history = selectRecentHistory(context,
            summary.coveredUnitCount(),         // 0 when not injected
            summary.notInjectedCoveredUnitCount(),
            remaining − summary.tokens, refs)
```

`selectRecentHistory` 的 `start = max(0, min(historyStart, currentUnitIndex))`；
`earlier = units[start, currentUnitIndex)`，其中前 `notInjectedCoveredUnits` 个落在
`[start, notInjectedUntil)`，它们若装不下，原因记 `SUMMARY_NOT_INJECTED`。

`buildDiagnostics` 的 `summaryCoveredUntilIndex`：
`summary.coveredUnitCount() <= 0 ? 0 : applied.coveredUntilIndex()`。

### N-1 判定顺序

```text
子命令分支：
  if (!matchesAny(subRule.options(), token))
    if (matchesAny(rule.globalOptions(), token))  → 「全局选项 X 必须位于子命令 sub 之前」
    else                                          → 「子命令 sub 未获准选项 X」
```

### N-5 输出形状

`multi_edit` 的 `input_json` 新增 `"replaceAllFlags": [false, true, false]`；
`editCount`、`path`、`paramsHash`、`minimized` 与既有完全一致。

## Constitution Re-check（Phase 1 之后）

- 迁移目录零改动 ✅
- `ArchitectureTest`：core 未新增 import tool ✅
- `ApiResponse` 五字段未动 ✅
- `synchronized` 包阻塞调用：未新增 ✅（`ContextDiagnosticsStore` 仍用 `ReentrantLock`）

## 风险与回退

| 风险 | 处置 |
| --- | --- |
| P-1 回退在长会话里多装历史 → 本轮输入变大 | 历史仍按 `BudgetBreakdown` 分配；超限走既有 `BudgetExceededException` 快速失败，不会发出越限请求 |
| `SUMMARY_NOT_INJECTED` 被误当「摘要失效」 | spec 与枚举 javadoc 同时写明语义；`SUMMARY_COVERED` 的语义只在摘要真注入时使用 |
| 前端两路状态对象共享引用 | `emptyOutput()` 每次新建两个 channel 对象；`appendToolOutput` 用展开复制 |
