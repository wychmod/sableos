# Tasks — 上下文取舍诊断与摘要覆盖一致性（047-context-budget-diagnostics）

**Status**: 全部实现，全量门禁绿

> 按 [spec.md](./spec.md) 的 FR-001 ~ FR-018 拆分。US1（摘要覆盖）与 US2 / US3（诊断）互不依赖，
> 但都落在 `PromptBuilder`，因此串行推进：摘要接口与组包（Phase 2）→ 边界落库（Phase 3）→
> 诊断类型与收集（Phase 4）→ Web 读入口（Phase 5）→ 门禁与验收（Phase 6）。

## 1. 开工与基线（H0）

- [x] T001 核对现状：`ProviderBackedSessionSummarizer` 在 `REQUEST_LIMIT = 200_000` 处按字符硬截断；
      `PromptBuilder.regenerateSummary` 用 `targetIndex` 落库；`BudgetBreakdown` 只有汇总；
      `RunContext.turn()` 在 `modelStep` 之后才推进（不能当请求标识）；Flyway 最高仍为 **V20**（确认不新增迁移）。

## 2. US1 — 摘要请求按摘要模型窗口组包（P1，FR-001 ~ FR-004）

- [x] T002 [US1] `SessionSummarizer.SummaryGenerationResult` 增加 `coveredMessageCount`；Javadoc 写明它是
      `messagesToCover` 的连续前缀长度、落在完整单元边界上。
- [x] T003 [US1] `ProviderBackedSessionSummarizer` 增加 (providerService, provider, model, policy, estimator)
      构造器；原 3 参构造委托并退回 `ContextBudgetPolicy.defaults()`，行为从「字符截断」变为「窗口组包」。
- [x] T004 [US1] 实现预算组包：`inputBudget = window − max(保留输出, maxSummaryTokens)`；固定说明 / 已有摘要 /
      输出要求先扣；剩余额度按 `HistoryUnit.slice(messagesToCover)` 顺序累加，整组装不下即 `break`。
- [x] T005 [US1] 删除 `REQUEST_LIMIT` 字符截断；空单元 / 空待覆盖的降级路径保持原语义。
- [x] T006 [US1] 装不下任何完整单元：返回 `success=false` + 固定原因，**零模型调用**；把日志限制为编号与预算数字，
      不打印任何历史正文。

## 3. US1 — 覆盖边界只按实际送入推进（P1，FR-005 ~ FR-008）

- [x] T007 [US1] `PromptBuilder.regenerateSummary` 增加 `coverStart` 参数；`actualCoveredUntil =
      min(targetIndex, max(coverStart, coverStart + coveredMessageCount))`，指纹按 `actualCoveredUntil` 计算。
- [x] T008 [US1] `result == null || !success || coveredMessageCount <= 0` 统一走 `recordSummaryFailure`（抽出方法），
      不发新 `ACTIVE`，原边界不动。
- [x] T009 [US1] `ContextBudgetConfiguration.sessionSummarizer` 注入容器里的 `ContextBudgetPolicy` 与 `TokenEstimator`。
- [x] T010 [US1] 同步所有 `SummaryGenerationResult` 调用点与测试替身（`PromptBuilder`、`SessionSummarizerTest`、
      `ContextBudgetIntegrationTest`、`ProviderFailureRecoveryAcceptanceIT`）。

## 4. US2 — 上下文取舍诊断（P1，FR-009 ~ FR-013）

- [x] T011 [US2] 新增 `ContextDiagnostics` + `ContextDecision`（`Kind` / `Reason` 枚举 + 两个工厂方法）。
- [x] T012 [US2] 新增 `ContextDiagnosticsStore`：按 `runId` 暂存、`ReentrantLock` 保护、默认 64 运行 × 32 请求、
      超限淘汰最早受理；`record` 返回带 `requestSeq` 的副本；`enabled()` 镜像配置开关。
