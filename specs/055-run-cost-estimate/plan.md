# Implementation Plan: 按模型用量估算运行费用

**Branch**: `wychmod/spec-055` | **Date**: 2026-12-13 | **Spec**: [spec.md](./spec.md)

**Input**: Feature specification from `/specs/055-run-cost-estimate/spec.md`

## Summary

一条纯计算链路，四层各司其职：

1. **core（口径与计算）**：新增 `com.sableos.core.cost`——
   `ModelPrice`（一条配置）、`PricingCatalog`（不可变索引 + 全部启动期校验）、
   `RunCostEstimator`（审计 → 报告，纯函数）、`RunCostReport` / `RunCostTotal` / `RunCostLine` /
   `RunCostGap` / `RunCostReason`（值对象）、`RunCostService` + `DefaultRunCostService`（按 `runId` 读审计再估算）。
2. **boot（配置与装配）**：`PricingProperties`（`sableos.pricing`）+ `CostConfiguration`
   （`PricingCatalog` 启动期校验、`RunCostService` Bean）；`AgentConfiguration.singleRunService`
   注入费用服务与 `sableos.run.cost.enabled` 默认开关。
3. **CLI（显式开关）**：`RunCommand` 新增 `--cost`（`Boolean cost` 进 `SingleRunRequest`，null = 跟随部署默认），
   运行结束后由 `RunCostTextRenderer` **只写 stderr**；stdout 契约零改动。
4. **web（只读端点）**：`GET /api/v1/runs/{runId}/cost`，复用 018 `AccessAuthorizer` 与五字段信封。

## Technical Context

**Language/Version**: JDK 21（`maven.compiler.release=21`）；无前端改动。

**Primary Dependencies**: 零新增第三方依赖（`BigDecimal` 与 `java.util.Currency` 都是 JDK 自带）。

**Storage**: **零新增表、零新增 Flyway 迁移**（当前最高 V20）。全部数据来自既有 `llm_calls`。

**Testing**: JUnit 5 + AssertJ。`PricingCatalogTest` / `RunCostEstimatorTest` / `DefaultRunCostServiceTest`（core）、
`PricingPropertiesTest`（boot，无 Spring 上下文，直接构造）、`RunCostApiControllerTest`（web，MockMvc standalone）、
`RunCostTextRendererTest` 与 `RunCommandTest` 追加（cli）。

**Target Platform**: 与既有 CLI / Web 相同的单机与 CI。

**Project Type**: Maven 多模块单体（9 模块，不新增模块）。

**Performance Goals**: 每次估算只读一次 `llm_calls`（复用 `DefaultSingleRunService.outputOf` 已有的那一次快照）；
计价是 `O(调用数 × 分项数)` 的十进制乘法，单次运行量级（几十到几百调用）可忽略。

**Constraints**:

- 禁止 `double` / `float`：单价与金额全 `BigDecimal`，`movePointLeft(6)` 精确移位，**中间零舍入**。
- 缓存口径不得反转：普通输入 = `prompt - cacheRead`，`totalTokens` 不参与计价。
- stdout 契约零改动（13 字段 / 唯一 `RUN_TERMINAL` / TEXT 只有正文）；费用只走 stderr 与只读端点。
- 无跨线程：估算在同一次调用栈里完成，不新增线程、不新增 `TaskDecorator`、不碰 `RuntimeContextSnapshot`。
- 模块方向：`core` 定义全部计算与端口，boot / cli / web 只消费；不新增 `core → *` 边。

**Scale/Scope**: 7 个新 core 类型（含 1 个枚举）+ 1 个 boot 配置类 + 1 个 web 路由 + 1 个 CLI 选项。

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-check after Phase 1 design.*

| 原则 | 判定 | 依据 |
| --- | --- | --- |
| I. JDK 21 + Boot 3.x 单体 | ✅ PASS | 不新增模块与依赖；`BigDecimal` / `Currency` 均 JDK 内置 |
| II. 自实现 ReAct 循环 | ✅ PASS | 不触碰 `ReActLoop`，费用由审计后置推导 |
| III. Spring AI 只用一半 | ✅ PASS | 不引入任何 Spring AI Agent / tool 自动执行 |
| IV. Provider 显式映射 | ✅ PASS | 单价按 `provider name` 显式匹配（与 `ProvidersProperties` 同一键） |
| V. Tool 单模块 + Agent 目录归 core | ✅ PASS | 不触碰 tool 与 Agent 加载 |
| VI. 审计 day one 落库 | ✅ PASS | **只读**既有 `llm_calls`，不新增审计写入路径 |
| VII. Sandbox 接口先行 | ✅ PASS | 不涉及文件 / 网络 / 命令 |
| VIII. 范围收敛 | ✅ PASS | 只是运行结果的估算视图，不新增治理面 |
| IX. 每个 US 可演示 | ✅ PASS | US1~US3 由 core 单测演示，US4 由 CLI / Web 用例演示 |

