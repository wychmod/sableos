# Tasks — PR #50 复审遗留整改（049-review-followups）

**Status**: 全部实现，全量门禁绿

> 按 [spec.md](./spec.md) 的 FR-001 ~ FR-018 拆分。九条彼此独立，P-1 先做（唯一有语义风险的改动），
> 其余按模块分组串行：core（N-2 / N-5 / N-8）→ tool（N-1）→ 前端（N-3）→ 文档（N-4 / N-6 / N-7）。
> 每步结束都能单独跑对应模块的测试。

## 1. 开工与依赖（H0）

- [x] T001 核对基线：`main@62b74c7`、`fix/review-050-followups` 建自同一提交；`PromptBuilder.applySummary`
      / `selectRecentHistory` / `usableSection` 的行号与调用链；`SummaryCoverageConsistencyTest` 现有 4 条；
      `ToolExecutor.evaluatePreExecutionGuard` 与 `withAgentContext`；`ToolInvocationContext.currentToolCallId()` 已存在；
      `ShellArgumentPolicy.check` 子命令分支；`ToolAuditArgumentMinimizer` 的 `multi_edit` 规则；
      管理台 `appendToolOutput` 两处。确认**无新增迁移**、**无新增依赖**。

## 2. P-1 — 摘要装不下时覆盖区回退（P1，FR-001 ~ FR-004）

- [x] T002 新增 `applySection(SummarySection, coveredUnits, valid)`：`text != null` 才前移覆盖边界，
      否则返回 `coveredUnitCount=0` + `notInjectedCoveredUnitCount=coveredUnits`。
- [x] T003 `AppliedSummary` 加 `notInjectedCoveredUnitCount`；`NONE` 补 0；`buildWithBudget` 把该值传给
      `selectRecentHistory`。
- [x] T004 `selectRecentHistory` 新增 `notInjectedCoveredUnits` 参数：`start = max(0, min(historyStart, currentUnitIndex))`；
      落在 `[start, notInjectedUntil)` 的单元装不下时原因记 `SUMMARY_NOT_INJECTED`。
- [x] T005 `regeneration.section() == null` 分支改为走 `applySection(null, ...)`（不新增第三种状态）。
- [x] T006 `ContextDiagnostics.Reason` 新增 `SUMMARY_NOT_INJECTED`；`ContextDiagnosticsView.Decision` 的 reason
      文档补该值。
- [x] T007 `buildDiagnostics`：`coveredUnitCount <= 0` 时 `summaryCoveredUntilIndex = 0`。
- [x] T008 修正 `applySummary` javadoc：写清「覆盖边界只在新摘要生成成功、落库成功且本轮确实注入后才推进」，
      并补 049 的回退语义；`SummarySection` javadoc 补「返回 null 时调用方必须回退覆盖边界」。
- [x] T009 新增用例 `SummaryCoverageConsistencyTest.activeSummaryTooLargeFallsBackToHistoryInsteadOfDroppingCoveredRegion`：
      长 ACTIVE 摘要 + 紧预算 → 摘要正文不进上下文、`summaryCoveredUntilIndex=0`、无 `SUMMARY_COVERED`、
      每个覆盖单元要么在上下文、要么诊断为 `SUMMARY_NOT_INJECTED`、至少一个覆盖单元回到上下文。
- [x] T010 回归 `SummaryCoverageConsistencyTest` 原有 4 条 + `SessionSummarizerTest` 8 条 + `PromptBuilderBudgetTest`
      10 条 + `ContextDiagnosticsTest` 4 条全部通过（三重锚定未破）。

## 3. N-2 / N-5 / N-8 — core 的三条 nit（FR-007 ~ FR-008、FR-015 ~ FR-017）

- [x] T011 [N-2] `evaluatePreExecutionGuard` 的 `catch` 加 `LOG.warn`：工具名 + 异常简单类名 + `safe(message)`；
      不记 `argumentsJson`。
- [x] T012 [N-2] `ToolExecutorGuardTest.guardFailure_warnsWithTypeAndSanitizedMessage`：`ListAppender` 抓 WARN，
      断言含 `IllegalArgumentException`、换行被净化为 `_`、不含 argv 原文。
