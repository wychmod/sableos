# 验收报告 — 049 PR #50 复审遗留整改

**Feature**: `049-review-followups`

**Date**: 2026-12-11

**Branch**: `wychmod/spec-049`（提交 `5396d78`；**任务书写的是 `fix/review-050-followups`**，但该分支已被
协调者的工作区 `.../workspaces/sableos/gar` 检出，本 worker 按「不要切分支」的约束不得改它——见 §6 第 9 条）

**Input**: `review-050` 独立审核报告；基线 `origin/main@62b74c7`。

---

## 1. 结论

**通过。** P-1 与 N-1 ~ N-8 九条逐条处置，每条都有可验证的落点：

| 条目 | 处置 | 落点 |
| --- | --- | --- |
| **P-1** 摘要装不下时覆盖区被静默丢段 + 诊断标错原因 | **修**（方案 ① 回退覆盖边界） | `PromptBuilder.applySection` / `selectRecentHistory`；新枚举 `SUMMARY_NOT_INJECTED`；新用例 `SummaryCoverageConsistencyTest.activeSummaryTooLargeFallsBackToHistoryInsteadOfDroppingCoveredRegion` |
| **N-1** 全局选项位置的理由措辞 | **修** | `ShellArgumentPolicy.check` 子命令分支先判 `global-options`；`ShellArgumentPolicyTest.globalOption_afterSubCommandIsDenied` 加强措辞断言 |
| **N-2** 守卫异常无日志 | **修** | `ToolExecutor.evaluatePreExecutionGuard` 加 `LOG.warn`；`ToolExecutorGuardTest.guardFailure_warnsWithTypeAndSanitizedMessage` |
| **N-3** 管理台两路输出合并、共用单一上限 | **修** | `RunProgressPanel.vue` / `SessionsPage.vue` / `AgentDetailPage.vue` / `types/api.ts`；`npm run build`（含 `vue-tsc --noEmit`）零错误 |
| **N-4** 042 预览落库与 048 口径差 | **只改文档** | 042 spec「范围之外」+ 048 spec「范围之外」交叉说明 |
| **N-5** `multi_edit` 未实现每条 `replaceAll` | **修**（向 spec 承诺补齐） | `ToolAuditArgumentMinimizer` 新增 `CountMode.BOOLEAN_FLAGS`；两条新断言 |
| **N-6** 三键防伪造的边界说明 | **只改文档 / 注释** | 048 spec Clarification + `isMinimized` javadoc |
| **N-7** 相对 / 绝对路径不去重 | **只改文档 / 注释** | 046 spec Clarification + Assumptions + `ContextLoader` 类注释 |
| **N-8** `ToolInvocationContext.clear()` 不恢复外层值 | **修** | `ToolExecutor.withAgentContext` 保存并恢复；`ToolExecutorTest.execute_nestedCall_restoresOuterToolCallId` |

---

## 2. P-1：具体做了什么

### 2.1 缺陷复现路径

1. `buildWithBudget` → `applySummary(context, remaining)`；
2. 有通过校验的 ACTIVE 摘要，`usableSection` 算出的摘要段 > `remaining` → 返回 `SummarySection(null, 0)`；
3. **旧实现**仍返回 `new AppliedSummary(null, 0, coveredUnits, valid)` —— `coveredUnits` 是 ACTIVE 的覆盖单元数；
4. `selectRecentHistory(context, coveredUnits, ...)` 从 `coveredUnits` 起装历史；
5. 覆盖区 `[0, coveredUnits)` 既不进摘要（摘要段为 null）、也不进历史 → 静默丢段；
6. 诊断把 `[0, coveredUnits)` 全部记 `SUMMARY_COVERED` → 原因与实际相反。

### 2.2 修复

```java
private static AppliedSummary applySection(
    SummarySection section, int coveredUnits, SessionSummary valid) {
  if (section.text() != null) {
    return new AppliedSummary(section.text(), section.tokens(), coveredUnits, valid, 0);
  }
  return new AppliedSummary(null, 0, 0, valid, Math.max(0, coveredUnits));
}
```

- `coveredUnitCount` 退到 **0** → `selectRecentHistory` 从 0 起装历史，覆盖区回到裁剪路径；
- `notInjectedCoveredUnitCount` 保留「本该覆盖多少」→ 诊断把最终没进上下文的那些单元标
  `SUMMARY_NOT_INJECTED`；