**Verdict**: **PASS**（无宪章违例，无需豁免）。

## Project Structure

### Documentation (this feature)

```text
specs/055-run-cost-estimate/
├── spec.md              # 本特性规格（含 Clarifications）
├── plan.md              # 本文件
├── tasks.md             # 任务与勾选
└── acceptance-report.md # 验收结论、用例数、命令与结果
```

### Source Code (repository root)

```text
sableos-core/src/main/java/com/sableos/core/cost/
├── ModelPrice.java              # 新增：一条计价配置（金额 BigDecimal 可空，currency 大写规范化）
├── PricingCatalog.java          # 新增：不可变索引 + 启动期校验（重复键 / 多版本歧义 / 通配兜底）
├── RunCostReason.java           # 新增：USAGE_MISSING / USAGE_INCONSISTENT / PRICE_FIELD_MISSING / PRICE_NOT_CONFIGURED
├── RunCostGap.java              # 新增：缺失原因（provider / model / usageField / pricingField / reason / callCount）
├── RunCostLine.java             # 新增：按 (provider, model, currency, version) 的计价明细
├── RunCostTotal.java            # 新增：按币种的合计
├── RunCostReport.java           # 新增：报告（totals / lines / gaps / assumptions / scope / versions / failedCallCount）
├── RunCostEstimator.java        # 新增：审计 → 报告（纯函数，BigDecimal 精确）
├── RunCostService.java          # 新增：按 runId 读取报告的端口
└── DefaultRunCostService.java   # 新增：RunAuditReader + RunCostEstimator

sableos-core/src/main/java/com/sableos/core/run/
├── SingleRunRequest.java        # 修改：新增 Boolean cost（null = 跟随部署默认），保留 6 参兼容构造
├── SingleRunOutput.java         # 修改：新增 RunCostReport cost（第 15 组件），保留 12/13/14 参兼容构造
└── DefaultSingleRunService.java # 修改：注入 RunCostService（可空）+ 默认开关；与 usage/summary 共用同一次审计快照

sableos-boot/src/main/java/com/sableos/boot/cost/
├── PricingProperties.java       # 新增：sableos.pricing 绑定 + toCatalog()
└── CostConfiguration.java       # 新增：PricingCatalog（启动期校验）+ RunCostService Bean

sableos-boot/src/main/java/com/sableos/boot/agent/AgentConfiguration.java
                                  # 修改：singleRunService 注入 RunCostService 与 sableos.run.cost.enabled

sableos-boot/src/main/resources/application.yaml
                                  # 修改：新增 sableos.pricing 段（entries 示例注释 + active-version + enabled）

sableos-cli/src/main/java/com/sableos/cli/command/RunCommand.java
                                  # 修改：--cost 选项 → SingleRunRequest.cost；运行后渲染费用行
sableos-cli/src/main/java/com/sableos/cli/run/RunCostTextRenderer.java
                                  # 新增：报告 → stderr 文本行（金额 / 币种 / 版本 / 缺失 / 范围）

sableos-web/src/main/java/com/sableos/web/api/RunCostApiController.java
                                  # 新增：GET /api/v1/runs/{runId}/cost
sableos-web/src/main/java/com/sableos/web/api/dto/RunCostView.java
                                  # 新增：报告对外视图（全部 String / 数字，金额用 plain string）
```

**Structure Decision**: 沿用既有 9 模块布局——计算与值对象放 `sableos-core`（可脱离 Spring 单测），
配置绑定放 `sableos-boot`（core 不引 Spring Boot 配置注解），呈现分别在 `sableos-cli` 与 `sableos-web`。

## 关键设计

### 1. 计价口径：缓存是分解列，不是额外输入

020 冻结的语义是 `prompt_tokens` **已含**缓存部分，`cache_read_tokens` / `cache_write_tokens` 只是分解列。
因此一次调用的四项计价基数是：

