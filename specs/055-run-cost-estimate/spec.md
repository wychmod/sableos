# 功能规格 — 按模型用量估算运行费用

**Feature**: `055-run-cost-estimate`

**Created**: 2026-12-13

**Status**: Implemented

**Input**: [阶段一待办 §6.14](../../docs/reports/SableOS-阶段一待办与-PRD-核查.md) 第二条：

> **按模型用量估算运行费用。** 按服务商、模型和计价版本配置币种及每百万 Token 的输入、输出、缓存读取与写入单价。
> 按调用计价，再按运行汇总。缓存用量属于输入的子集，避免重复计价。区分缺失值和明确的零，计价所需用量或价格
> 缺失时给出原因，不把缺失部分当作免费。报告标明估算范围和计价版本，不合并不同币种。
>
> 验收采用虚拟单价，每百万 Token 普通输入 2 元、缓存读取 0.5 元、输出 4 元。输入 1,000 个，其中缓存读取 200 个、
> 缓存写入 0 个、输出 100 个，应估算为 **0.0021 元**。另测缺价、用量缺失、真实零用量和多模型计价。

## 背景与目标

020 起 `llm_calls` 已按调用落库 `provider` / `model` / 五列 token 用量，035 起又有按 `runId` 的
`RunSummary`，但**没有任何费用口径**：一次运行花了多少钱，只能人肉拿审计表乘单价。

三个必须先解决的语义问题：

1. **缓存不是独立输入。** 020 硬约定：`cache_read_tokens` / `cache_write_tokens` 是 `prompt_tokens` 的
   **分解列**，任何地方都不得再加回 `prompt_tokens`。计价必须沿用同一口径：普通输入 = `prompt - cacheRead`，
   再单独按缓存单价计 `cacheRead` / `cacheWrite`，否则缓存部分会被计价两次。
2. **缺失不等于免费。** `SingleRunUsage` 已经区分 `null`（上游缺失）与 `0`（明确零）。计价必须继承这个三态：
   用量缺失 → 这次调用**不可计价**并给出原因；价格为 `null`（未定价）且该分项**有非零用量** → 同样不可计价；
   只有「明确零」才允许在缺价下按 0 计。
3. **币种不可合并。** 不同服务商可能用 CNY / USD，把 1.0 与 0.0021 加成一个数是无意义的。报告必须按币种分行，
   并显式标注「未合并」。

本规格交付：

- **A. 计价配置**：`sableos.pricing.entries[]`（provider 可空 / model / currency / version / 四单价），
  启动期校验（负价、非法币种、`(provider, model, version)` 重复、同模型多版本歧义）。
- **B. 精确可复算的计价口径**：按调用计价、按 `(provider, model)` 分组、按币种汇总；全程 `BigDecimal`，
  不做浮点、不做中间舍入（除以 1e6 用 `movePointLeft(6)`，结果精确）。
- **C. 报告**：`RunCostReport`（按币种合计 + 按模型明细 + 缺失原因 + 缺失按零的口径说明 + 估算范围 + 计价版本）。
- **D. 零破坏的输出落点**：033/035 的 JSON 13 字段契约**不动**；CLI 用 `--cost` 显式开启，费用只写 stderr；
  Web 新增只读端点 `GET /api/v1/runs/{runId}/cost`。**零 Flyway 迁移、零新依赖**。

## Clarifications

### Session 2026-12-13

- **Q：`cacheReadTokens` 为 null 时按 0 计，会不会把「未上报」当成「免费」？** A：会，但这是唯一可复算的选择——
  缓存读取按定义已含在 `prompt_tokens` 内，把它当 0 时那部分输入**仍按普通输入单价计**（`prompt - 0`），
  不会漏收。同时报告在 `assumptions` 里点名「缓存读取用量缺失按 0 计」并给出条数，消费方知道这条退化。
  真正不可计价的是 `promptTokens` / `completionTokens` 缺失——那两项缺失时连「总输入量」都不知道。
- **Q：缓存写入缺价但 `cacheWriteTokens == 0` 算不算不可计价？** A：**不算**。明确零不需要价格；只有
  「有非零用量但缺价」才记 `PRICE_FIELD_MISSING`。这与「不把缺失部分当作免费」不冲突：零用量本来就不产生费用。