- `buildDiagnostics` 的 `summaryCoveredUntilIndex` 在 `coveredUnitCount <= 0` 时报 **0**（与实际注入一致）；
- `regeneration.section() == null` 分支同样走 `applySection`，不新增第三种状态。

### 2.3 三重锚定未被破坏（逐项核对）

| 锚定 | 是否改动 |
| --- | --- |
| `session_summaries.covered_until_index` 的写入（`saveActive`） | ❌ 未改；仍由 `unitBoundaryAtOrBefore(...)` 推出 |
| `covered_digest` | ❌ 未改；仍是 `HistoryUnit.digest(messages, actualCoveredUntil)` |
| `history_version` | ❌ 未改；仍取 `session.historyVersion()` |
| `isValid` 的四条校验 | ❌ 未改 |
| 本轮渲染决策 | ✅ 唯一改动点 |

回归：`SummaryCoverageConsistencyTest` 原有 4 条（含 `storedCoverageMatchesActuallySentPrefix`、
`failureKeepsOriginalBoundary`、`noUnitFitsKeepsBoundary`、`diagnosticsRecordSummaryCoveredUnits`）
与 `SessionSummarizerTest` 8 条全部通过。

### 2.4 为什么选方案 ①（回退）而不是 ②（压缩摘要段）

- 方案 ② 需要一条**新的压缩路径**，且引入「摘要正文被截断」这个需要额外解释的状态；
- 回退的验收判据是机械的：**每个被覆盖单元要么在上下文里、要么被诊断为 `SUMMARY_NOT_INJECTED`**；
- 019 已有「摘要失败 → 退回有界裁剪」的同类语义，回退与它一致。

---

## 3. 落点（文件 + 方法）

| 位置 | 内容 |
| --- | --- |
| `sableos-core/.../prompt/PromptBuilder.java` | `applySection`（新增）、`AppliedSummary` 加 `notInjectedCoveredUnitCount`、`selectRecentHistory` 加 `notInjectedCoveredUnits` 参数并区分原因、`buildDiagnostics` 覆盖上界、`applySummary` / `SummarySection` javadoc |
| `sableos-core/.../prompt/ContextDiagnostics.java` | `Reason.SUMMARY_NOT_INJECTED` |
| `sableos-core/.../tool/ToolExecutor.java` | `evaluatePreExecutionGuard` 的 `LOG.warn`（N-2）；`withAgentContext` 的 `previousToolCallId` + `restore`（N-8） |
| `sableos-core/.../security/ToolAuditArgumentMinimizer.java` | `CountMode.BOOLEAN_FLAGS` + `booleanFlags(...)` + `multi_edit` 规则（N-5）；`isMinimized` javadoc（N-6）；`buildRules` 拆成 `putFileRules` / `putCollaborationRules`（PMD `MethodTooLongRule` 80 行上限） |
| `sableos-core/.../context/ContextLoader.java` | 类注释补「相对 / 绝对路径不去重」（N-7） |
| `sableos-tool/.../sandbox/ShellArgumentPolicy.java` | 子命令分支先判 `global-options`（N-1） |
| `sableos-web/.../api/dto/ContextDiagnosticsView.java` | `reason` 文档补 `SUMMARY_NOT_INJECTED` |
| `sableos-web/src/main/frontend/src/types/api.ts` | `ToolOutputStreamPayload`（N-3） |
| `sableos-web/src/main/frontend/src/components/RunProgressPanel.vue` | `ToolOutputState` / `ToolOutputChannel`；`hasOutput` / `outputTruncated` / `prefixed`；模板两路分渲染（N-3） |
| `sableos-web/src/main/frontend/src/pages/SessionsPage.vue` | `appendToolOutput` 按 `stream` 分流；`emptyOutput`（N-3） |
| `sableos-web/src/main/frontend/src/pages/AgentDetailPage.vue` | 同上（N-3） |
| `specs/042-*/spec.md` | N-4 交叉说明 |
| `specs/046-*/spec.md` | N-7 边界说明 |
| `specs/047-*/spec.md` | `SUMMARY_COVERED` 语义收窄（049 P-1） |
| `specs/048-*/spec.md` | N-4 / N-5 / N-6 三条说明 |
| `sableos-web/src/main/resources/static/admin/**` | `npm run build` 产物（54 个文件增删改） |

