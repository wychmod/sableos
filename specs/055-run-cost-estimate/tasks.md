# Tasks — 按模型用量估算运行费用（055-run-cost-estimate）

**Status**: 全部完成

> 按 [spec.md](./spec.md) 的 FR-001 ~ FR-019 拆分。US1（验收样例）与 US2（缺失与零）共用同一套计算核心，
> US3（多模型多币种）只是分组维度的扩展，US4（零破坏输出）是接线层——顺序实施，前三个由 core 单测独立演示。

## 1. 开工与依赖（H0）

- [x] T001 核对前置：020 的缓存三态口径（`cacheReadTokens` / `cacheWriteTokens` 是 `promptTokens` 的分解列、
  不参与求和）、`RunAuditReader.LlmCallAuditRecord` 的 `provider` / `model` / `usage` 字段、035 的
  `RunSummaryReader` 装配先例；确认**无新增 Flyway 迁移**（数据全部来自既有 `llm_calls`）。
- [x] T002 确认 stdout 契约：`SingleRunOutputWriter` 的 13 字段固定集合、`text` 只有正文、`jsonl` 唯一
  `RUN_TERMINAL`；据此把费用落点定在 stderr + 独立只读端点。

## 2. US1 — 按配置单价把一次运行算成钱（P1，FR-001 ~ FR-005、FR-011、FR-012）

- [x] T003 [US1] core 新增 `ModelPrice`：provider 可空（通配）、model / version 必填、`currency` 大写规范化 +
  ISO 4217 校验、四项 `BigDecimal` 单价可空且非负。
- [x] T004 [US1] core 新增 `PricingCatalog`：不可变索引、精确优先于通配、构造期校验重复键 / 多版本歧义 /
  未知 `active-version`；空清单合法（一切判未定价）。
- [x] T005 [US1] core 新增 `RunCostEstimator`：按 `(prompt - cacheRead)` / `cacheRead` / `cacheWrite` /
  `completion` 四项计价，`movePointLeft(6)` 精确移位，全程 `BigDecimal`、零中间舍入。
- [x] T006 [US1] core 新增 `RunCostLine` / `RunCostTotal` / `RunCostReport`：按
  `(provider, model, currency, version)` 分组、按币种合计；报告带 `scope`（含 `llm_calls` / 版本 /「不含未记录的调用」）
  与 `pricingVersions`（本次实际用到的版本）。
- [x] T007 [US1] 测试：验收样例 `800×2 + 200×0.5 + 0 + 100×4 = 0.0021`（`compareTo` + 去尾零后的字符串
  逐字相等），并反向断言「不是 0.0025」（防缓存重复计价）。

## 3. US2 — 缺失与明确零必须分开（P1，FR-006 ~ FR-010、FR-018、FR-019）

- [x] T008 [US2] core 新增 `RunCostGap` / `RunCostReason`：四类原因（`USAGE_MISSING` /
  `USAGE_INCONSISTENT` / `PRICE_FIELD_MISSING` / `PRICE_NOT_CONFIGURED`），同一原因按 `callCount` 合并。
- [x] T009 [US2] `RunCostEstimator` 固定判定顺序：`usage` 缺失 → `promptTokens` 缺失 → `completionTokens`
  缺失 → `cacheRead > prompt` → 无价格条目 → 分项有量缺价；命中即整条不可计价、不产生金额。
- [x] T010 [US2] 明确零不要求价格：`cacheWriteTokens == 0` 且缓存写入价为空时不记缺口；四列全 0 且价格齐备时
  合计为 0 且 `complete()==true`。
- [x] T011 [US2] 缓存用量缺失按 0 时记 `cacheUsageAssumedZero=true` 并写进 `assumptions`（那部分输入仍按普通输入
  计价，不漏收）。
- [x] T012 [US2] 失败尝试（`success=false`）不参与计价、单独计入 `failedCallCount`。
- [x] T013 [US2] 测试：缺 `promptTokens` / 缺 `completionTokens` / 缺 `usage` / 缺价 / 未配置 / 明确零 /
  缓存读取大于输入 / 失败尝试，共 9 条独立断言。

## 4. US3 — 多模型多币种各自汇总（P2，FR-012、FR-013）

- [x] T014 [US3] 同币种多模型合并成两条明细、一条合计；同模型多次调用合并为一行并累计 token。
- [x] T015 [US3] 多币种各一行合计、互不相加，`currencyMerged=false`。
- [x] T016 [US3] 测试：多模型同币、多币种不合并、同模型多次调用合并，共 3 条。

## 5. US4 — 输出零破坏（P2，FR-014 ~ FR-017）

- [x] T017 [US4] boot 新增 `PricingProperties`（`sableos.pricing`）+ `CostConfiguration`（`PricingCatalog`
  启动期校验、`RunCostEstimator` / `RunCostService` Bean）；`AgentConfiguration.singleRunService` 注入估算器与
  `sableos.run.cost.enabled`。
- [x] T018 [US4] core：`SingleRunRequest` 增加 `Boolean cost`（null = 跟随部署默认，保留 6 参兼容构造）；
  `SingleRunOutput` 增加 `RunCostReport cost`（第 15 分量，保留 12/13/14 参兼容构造）。
- [x] T019 [US4] `DefaultSingleRunService.outputOf` 与 `usage` / `summary` 共用同一次审计快照，按开关决定是否估算；
  估算器缺失时静默退化为 `cost=null`。
- [x] T020 [US4] CLI：`RunCommand` 新增 `--cost`（negatable，透传进请求）；新增 `RunCostTextRenderer` 只写 stderr，
  金额去尾零、多币提示「未合并」、缺口逐条列出并明说「不代表免费」、末行给范围与口径。
- [x] T021 [US4] web：新增 `GET /api/v1/runs/{runId}/cost` + `RunCostView`，复用 018 `AccessAuthorizer`
  （401 / 403 / 404 同口径），金额对外用 plain 十进制字符串。
- [x] T022 [US4] `application.yaml` 增 `sableos.run.cost.enabled`（默认 false）与 `sableos.pricing`
  （`active-version` + `entries` 空清单 + 带注释的示例）。
- [x] T023 [US4] 测试：`--output json` 仍 13 字段（回归）、`--cost` 未给时 stderr 零费用输出、开关三种取值
  透传、TEXT 模式 stdout 只有正文、端点正常 / 404 / 403 / 未装配 404 / 缺口投影，共 14 条。

## 6. 配置校验与质量门禁

- [x] T024 配置校验测试：负价、非法币种、空币种、空 model / version、重复键、多版本歧义、未知
  `active-version`、精确优先于通配、空清单，共 17 条（`PricingCatalogTest` 12 + `PricingPropertiesTest` 5）。
- [x] T025 `mvn spotless:apply` + `mvn -B verify -Dowasp.skip=true` 全绿；PMD 的 `Default*` 前缀误报按 033 先例
  加定点抑制并写明理由；SpotBugs 的 `EI_EXPOSE_REP` 与 `NP_NULL_ON_SOME_PATH` 按既有先例处理（列表不可变副本、
  可空判定集中到 `renderCost`）。
- [x] T026 写 `acceptance-report.md`（结论、用例数、命令与结果、与任务书前提的差异）。
  `docs/reports/SableOS-阶段一待办与-PRD-核查.md` §6.14 的勾选与 `AGENTS.md` §10-B 索引行**交回协调者统一更新**
  （§6.14 同时被 056 引用，并行分支各自改会冲突；与 045 / 052 同一先例）。