- **Q：一个 `(provider, model)` 配置了多个 `version` 怎么办？** A：优先读 `sableos.pricing.active-version`；
  未配置且同一对 `(provider, model)` 存在多个版本 → **启动期快速失败**（不猜「用最新版」——版本语义不可推）。
  不同模型各自只有单一版本时允许共存。
- **Q：provider 可空（任意服务商）与精确配置同时存在时用哪个？** A：**精确优先**，`provider == null` 的条目是
  通配兜底；两者都缺才判 `PRICE_NOT_CONFIGURED`。
- **Q：失败尝试（`success=false`）计不计价？** A：不计。失败调用没有可用用量（`usage` 通常为空），纳入计价只会
  产生噪音；报告里单独给出 `failedCallCount`，scope 里写明「失败尝试不参与计价」。
- **Q：为什么费用不能进 `--output json` 的 stdout？** A：033 固定 12 字段、035 追加 `summary` 后固定 13 字段，
  增字段就是破坏契约。费用只能走 stderr（`--cost`）与独立只读端点；这与 056 的 `json-v2` 思路由协调者对齐，
  本规格**不**改 stdout 形状。
- **Q：金额要不要舍入到 6 位？** A：**不舍入**。单价是「每百万 token」的十进制数，乘整数再 `movePointLeft(6)`
  是精确十进制运算；中间任何 `setScale` 都会让「同一次运行分两次汇总」与「一次汇总」结果不同。展示层
  （CLI）用 `stripTrailingZeros().toPlainString()`，验收样例因此恰好是 `0.0021`。
- **Q：多币种「不合并」的落点？** A：`totals` 按币种各一条；`currencyMerged=false` 显式标注；CLI 每种币一行，
  并在多于一种时补一行「未合并币种：CNY, USD」。

## User Scenarios & Testing

### 用户故事 1 — 按配置单价把一次运行算成钱（P1）

作为运维人员，我把服务商 / 模型的单价写进配置，运行结束后就能看到这次花掉多少钱。

**优先级依据** 这是待办的核心；其余三条都是它的边界与兜底。

**独立验收** 用虚拟单价 2 / 0.5 / — / 4（每百万 token）与「输入 1000、缓存读取 200、缓存写入 0、输出 100」
算出 `0.0021`，保留到 6 位小数逐位相等。

**验收场景**

1. 给定一次成功调用（prompt=1000、cacheRead=200、cacheWrite=0、completion=100）与上述价格，
   `RunCostReport.totals` 只有一条 `CNY 0.0021`，`complete()==true`。（FR-004、FR-005、FR-012）
2. 报告 scope 字符串含 `llm_calls`、计价版本与「不含未记录的调用」；`pricingVersions` 含该条目的版本。（FR-011）
3. 缓存读取不重复计：普通输入按 `1000 - 200 = 800` 乘 2，缓存读取 200 只乘 0.5。（防重复计价，FR-004）

### 用户故事 2 — 缺失与明确零必须分开（P1）

作为使用者，我要能分出「这次真是 0 元」「这项没上报」「这项没定价」，而不是看到一个含糊的 0。

**优先级依据** 待办明确要求「区分缺失值和明确的零…不把缺失部分当作免费」，写错就会给出错误的省钱结论。

**独立验收** 分别构造缺价、缺 `promptTokens`、缺 `completionTokens`、真实零用量四种审计，逐项核对
`totals` 与 `missingReasons`。

**验收场景**

1. 给定某成功调用缺 `promptTokens`，该调用不产生金额，`missingReasons` 含
   `usageField=promptTokens / reason=USAGE_MISSING`，`complete()==false`。（FR-006、FR-009）
2. 给定某成功调用缺 `completionTokens`，同上（`usageField=completionTokens`）。（FR-006）
3. 给定非零用量但配置里该分项价格为 `null`，记 `PRICE_FIELD_MISSING`；若整个模型的条目都不存在，记
   `PRICE_NOT_CONFIGURED`。（FR-007、FR-008）
