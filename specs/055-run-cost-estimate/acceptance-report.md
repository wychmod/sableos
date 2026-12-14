# 验收报告 — 按模型用量估算运行费用（055）

**Feature**: `055-run-cost-estimate` · **Flyway**: **无新增迁移**（最高仍为 V20） · **验收日期**: 2026-12-13

**分支**: `wychmod/spec-055`（worktree `spec-055`，基于 `wychmod/feat-spec-kit-todo@9f7d560`）

## 1. 交付范围

| 层 | 交付物 |
| --- | --- |
| core（口径与计算） | `com.sableos.core.cost`：`ModelPrice`（单条配置，币种大写 + ISO 4217 校验、四价可空非负）、`PricingCatalog`（不可变索引、精确优先通配、构造期全量校验）、`RunCostReason` / `RunCostGap` / `RunCostLine` / `RunCostTotal` / `RunCostReport`（值对象）、`RunCostEstimator`（纯函数估算）、`RunCostService` + `DefaultRunCostService`（按 runId 读审计） |
| core（接线） | `SingleRunRequest` 增 `Boolean cost`（保留 6 参兼容构造）；`SingleRunOutput` 增 `RunCostReport cost`（第 15 分量，保留 12/13/14 参兼容构造）；`DefaultSingleRunService` 与 `usage` / `summary` 共用同一次审计快照 |
| boot | `PricingProperties`（`sableos.pricing`）+ `CostConfiguration`（`PricingCatalog` 启动期校验 + 估算器 / 服务 Bean）；`AgentConfiguration.singleRunService` 注入估算器与 `sableos.run.cost.enabled`；`application.yaml` 增两段配置 |
| cli | `RunCommand` 增 `--cost`（negatable，未指定时跟随部署默认）；新增 `RunCostTextRenderer` 只写 stderr |
| web | `GET /api/v1/runs/{runId}/cost` + `RunCostView`（金额为 plain 十进制字符串），复用 018 `AccessAuthorizer` |

**零新增第三方依赖**（`BigDecimal` / `java.util.Currency` 均 JDK 内置），**零新增前端依赖**，**零新增模块**，
**零 Flyway 迁移**（数据全部来自既有 `llm_calls`）。`ArchitectureTest` 全绿：新增类型全在 `com.sableos.core.cost`，
无新的 `core → *` 边。

## 2. 关键口径

### 2.1 缓存是分解列，不是额外输入

020 已冻结 `promptTokens` 含缓存部分。计价基数是：

```text
普通输入 = promptTokens - cacheReadTokens
缓存读取 = cacheReadTokens
缓存写入 = cacheWriteTokens
输出     = completionTokens        （totalTokens 不参与，避免与输入/输出重复）
```

验收样例：`800×2 + 200×0.5 + 0×0 + 100×4 = 1600 + 100 + 0 + 400 = 2100`，`movePointLeft(6)` 后是 `0.0021`。
若错把 `prompt` 整体乘普通输入价再加缓存读取价，会得到 `0.0025`——`cacheReadIsNotDoubleCounted` 专门反向断言
「不是 0.0025」。

### 2.2 为什么金额不设 scale

`(用量 × 单价).movePointLeft(6)` 是精确十进制移位；一旦中间 `setScale(6, HALF_UP)`，「分两次汇总」与「一次汇总」
就可能差末位。计算层零舍入，展示层（CLI）才 `stripTrailingZeros().toPlainString()`——验收样例因此恰好是
`0.0021` 而不是 `0.0021000`（单价 `0.5` 带一位小数，scale 会累积）。

### 2.3 三态与「不可计价」

固定判定顺序（命中即整条不可计价、不产生金额）：

| 序 | 条件 | 原因码 | usageField / pricingField |
| --- | --- | --- | --- |
| 1 | `usage == null` | `USAGE_MISSING` | `usage` |
| 2 | `promptTokens == null` | `USAGE_MISSING` | `promptTokens` |
| 3 | `completionTokens == null` | `USAGE_MISSING` | `completionTokens` |
| 4 | `cacheRead > prompt` | `USAGE_INCONSISTENT` | `cacheReadTokens` |
| 5 | 无价格条目 | `PRICE_NOT_CONFIGURED` | — |
| 6 | 分项**非零**用量而单价为 null | `PRICE_FIELD_MISSING` | 对应分项 |