```text
普通输入 = promptTokens - cacheReadTokens     （cacheRead 缺失按 0，但缺口在 assumptions 里点名）
缓存读取 = cacheReadTokens
缓存写入 = cacheWriteTokens
输出     = completionTokens
```

验收样例：`800×2 + 200×0.5 + 0×cacheWrite + 100×4 = 1600 + 100 + 0 + 400 = 2100`（单位：每百万分之一元），
`movePointLeft(6)` 得 `0.002100`。若错误地把 `prompt` 整体乘普通输入价再加缓存读取价，会得到
`1000×2 + 200×0.5 + 400 = 2500`（多收缓存读取那一段），验收会直接失败。

### 2. 三态与「不可计价」的判定顺序

每条成功调用按固定顺序判定，**任一不满足即整条调用不可计价**（不产生金额），并记一条 `RunCostGap`：

1. `usage == null` → `USAGE_MISSING`（`usageField=usage`）。
2. `promptTokens == null` → `USAGE_MISSING`（`promptTokens`）。
3. `completionTokens == null` → `USAGE_MISSING`（`completionTokens`）。
4. `cacheReadTokens > promptTokens` → `USAGE_INCONSISTENT`。
5. 解析不到价格条目 → `PRICE_NOT_CONFIGURED`。
6. 某分项**用量非零**但其单价为 null → `PRICE_FIELD_MISSING`（点名 `pricingField`）。

「明确零」在这一序列里永不触发 5/6 的分项判定之外的失败：`cacheWriteTokens == 0` 且缓存写入价缺失，
按 0 计入且不记缺口——这正是「明确零不需要价格」。

### 3. 为什么金额不设 `scale`、也不做除法

单价是「每百万 token」的十进制数，用量是整数。`(用量 × 单价).movePointLeft(6)` 是精确的十进制移位
（等价于除以 10^6，但不引入 `divide` 的精度与舍入策略）。一旦在中间 `setScale(6, HALF_UP)`，
「同一次运行分两次汇总」与「一次汇总」就可能差一个末位；报告的 `totals` 必须是各 `lines` 的精确和。
展示层（CLI）才做 `stripTrailingZeros().toPlainString()`，验收样例因此恰好输出 `0.0021`。

### 4. 为什么费用不能进 stdout，而放在 `SingleRunOutput` 上

stdout 的 13 字段是签过的契约，加字段即破坏；但费用必须在 CLI 里打印，且 CLI 的 `writer` 只认
`SingleRunOutput`。折中：`SingleRunOutput` 增加 `cost` 组件（**writer 不读它**，JSON 形状不变），
CLI 在 `writeFinal` 之后单独把 `result.cost()` 渲染到 stderr。这样：

- `SingleRunOutputWriterTest` 的 13 字段断言不动；
- 费用只在 `--cost` / `sableos.run.cost.enabled` 时被计算（`cost` 为 null 时连渲染入口都不进）；
- 未来若做 `json-v2`（056），可直接把 `cost` 投影进新 schema，不必再改计算层。

### 5. 与 `usage` / `summary` 共用同一次审计快照

`DefaultSingleRunService.outputOf` 已经读了一次 `runAuditReader.readByRunId`，喂给 `aggregateUsage` 与
`RunSummary.aggregate`。费用直接复用 `snapshot.llmCalls()`，**不第二次查库**，保证「用量为 null」与
「费用不可计价」看到的是同一批行（否则并发写入的新行会让两个视图互相矛盾）。

### 6. 配置校验放在 `PricingCatalog` 的构造器

`parse` 与 `PricingProperties.toCatalog()` 都在装配期执行，问题是「配错了却不报」比「启动失败」贵得多：

| 违规 | 结果 |
| --- | --- |
| 金额 < 0 | `IllegalArgumentException`，点名 `entries[i]` |
| `currency` 不是 ISO 4217 / 空白 | 同上（`java.util.Currency.getInstance` 抛 `IllegalArgumentException` 后包一层） |
| `model` / `version` 空白 | 同上 |
| `(provider, model, version)` 重复 | 同上 |
| 同 `(provider, model)` 多版本且未配 `active-version` | 启动失败（不猜「取最新」） |
| `active-version` 指向的版本不在候选里 | 启动失败 |

## Complexity Tracking

无宪章违例，无复杂度豁免。