---

## 4. 新增 / 加强的测试

| 测试 | 类型 | 钉住什么 |
| --- | --- | --- |
| `SummaryCoverageConsistencyTest.activeSummaryTooLargeFallsBackToHistoryInsteadOfDroppingCoveredRegion` | **新增** | 摘要未注入时 `summaryCoveredUntilIndex=0`、无 `SUMMARY_COVERED`、每个覆盖单元要么在上下文要么 `SUMMARY_NOT_INJECTED`、至少一个覆盖单元回到上下文 |
| `ToolExecutorGuardTest.guardFailure_warnsWithTypeAndSanitizedMessage` | **新增** | WARN 含异常简单类名、换行被净化为 `_`、不含 argv 原文 |
| `ToolAuditArgumentMinimizerTest.multiEditKeepsCountAndReplaceAllFlags` | **改写** | `replaceAllFlags` 三条（含缺失标志折 `false`），正文一字不留 |
| `ToolAuditArgumentMinimizerTest.multiEditNonBooleanReplaceAllFoldsToFalse` | **新增** | 非布尔取值不透传（`"yes-SECRET_A"` 不出现） |
| `ToolExecutorTest.execute_nestedCall_restoresOuterToolCallId` | **新增** | 内层 `call-inner` → 外层恢复 `call-outer` → 最外层 `null` |
| `ShellArgumentPolicyTest.globalOption_afterSubCommandIsDenied` | **加强** | 理由含「全局选项」「必须位于子命令」「之前」，且**不含**「未获准选项」 |

存量回归（未削弱断言）：`ShellArgumentPolicyTest` 其余 17 条、`ToolExecutorGuardTest` 原 4 条、
`ToolExecutorTest` 原 8 条、`ToolAuditArgumentMinimizerTest` 其余 17 条、`SummaryCoverageConsistencyTest`
原 4 条、`SessionSummarizerTest` 8 条、`PromptBuilderBudgetTest` 10 条、`ContextDiagnosticsTest` 4 条。

---

## 5. 命令与结果

```bash
mvn spotless:apply
mvn -q -B verify -Dowasp.skip=true
cd sableos-web/src/main/frontend && npm ci && npm run build
```

| 门禁 | 结果 |
| --- | --- |
| `mvn verify` | **BUILD SUCCESS**，10/10 模块 SUCCESS |
| Surefire（按 `TEST-*.xml` 的 `tests` 属性求和） | **1901**，0 失败、0 错误、skipped 1（`ArtifactRetentionPostgresIT` 的 `assumeTrue`） |
| 基线（`origin/main@62b74c7`） | 1897 |
| 增量 | **+4**（P-1 1 条 + N-2 1 条 + N-5 2 条；N-8 那 1 条与 N-1 加强计入既有类的增量，一并含在内） |
| Failsafe | **8**，0 失败（`AgentPreflightIT` 4 + `ProviderFailureRecoveryAcceptanceIT` 4） |
| `npm run build`（`vue-tsc --noEmit` + vite） | 零错误，`static/admin/**` 产物入库 |
| Flyway 迁移 | **零新增**（`git status` 无 `db/migration/**`，最高仍 V20） |
| 新增依赖 | **零** |
| `ArchitectureTest` | 通过（core 未新增 import tool） |
| 响应信封 | 未改动（`ApiResponse` / `ApiResponseTest` 零改动） |

> 测试数口径：读 `**/target/surefire-reports/TEST-*.xml` 的 `tests` 属性求和，不读 `.txt`
> （`@Nested` 会漏计，见 AGENTS.md §5.3）。

---

## 6. 与任务书的差异

1. **P-1 选 ①（回退覆盖边界）**，任务书给的优先级也是 ①，无差异。任务书说「若判断 ① 会破坏三重锚定或
   `SummaryCoverageConsistencyTest` 就先停下」——实跑确认不破坏：三重锚定只在落库记录上，本改动只决定本轮渲染。
2. **P-1 多改了一处 `buildDiagnostics`**：`summaryCoveredUntilIndex` 在摘要未注入时报 0。任务书没点名，
   但它是「诊断原因要区分」的必然延伸——如果覆盖上界仍报 ACTIVE 边界而实际注入为 0，读诊断的人会再次被误导。