**明确零不需要价格**：`cacheWriteTokens == 0` 且缓存写入价为空 → 按 0 计、不记缺口。缓存用量 `null` 按 0 计，
但报告置 `cacheUsageAssumedZero=true` 并在 `assumptions` 里点名——那部分输入仍按普通输入计价，不会漏收。

### 2.4 不合并币种

`totals` 每种币一条、`currencyMerged=false`；CLI 多币时补一行「未合并币种：CNY, USD」。报告里
`pricingVersions` 取**本次真正用到的**版本（无计价行时回落配置版本），`scope` 固定写明「基于已落库 `llm_calls`、
计价版本 X、不含未记录的调用、失败尝试不参与」。

### 2.5 输出零破坏

`SingleRunOutput` 加了 `cost` 分量，但 `SingleRunOutputWriter` **不读它**——`--output json` 仍 13 字段、
`jsonl` 仍唯一 `RUN_TERMINAL`、`text` 仍只有正文。费用只走 stderr（`--cost`）与独立只读端点。这样既不为
056 的 `json-v2` 预设形状，也不破坏既有契约。

## 3. 验收矩阵

### 3.1 US1 — 按配置单价算成钱

| 场景 | 用例 | 断言 |
| --- | --- | --- |
| 验收样例 | `RunCostEstimatorTest.acceptanceSampleIsExactly00021` | `0.0021`（`compareTo` + 去尾零字符串逐字相等），`complete()==true` |
| 不重复计缓存 | `cacheReadIsNotDoubleCounted` | `inputTokens=800`、`cacheReadTokens=200`，金额**不是** `0.0025` |
| 范围与版本 | `reportDeclaresScopeAndVersions` | `scope` 含 `llm_calls` / `v1` /「不含未记录的调用」；`pricingVersions=["v1"]` |
| 配置转换 | `PricingCatalogTest.currencyIsNormalizedToUpperCase` | `cny` → `CNY`，金额原样 |

### 3.2 US2 — 缺失与明确零

| 场景 | 用例 | 断言 |
| --- | --- | --- |
| 缺 `promptTokens` | `missingPromptTokensIsUnpriced` | 无合计、`USAGE_MISSING(promptTokens)` |
| 缺 `completionTokens` | `missingCompletionTokensIsUnpriced` | `USAGE_MISSING(completionTokens)` |
| 缺 `usage` | `absentUsageIsUnpriced` | `USAGE_MISSING(usage)` |
| 非零用量缺价 | `missingPriceForNonZeroUsageIsUnpriced` | `PRICE_FIELD_MISSING(cacheReadPerMillion)` |
| 未配置模型 | `unknownModelIsUnpriced` | `PRICE_NOT_CONFIGURED` |
| 明确零不需要价格 | `explicitZeroDoesNotNeedPrice` | `complete()==true` 且金额仍 `0.0021` |
| 真实零用量 | `trueZeroUsageIsZeroAndComplete` | 合计 `0`、完整可复算、仍有一行明细 |
| 缓存读取 > 输入 | `cacheReadGreaterThanPromptIsInconsistent` | `USAGE_INCONSISTENT`，不取负值 |
| 失败尝试 | `failedAttemptsAreExcluded` | `failedCallCount=1`、明细 `callCount=1`、金额不变 |
| 缺口合并 | `sameGapReasonIsMerged` | 三条同原因合并为一条 `callCount=3` |
| 缓存按零声明 | `cachesAssumedZeroAreDeclared` | `cacheUsageAssumedZero=true`、`assumptions` 含「按 0 计」、金额 `0.0024` |

### 3.3 US3 — 多模型多币种

| 场景 | 用例 | 断言 |
| --- | --- | --- |
| 同币多模型 | `multiModelSameCurrencyIsSummed` | 明细 2 行、合计 1 条 = `0.0027` |
| 多币不合并 | `multiCurrencyIsNotMerged` | 合计 2 条（`0.0021` CNY / `0.002` USD）、`currencyMerged=false` |
| 同模型多次调用 | `sameModelCallsAreMerged` | 明细 1 行、`callCount=2`、token 合计正确 |

### 3.4 US4 — 输出零破坏

