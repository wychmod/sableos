# Implementation Plan: 调查类子任务回传结论、依据与未验证项

**Branch**: `wychmod/spec-052` | **Date**: 2026-12-13 | **Spec**: [spec.md](./spec.md)

**Input**: Feature specification from `/specs/052-delegation-evidence-contract/spec.md`

## Summary

在 023 的委派链路上补两层「可复核」：

1. **模板（输入侧）**：新增纯静态类 `DelegationTaskTemplate`，`DefaultDelegationServiceImpl.execute` 在调用
   `startChild(...)` 前用 `childTaskPrompt(request.taskPrompt())` 拼出「原文 + 固定三段要求」。模板只进子运行的输入，
   不进 `task_input_json`、不进 `request_fingerprint`，因此幂等键与重放语义零变化。
2. **收口（输出侧）**：新增纯函数类 `DelegationResultSummary`，`summarize(...)` 改为
   「先脱敏 → 再解析三段 → 补缺失标注 → 按 `summaryMaxChars` 折叠 / 分摊截断」。折叠依据时写入
   「依据见子会话 `<childSessionId>`」作为回查锚点。
3. **可发现性**：`DelegationTools.delegate_task` 的模型可见 `description` 写清三段回传与使用方式。

配置面只新增 `sableos.delegation.evidence-contract-enabled`（默认 `true`），`DelegationSettings` 保留 10 参兼容构造。
**零迁移、零依赖、零新端点。**

## Technical Context

**Language/Version**: JDK 21（源码与字节码锁定 21；不用 record pattern / pattern switch，PMD 6.55 按 17 级解析）

**Primary Dependencies**: 无新增。模板与收口都是 `java.lang` 纯文本处理；脱敏复用既有 `SensitiveDataSanitizer`

**Storage**: 不涉及。`work_orders.result_summary` 仍是 `TEXT`，本规格不新增列、不新增表

**Testing**: JUnit 5 + AssertJ + Mockito（`DefaultDelegationServiceTest` 的 mock 子运行）；反射读 `@Tool` 描述

**Target Platform**: 单二进制 fat JAR，Windows / Linux 开发机

**Project Type**: Maven 多模块单体后端（本规格不触碰前端）

**Performance Goals**: 模板拼接与摘要解析都是 O(文本长度) 的字符串操作，发生在每次派工的收尾路径上，无额外 IO / 网络

**Constraints**:
- 模板**追加**，永不改写原文；不参与指纹
- 摘要先脱敏后判结构；总长恒 ≤ `summaryMaxChars`
- 不改 `query_work_order` 的返回形状
- core 不 import tool 类型（`ArchitectureTest` 红线）；本规格的改动全在 core 与 tool 的既有文件内
- 不改 023 的授权 / 配额 / 深度 / 写入门禁；不改 022 交互路由

**Scale/Scope**: 3 个用户故事；2 个新类（core）+ 3 个既有文件改动（`DefaultDelegationServiceImpl`、
`DelegationSettings`、`DelegationProperties`）+ 1 个模型可见描述

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-check after Phase 1 design.*

| 宪章条款 | 本规格的符合性 |
| --- | --- |
| I. JDK 21 + Spring Boot 3.x 单体 | ✅ 只用 JDK 21 既有 API（`String`、`LinkedHashMap`、switch 表达式）；无新运行时依赖 |
| II. 自实现 ReAct | ✅ 不触碰 `ReActLoop`、`PromptBuilder`、`ToolExecutor`；只改委派编排与工具描述 |
| III. Spring AI 只用一半 | ✅ 只改 `@Tool` 注解的 `description`；不引入自动 tool 执行 |
| IV. Provider 显式映射 | ✅ 不涉及 |
| V. Tool 三档且只有一个模块 | ✅ 改动在 `sableos-tool` 既有 `DelegationTools` 内，不拆模块 |
| VI. 审计 day one 落库 | ✅ 摘要仍落 `work_orders.result_summary`；不新增旁路存储 |
| VII. Sandbox 接口先行 | ✅ 模板与摘要都是纯文本，不碰文件 / 进程 / 网络 |
| VIII. 范围收敛 | ✅ 只在既有委派能力上补「输入约定 + 输出收口」，不新增治理面 |
| IX. 每个 user story 可演示 | ✅ US1 / US2 / US3 各有独立自动化验收；US2 有幂等回归用例 |

**判定：通过。** 无宪章冲突，无需简化说明（Complexity Tracking 为空）。

## Project Structure

### Documentation (this feature)

```text
specs/052-delegation-evidence-contract/
├── spec.md              # 本规格
├── plan.md              # 本文件
├── tasks.md             # 任务拆分
└── acceptance-report.md # 验收结论、用例数、命令与结果
```

（不单独产出 `research.md` / `data-model.md` / `contracts/`：本规格不新增实体、不新增端点，
数据形状无变化——`result_summary` 只是正文更结构化。）

### Source Code (repository root)