4. 给定四列用量全为 0 且价格齐备，`totals` 为 `0`、`complete()==true`——明确零是结果，不是缺失。（FR-010）
5. 给定 `cacheWriteTokens == 0` 且 `cacheWritePerMillion` 未配置，**不**产生缺失原因。（FR-008）

### 用户故事 3 — 多模型多币种各自汇总（P2）

作为成本负责人，我要看到一次运行里每个模型各花了多少，以及不同币种分别合计。

**优先级依据** 多模型是常态（主模型 + 摘要模型 + 子运行共用一次汇总口径），币种混用也必须可见。

**独立验收** 一次运行含两个模型、两种币种，核对 `lines` 两条、`totals` 两条、`currencyMerged==false`。

**验收场景**

1. 同一币种两个模型：`lines` 两条，`totals` 一条且等于两者之和。（FR-012）
2. 不同币种两个模型：`totals` 两条，互不相加，`currencyMerged==false`。（FR-013）
3. 同一模型多次调用：`lines` 只有一条，`callCount` 与 token 合计正确。（FR-012）

### 用户故事 4 — 输出零破坏（P2）

作为既有脚本作者，我的 `--output json` 解析不能因为加了费用而崩。

**优先级依据** 033/035 的字段契约是签过的；破坏它就是回归。

**独立验收** 带 `--cost` 跑 `--output json`，解析仍得到 13 个顶层字段，费用只出现在 stderr。

**验收场景**

1. 给定 `--output json --cost`，stdout 仍是 13 字段 JSON，stderr 多出费用行。（FR-015、FR-016）
2. 给定不带 `--cost` 且未开启 `sableos.run.cost.enabled`，stderr 零费用输出、行为与 055 之前一致。（FR-014）
3. 给定 `GET /api/v1/runs/{runId}/cost`，未认证 401、无权 403、不存在 404，正常返回报告。（FR-017）

## Requirements

### 功能需求

- **FR-001** 新增配置 `sableos.pricing.entries[]`，每项字段：`provider`（可空 = 任意）、`model`（必填）、
  `currency`（ISO 4217，必填）、`version`（计价版本，必填）、`inputPerMillion`、`cacheReadPerMillion`、
  `cacheWritePerMillion`、`outputPerMillion`（四者均可空；空 = 未定价）。
- **FR-002** 启动期校验：任一金额 `< 0`、`currency` 非法、`model` / `version` 空白、
  `(provider, model, version)` 重复、同 `(provider, model)` 多版本且未配 `active-version`，一律快速失败并点名。
- **FR-003** `currency` 统一大写规范化（`cny` → `CNY`），比较与输出都用规范化值。
- **FR-004** 每调用计价口径：普通输入 = `promptTokens - cacheReadTokens`（缓存读取已含在 prompt 内，不得重复计）；
  缓存读取 = `cacheReadTokens`；缓存写入 = `cacheWriteTokens`；输出 = `completionTokens`。
  `totalTokens` 不参与计价（避免与输入 / 输出重复）。
- **FR-005** 每百万 token 计价：`金额 = 用量 × 单价 / 1_000_000`，用 `BigDecimal.movePointLeft(6)` 精确计算，
  禁止 `double` / `float`，禁止中间舍入。
- **FR-006** `promptTokens` 或 `completionTokens` 为 `null` 时，**整条调用不可计价**，记
  `USAGE_MISSING`（带 `usageField`），不以 0 代替。
- **FR-007** 非零用量对应的单价为 `null` 时，整条调用不可计价，记 `PRICE_FIELD_MISSING`（带 `pricingField`）；
  整个模型条目缺失时记 `PRICE_NOT_CONFIGURED`。
- **FR-008** 明确零（`0`）不要求价格：`cacheWriteTokens == 0` 而 `cacheWritePerMillion == null` 不产生缺失原因。
- **FR-009** `cacheReadTokens` / `cacheWriteTokens` 为 `null` 时按 0 计，但必须在 `assumptions` 里点名
  「缺失按 0」及条数，并置 `cacheUsageAssumedZero=true`。
- **FR-010** 四列用量全为 0 且价格齐备时，该模型计入 `totals` 且金额为 `0`，`complete()==true`。
- **FR-011** 报告必须带估算范围文案（含「已落库 `llm_calls`」「配置单价版本」「不含未记录的调用」）与
  本次用到的计价版本集合。