| 场景 | 用例 | 断言 |
| --- | --- | --- |
| json 仍 13 字段 | `RunCommandCostTest.costGoesToStderrOnly` | `json.size()==13`、无 `cost` 键、stderr 含费用行 |
| 未给 `--cost` | `noCostKeepsStderrClean` | stderr 零 `[费用估算]` |
| 开关透传 | `flagIsPropagatedToRequest` | `TRUE / FALSE / null` 三种原样进 `SingleRunRequest.cost` |
| text 模式 | `textModeKeepsStdoutToReply` | stdout 恰为 `"ok\n"`，stderr 有费用 |
| 金额去尾零 / 多币 / 缺口 | `RunCostTextRendererTest` 6 条 | `0.0021 CNY（计价版本 v1）`；「未合并币种」；「不代表免费」逐条列原因；无计价调用时明说不打印 0 |
| 端点正常 | `RunCostApiControllerTest.returnsProjectedReport` | 金额为字符串 `"0.002100"`、`complete`、`pricingVersions`、`scope` |
| 端点 404 / 403 | `unknownRunIsNotFound` / `forbiddenIsRejected` | 运行不存在 404；`requireRunAccess` 抛 403 |
| 未装配 404 | `missingServiceIsNotFound` | 404 而非伪造 0 元 |
| 缺口投影 | `gapsAreProjected` | `gaps[0].reason=PRICE_NOT_CONFIGURED`、`callCount=2`、`totals:[]` |
| 编排接线 | `SingleRunCostIntegrationTest` 6 条 | 显式开 / 默认关 / 默认开 / 显式关都符合预期；未装配估算器静默退化；审计**只读一次** |

### 3.5 配置校验

| 场景 | 用例 | 断言 |
| --- | --- | --- |
| 负价 | `negativePriceFailsFast` / `negativePriceFailsAtAssembly` | 点名 `inputPerMillion` |
| 非法币种 | `unknownCurrencyFailsFast` / `unknownCurrencyFailsAtAssembly` | 含「ISO 4217」 |
| 空币种 | `blankCurrencyFailsFast` | 含 `currency` |
| 空 model / version | `modelAndVersionAreRequired` | 分别点名 |
| 重复键 | `duplicateKeyFailsFast` / `duplicateKeyFailsAtAssembly` | 含「重复」 |
| 多版本歧义 | `ambiguousVersionWithoutActiveFailsFast` | 含 `active-version` |
| 未知 active-version | `activeVersionMustExist` | 消息含 `v9` |
| 精确优先通配 | `exactBeatsWildcard` | 精确条目 `2`、通配条目 `1` |
| 空清单 | `emptyCatalogResolvesNothing` | 不抛，解析为 null |

## 4. 测试计数

| 套件 | 数量 | 说明 |
| --- | --- | --- |
| `RunCostEstimatorTest`（core） | 17 | 新增：验收样例与全部边界 |
| `PricingCatalogTest`（core） | 12 | 新增：配置规范化与校验 |
| `SingleRunCostIntegrationTest`（core） | 6 | 新增：编排接线与审计只读一次 |
| `PricingPropertiesTest`（boot） | 5 | 新增：绑定结果与启动期校验 |
| `RunCostTextRendererTest`（cli） | 6 | 新增：stderr 渲染 |
| `RunCommandCostTest`（cli） | 4 | 新增：`--cost` 与 stdout 契约 |
| `RunCostApiControllerTest`（web） | 5 | 新增 |
| **合计新增** | **55** | — |

## 5. 命令与结果

```text
mvn spotless:apply                       → 无差异
mvn -B -o verify -Dowasp.skip=true       → BUILD SUCCESS（全部 10 个模块）
```

| 指标 | 数值 |
| --- | --- |
| Surefire（`*/target/surefire-reports/TEST-*.xml` 的 `tests` 属性汇总） | **1971**，0 失败、0 错误、skipped 1（`ArtifactRetentionPostgresIT` 无 PostgreSQL 时 `assumeTrue`） |
| Failsafe（`*/target/failsafe-reports/TEST-*.xml`） | **8**，0 失败 |
| 本分支开工前基线（HEAD `8654d06`，含 052） | Surefire **1916** + Failsafe 8（= 1971 − 55 条新增；任务书给的 `9f7d560` 基线 1901 在 052 合入前） |
| 净增 | Surefire **+55**，与新增用例数逐一对应 |