- [x] T013 [N-5] `CountMode.BOOLEAN_FLAGS` + `booleanFlags(JsonNode)`（只保留布尔值，非布尔折 `false`）；
      `multi_edit` 规则加 `booleanFlags("edits", "replaceAllFlags")`。
- [x] T014 [N-5] `ToolAuditArgumentMinimizerTest`：`multiEditKeepsCountAndReplaceAllFlags`（3 条含缺失标志）、
      `multiEditNonBooleanReplaceAllFoldsToFalse`（`"yes-SECRET_A"` 不透传）。
- [x] T015 [N-8] `withAgentContext` 保存 `previousToolCallId`，`finally` 用 `ToolInvocationContext.restore(...)`。
- [x] T016 [N-8] `ToolExecutorTest.execute_nestedCall_restoresOuterToolCallId`：内层读到 `call-inner`，
      内层返回后外层读到 `call-outer`，最外层退出后为 `null`。

## 4. N-1 — 全局选项位置理由（FR-005 ~ FR-006）

- [x] T017 `ShellArgumentPolicy.check` 子命令分支：命中 `global-options` 时给「全局选项 X 必须位于子命令 sub 之前」。
- [x] T018 `ShellArgumentPolicyTest.globalOption_afterSubCommandIsDenied` 加强：断言含「全局选项」「必须位于子命令」
      「之前」，且不含「未获准选项」；同步修正 `valueOptionMissingValue_isDenied` 里过时的注释。

## 5. N-3 — 管理台两路输出（FR-009 ~ FR-011）

- [x] T019 `types/api.ts` 新增 `ToolOutputStreamPayload`（`stream: 'stdout' | 'stderr'`）。
- [x] T020 `RunProgressPanel.vue`：`ToolOutputState` / `ToolOutputChannel`、`hasOutput` / `outputTruncated` /
      `prefixed`；模板两路分渲染，逐行加 `[stdout]` / `[stderr]`；删除单一 `output` / `outputTruncated`。
- [x] T021 `SessionsPage.vue` / `AgentDetailPage.vue`：`appendToolOutput` 按 `stream` 分流，每路独立裁剪到
      `TOOL_OUTPUT_LIMIT`；未知 `stream` 忽略。
- [x] T022 `npm ci && npm run build`（含 `vue-tsc --noEmit`）零错误，产物入库。

## 6. N-4 / N-6 / N-7 — 文档口径（FR-012 ~ FR-014）

- [x] T023 [N-4] 042 spec「范围之外」补：预览含文件变更行、已脱敏但不保证不含业务数据；048 的最小化不覆盖该列。
- [x] T024 [N-4] 048 spec「范围之外」补对称说明，链到 042。
- [x] T025 [N-4] 047 spec「范围之外」补 `SUMMARY_COVERED` 的语义收窄（指向 049 P-1）。
- [x] T026 [N-6] 048 spec Clarification + `ToolAuditArgumentMinimizer.isMinimized` javadoc：三键「提高门槛、不是完整性校验」。
- [x] T027 [N-7] 046 spec Clarification + Assumptions + `ContextLoader` 类注释：相对 / 绝对路径不去重。
- [x] T028 [N-5] 048 spec Clarification 补「实现初版漏了 `replaceAllFlags`，现补齐」与折 `false` 的理由。

## 7. 收尾

- [x] T029 `mvn spotless:apply` 后 `mvn -q -B verify -Dowasp.skip=true` 全绿；测试数按
      `target/surefire-reports/TEST-*.xml` 求和，≥ 基线 1897（Surefire）+ 8（Failsafe）。
- [x] T030 前端 `npm ci && npm run build` 零错误，`static/admin/**` 产物入库。
- [x] T031 确认零新增 Flyway 迁移、零新增依赖、`ArchitectureTest` 通过。
- [x] T032 写 `acceptance-report.md`：逐条 P-1 / N-1 ~ N-8 的处置与落点、命令与结果、与任务书的差异。

## 完成判据

- 逐条都有可验证的落点：修的有测试或断言，只改文档的有 `git diff` 可核对；
- 三重锚定、响应信封、迁移号、模块依赖全部不变；
- 全量门禁绿；不合并、不 push、不开 PR。