```text
sableos-core/src/main/java/com/sableos/core/delegation/
├── DelegationTaskTemplate.java          # 新增：追加式三段回传要求（纯静态）
├── DelegationResultSummary.java         # 新增：三段解析 + 缺失标注 + 折叠 / 分摊截断（纯函数）
├── DelegationSettings.java              # 改：新增 evidenceContractEnabled + 10 参兼容构造
└── DefaultDelegationServiceImpl.java    # 改：childTaskPrompt(...) 注入模板；summarize(...) 收口

sableos-boot/src/main/java/com/sableos/boot/delegation/
└── DelegationProperties.java            # 改：新增 evidenceContractEnabled 绑定与透传

sableos-boot/src/main/resources/
└── application.yaml                     # 改：sableos.delegation.evidence-contract-enabled: true（带注释）

sableos-tool/src/main/java/com/sableos/tool/builtin/
└── DelegationTools.java                 # 改：delegate_task 模型可见描述写清三段回传与回查纪律

sableos-core/src/test/java/com/sableos/core/delegation/
├── DelegationTaskTemplateTest.java      # 新增：追加语义、空原文、三段标题
├── DelegationResultSummaryTest.java     # 新增：齐全 / 缺段 / 折叠 / 极端上限 / 脱敏后判结构 / 空答复
└── DefaultDelegationServiceTest.java    # 改：新增 5 条 052 端到端用例（含 dedup 回归）

sableos-tool/src/test/java/com/sableos/tool/builtin/
└── DelegationToolsTest.java             # 改：新增 1 条描述契约用例
```

## 数据形状（不新增实体，只说明正文变化）

`work_orders.result_summary` 的典型内容从「任意截断文本」变为：

```text
## 结论
<一句话可执行 / 可判断的结论>

## 依据
- <路径>:<行号>
- <路径>:<行号>（未实跑）

## 未验证项
- <没做过的 / 需要人复核的>
```

- 缺失段写 `未提供『依据』段` 等固定标注；
- 摘要超限且依据折叠时，依据段正文为
  `依据见子会话 `web:u1:agent:wo-wo_<id>`（摘要超限，依据未随摘要回传）`；
- 开关关闭时退回原样（任意文本，按 `summaryMaxChars` 截断）。

## 模板与收口口径

```text
派发（execute）：
  childPrompt = evidenceContractEnabled
                  ? taskPrompt + "\n\n" + DelegationTaskTemplate.INSTRUCTION
                  : taskPrompt
  startChild(..., childPrompt, ...)
  taskInputJson 仍写 request.taskPrompt()（原文）
  fingerprint 仍只算 request.taskPrompt()（原文）

收尾（summarize）：
  text      = reply 非空 ? reply : lastAssistantText(childSession)
  sanitized = SensitiveDataSanitizer.sanitize(text)      ← 先脱敏
  if !enabled: 返回 truncate(sanitized, summaryMaxChars)  ← 023 行为
  否则 DelegationResultSummary.render(sanitized, childSession.id(), summaryMaxChars)
```

**为什么模板不落库**：`task_input_json` 是「调用方请求了什么」的记录，用于指纹比对与审计复核；
写入服务端模板会让「同一请求」在不同版本下指纹不同，直接破坏幂等。模板是**本进程的行为约定**，不是任务数据。

**为什么依据折叠带 childSessionId**：`WorkOrder` 已持久化 `child_session_id`，主 Agent 无需额外查询即可用
`query_work_order` / Web 会话接口回查子会话历史，正好对应待办里「沿用时工单的脱敏摘要交回主 Agent」的回查路径。

**为什么极端小上限退化到硬截断**：`summaryMaxChars` 由运维配置，若上限小于三段标题本身，
「结构完整」与「长度受控」不可能同时满足。本规格选择**长度约束优先**（避免摘要撑爆父会话），
并把这一取舍写进 FR-012 与用例。

## 风险与回退

| 风险 | 处置 |
| --- | --- |
| 模板让子运行提示词变长，抬高 token 成本 | 模板约 200 字符（≈100 tokens），相对一轮 ReAct 可忽略；开关可整体关闭 |
| 旧测试断言摘要等于原始答复 | `DefaultDelegationServiceTest` 只断言 `summaryForParent().isNotBlank()`；新增用例显式覆盖结构 |
| 折叠依据后主 Agent 忘了回查 | 描述里写明「依据为『未提供』时应先补查」；折叠提示含子会话标识 |
| 摘要解析把正文里的 Markdown 标题误当段标题 | 只认 `##` / `###` 且标题文本恰为「结论 / 依据 / 未验证项」；其他标题按正文处理 |
| 结构判定依赖语言（中文标题） | 模板与解析共用同一个常量类，标题是同一份字符串；改语言两处一起改 |

## 回滚影响

无迁移、无 schema 变化。回退只需还原 6 个生产文件；已落库的 `result_summary` 顶多是一段多标题文本，
旧代码按普通文本展示，`query_work_order` 与父会话读路径零变化。