> 注：测试数按 `TEST-*.xml` 的 `tests` 属性汇总，**未汇总 `.txt`**（surefire 对 `@Nested` 类的 `.txt` 摘要写 0）。

## 6. 与任务书前提的差异（以代码为准）

1. **任务书建议 `--cost` 或 `sableos.run.cost.enabled`**——两者都实现：`--cost` 是 negatable 的 `Boolean`，
   未指定时跟随 `sableos.run.cost.enabled`（默认 `false`）。这样「默认零行为变化」与「按需开启」同时成立。
2. **任务书说「JSON 仅在显式 `--cost` 时给 stderr」**——已实现，并且额外堵住一个坑：
   `SingleRunOutput` 增加了 `cost` 分量，但 `SingleRunOutputWriter` **不读它**；否则 Jackson 一序列化就会把
   `cost` 塞进 stdout，13 字段契约当场破裂（`costGoesToStderrOnly` 钉住 `json.size()==13` 且无 `cost` 键）。
3. **任务书说「缓存用量属于输入的子集，避免重复计价」**——实现为 `prompt - cacheRead` 作为普通输入；同时补了
   一个任务书未提的反向保护：`cacheReadTokens > promptTokens` 判 `USAGE_INCONSISTENT` 整条不可计价，
   而不是静默算出负的输入量。
4. **任务书说「报告标明估算范围和计价版本」**——`scope` 是固定模板文案（含 `llm_calls` / 版本 /「不含未记录的调用」/
   「失败尝试不参与计价」）；`pricingVersions` 取**本次实际用到**的版本，无计价行时回落配置版本。
5. **任务书未提「启用账号无价格条目」**——空清单合法（无 key 环境可启动），此时一切调用判
   `PRICE_NOT_CONFIGURED` 并在报告里逐条列出，不当作免费。
6. **端点**：任务书标「可选但建议」。已实现 `GET /api/v1/runs/{runId}/cost`，复用 018 授权，零迁移。

## 7. 与既有约束的对齐

| 约束 | 落实 |
| --- | --- |
| 禁止 `double` / `float` | 单价与金额全 `BigDecimal`；`movePointLeft(6)` 精确移位；`amount.toPlainString()` 只在展示层去尾零 |
| 缓存口径不反转 | `prompt - cacheRead` 为普通输入；`totalTokens` 不参与计价；既有 `SingleRunUsage` 未改 |
| stdout 契约零改动 | `--output json` 仍 13 字段（回归断言）、`jsonl` 仍唯一 `RUN_TERMINAL`、`text` 仍只有正文 |
| 模块依赖方向 | 全部计算在 `core.cost`，boot / cli / web 只消费；`ArchitectureTest` 4/4 通过 |
| 零迁移 / 零新依赖 | 数据来自既有 `llm_calls`；无新增 BOM 条目 |
| 禁止 `synchronized` 包阻塞 | 计价是纯函数、无锁、无 IO；费用与 `usage` / `summary` 共用同一次审计读取 |
| 前端 `v-html` / 构建产物 | 未改前端，未改 `static/admin/**` |
| PMD `Default*` 误报 | `DefaultRunCostService` 加定点 `@SuppressWarnings` 并写理由（与 033 同一先例） |
| SpotBugs | `RunCostView` 的 `EI_EXPOSE_REP` 写理由（构造器已复制为不可变 List）；`renderCost` 集中可空判定消除 `NP_NULL_ON_SOME_PATH` |

## 8. 已知遗留

1. **不做汇率换算**：币种只做 ISO 4217 合法性与大小写归一，不同币种绝不合并；要做成本报表需另立 feature。
2. **不做跨运行 / 跨会话成本汇总**：本规格只按单个 `runId` 估算；成本报表（按 Agent / 按日）属独立待办。
3. **价格不支持热更新**：改 `sableos.pricing` 需重启（与 `sableos.providers` 同一取舍）；进程内不缓存报告。
4. **估算范围有天然上限**：上游已扣费但进程崩溃前未写 `llm_calls` 的那次调用无法计入——`scope` 已明说
   「不含未记录的调用」。
5. **`--cost` 的 stdout 不含费用**：这是有意的；若 056 落定 `json-v2`，可直接把 `cost` 投影进新 schema，
   无需再改计算层。