- **FR-012** 按 `(provider, model, currency, version)` 分组计价后再按币种汇总；同一模型多次调用合并为一行，
  附 `callCount` 与四项 token 合计（只计已计价的调用）。
- **FR-013** 不同币种**不合并**：`totals` 每种币一条，`currencyMerged=false` 显式标注。
- **FR-014** 默认零行为变化：`--cost` 未给且 `sableos.run.cost.enabled` 为 `false` 时不计算、不输出费用。
- **FR-015** stdout 契约零改动：`--output json` 仍 13 字段、`--output jsonl` 仍只有一条 `RUN_TERMINAL`、
  `--output text` 仍只有正文；费用只写 stderr。
- **FR-016** CLI 费用行格式：`[费用估算] <金额> <币种>（计价版本 <版本>）`；多于一种币时追加
  `[费用估算] 未合并币种：CNY, USD`；有缺失时追加一行指明「未计价，不代表免费」；另有一行范围说明。
- **FR-017** 新增只读端点 `GET /api/v1/runs/{runId}/cost`，复用 018 `AccessAuthorizer`（401 / 403 / 404 口径一致），
  返回五字段信封；未装配费用服务时 404。
- **FR-018** 失败尝试（`success=false`）不参与计价，单独计入 `failedCallCount` 并在 scope 说明。
- **FR-019** 缓存读取大于输入（`cacheReadTokens > promptTokens`）属用量自相矛盾，整条调用不可计价并记
  `USAGE_INCONSISTENT`，不静默取负值。

### 关键实体

- **`ModelPrice`**（core）：一条计价配置，含 provider / model / currency / version / 四单价（`BigDecimal`，可空）。
- **`PricingCatalog`**（core）：不可变索引，按 `(provider, model)` 精确 + 通配解析，构造时完成全部校验。
- **`RunCostEstimator`**（core）：输入 `runId` + `llm_calls` 审计，输出 `RunCostReport`；纯函数，无 IO。
- **`RunCostReport`** / **`RunCostTotal`** / **`RunCostLine`** / **`RunCostGap`**（core）：报告值对象。
- **`RunCostService`**（core 端口）+ **`DefaultRunCostService`**：按 `runId` 读审计再估算。
- **`PricingProperties`**（boot）：`sableos.pricing` 绑定，`toCatalog()` 触发校验。

## Success Criteria

- **SC-001** 验收样例精确得到 `0.0021 CNY`（`BigDecimal.compareTo` + `scale` 校验，非 double）。
- **SC-002** 缺价 / 缺 `promptTokens` / 缺 `completionTokens` / 明确零 四类各有独立断言，缺失项不产生金额。
- **SC-003** 多模型同币种相加、多币种不相加，`currencyMerged` 标注正确。
- **SC-004** `--output json` 仍 13 字段（回归断言），`--cost` 只影响 stderr。
- **SC-005** 配置校验四类违规全部启动期失败，严格模式不猜默认值。
- **SC-006** `mvn -q -B verify -Dowasp.skip=true` 全绿，测试数 ≥ 1901；零 Flyway 迁移、零新依赖。

## Assumptions

- `llm_calls` 的 `provider` / `model` 与 `sableos.providers[i].name` 的映射口径一致（显式映射，provider name 即审计里的值）。
- 计价是**估算**：不包含未落库的调用（例如上游已扣费但进程崩溃前未写审计的那一次），报告 scope 已写明。
- 币种只做 ISO 4217 合法性与大小写归一，**不做汇率换算**。
- 审计表结构不变；`llm_calls` 既有的五列用量足够，无需新增列。

## 范围之外

- 不做实时汇率、跨币种换算与财务对账。
- 不做按会话 / 按 Agent 的跨运行成本汇总（那是成本报表的独立 feature）。
- 不改 `SingleRunUsage` 的缓存口径（仍是分解列、不参与求和）。
- 不改 stdout JSON / JSONL 形状，不引入 `json-v2`（与 056 由协调者统一对齐）。
- 不做价格热更新（改配置需重启；与 `sableos.providers` 同一取舍）。