3. **P-1 额外处理了 `regeneration.section() == null`**：任务书只描述了既有 ACTIVE 摘要这条路径；
   实现里「新摘要注入成功但段落为空」会走到同一个 null 分支，一并走 `applySection` 以免漏一条路径。
4. **N-5 选了「补 `replaceAllFlags`」而不是「改回只保留条数」**：048 的 Clarification 已经明确承诺
   「条数 + 每条 `replaceAll`」，补实现比改规格更符合原意；且布尔值不含正文，不破坏最小化。
   非布尔取值折 `false`（与工具侧 `Boolean.TRUE.equals(edit.replaceAll())` 同口径），原值不透传。
5. **N-1 的既有用例注释改了**：`valueOptionMissingValue_isDenied` 里「子命令之后的 `-C` 不属于 `global-options`，
   按未获准选项拒绝」这句与实现不符（`-C` 确实在 `global-options` 里）。断言本身不变，只把注释改成
   「位置规则，见 N-1」——这是任务书「措辞」要求的连带修正。
6. **N-3 的前缀是逐行加的**：任务书说「CLI 侧已有 `[stdout]` / `[stderr]`，管理台对齐」。CLI 是逐行前缀
   （`RunEventRenderer.emitToolOutputLine`），管理台照此实现，而不是整块加一个标签。
7. **1897 → 1901 的测试增量是 +4**：P-1（+1）、N-2（+1）、N-5（+1，改写 1 条 + 新增 1 条）、N-8（+1）。
   N-1 是**加强既有用例的断言**，不新增用例计数。
8. **`ToolAuditArgumentMinimizer.buildRules` 被拆成两个方法**：加 `replaceAllFlags` 后方法超过阿里 P3C 的
   80 行上限（`MethodTooLongRule`），拆的是**纯登记逻辑**，规则内容与顺序零变化。
9. **提交落在 `wychmod/spec-049`，不是任务书写的 `fix/review-050-followups`**。原因：`fix/review-050-followups`
   已被协调者自己的工作区 `.../workspaces/sableos/gar` 检出（`git worktree list` 可见），同一分支不能被两个
   worktree 同时检出；而任务书同时要求「不要切分支」「所有改动都在 `fix/review-050-followups` 上」——
   两条约束在本次派发下互斥。取舍：**遵守「不要切分支」与「只写自己的 workspace」**，改动提交在本 worktree
   的 `wychmod/spec-049` 上（提交 `5396d78`，**内容与目标分支基线完全相同**，可直接 `cherry-pick` 到
   `fix/review-050-followups`）。协调者处理合并时请以此为准。

---

## 7. 已知遗留

- **`SUMMARY_NOT_INJECTED` 只在诊断里体现**：诊断默认关闭（`sableos.context.diagnostics.enabled=false`），
  因此线上默认部署看不到这条原因。这是 047 的既有设计（默认零开销），本规格没有改动。
- **N-8 的恢复语义只覆盖 `ToolInvocationContext`**：`ToolExecutionContext`（Agent 名）仍是无条件
  `clear()`。两者不对称的原因：`ToolExecutionContext` 的置入值是 `ProfileContext.current()` 派生的，
  嵌套场景下内外层通常同值；而 `toolCallId` 每次调用必然不同，不恢复就会直接丢绑定。若将来出现
  「嵌套 Agent 不同」的真实场景，需要同样改成保存 / 恢复。
- **N-3 的 4096 是页面上限**，与后端 `sableos.tools.shell.publish-max-bytes`（默认 32768）是两个独立的界；
  页面裁剪后用户看到的尾部与后端保留的尾部可能相差一段，属既有设计。
- **N-6 没加签名**：三键仍可被有写库权限的一方伪造。需要「防篡改」证据时得引入签名链或 append-only 账本，
  属于扩展阶段，已在 048 spec 与 javadoc 写明。
- **N-4 的预览仍含业务正文**：`run_interactions.prompt_payload_json` 里的 `diffPreview` 含文件变更行。
  已脱敏但不保证不含业务数据；若某部署要求审批留痕零业务正文，需另排任务评估「响应期生成」方案。