- [x] T013 [US2] 新增 `ContextDiagnosticsContext`：普通 `ThreadLocal` 开关，作用域关闭恢复原值。
- [x] T014 [US2] `PromptBuildResult` 追加 `diagnostics` 分量（保留 5 参兼容构造）。
- [x] T015 [US2] `PromptBuilder`：`RenderedUnit` 增加 `decisions`；`renderUnit` 在工具结果真被替换时记
      `referenced(...)`；`commitUnit` 把草案 `refId` 映射成最终落库 `refId`。
- [x] T016 [US2] `PromptBuilder.selectRecentHistory`：摘要覆盖区各单元记 `SUMMARY_COVERED`；装不下的单元记
      `BUDGET_INSUFFICIENT`；预算内的小工具结果不产生诊断。
- [x] T017 [US2] `PromptBuilder.buildDiagnostics` 合并当前轮与历史的 decisions，按下标排序；无运行上下文时
      `runId = null`，有存储时 `record` 并回填 `requestSeq`。

## 5. US3 — 默认关闭与读入口（P2，FR-014 ~ FR-018）

- [x] T018 [US3] `ContextBudgetProperties` 增加 `diagnostics.{enabled,max-runs,max-turns-per-run}`（`@Min(1)`）；
      `application.yaml` 写入默认值（enabled: false）与说明。
- [x] T019 [US3] `ContextBudgetConfiguration` 注册 `ContextDiagnosticsStore` bean（即使关闭也注册，读端点据此区分）。
- [x] T020 [US3] `ReactConfiguration.promptBuilder` 注入诊断存储与开关（`diagnosticsEnabled ||
      ContextDiagnosticsContext.enabled()` 快照进 `BudgetContext`）。
- [x] T021 [US3] 新增 `ContextDiagnosticsView` DTO 与 `GET /api/v1/runs/{runId}/context-diagnostics`
      （认证 → `requireRunAccess(READ)` → 存储；无诊断 200 + 空 turns）。
- [x] T022 [US3] `RunApiController` 新增 15 参构造器（引用类型参数）；14 参兼容构造委托并传 `null`。
      **踩坑记录**：不得把 `boolean` 作为 Spring 注入参数——会触发
      `NoSuchBeanDefinitionException: No qualifying bean of type 'boolean'`，导致所有 `@SpringBootTest` 起不来。

## 6. 测试与门禁（H1）

- [x] T023 `ProviderBackedSessionSummarizerTest`（6 条）：配对不拆散 / 连续前缀 / 预算外约定 / 装不下零调用 /
      空回复失败 / 已有摘要占预算 / 空待覆盖复用旧摘要。
- [x] T024 `SummaryCoverageConsistencyTest`（4 条）：真实 `PromptBuilder` + 真实摘要器；入库边界 / 指纹只对应实际送入；
      失败保持原边界；装不下保持原边界；诊断与摘要一致。
- [x] T025 `ContextDiagnosticsTest`（4 条）：三情形逐项对照 + 不含原文 / 默认关闭 / 按 runId 暂存 / 淘汰最早运行。
- [x] T026 `ContextDiagnosticsApiTest`（5 条）：401 / 403 / 404 / 200 含数据 / 无诊断空 turns。
- [x] T027 `SessionSummarizerTest` 扩展 3 条（047）：部分覆盖只落实际前缀 / 零覆盖记 FAILED 且边界不动 / 非单元边界返回值向下吸附。
- [x] T028 回归：`PromptBuilderBudgetTest` / `PromptBuilderStaleReadTest` / `PromptBuilderStructuredMessageTest` /
      `PromptBuilderTest` / `ContextBudgetIntegrationTest` / `ProviderFailureRecoveryAcceptanceIT` 全绿。
- [x] T029 `mvn spotless:apply` + `mvn -q -B verify -Dowasp.skip=true` 全绿；SpotBugs 零告警
      （修掉 `regenerateSummary` 的 `NP_NULL_ON_SOME_PATH`）。
- [x] T030 出 `acceptance-report.md`：用例数、命令、结果、已知边界。
