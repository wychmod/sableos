# 验收报告 — 调查类子任务回传结论、依据与未验证项（052）

**Feature**: `052-delegation-evidence-contract`

**Date**: 2026-12-13

**Branch**: `wychmod/spec-052`

**Scope**: 阶段一待办 §6.5「调查类子任务回传结论和证据」——任务模板的三段回传约定 + 摘要结构化收口 + 主 Agent 可读性。

## 结论

待办要求的三项回传内容（结论、文件依据、未验证项）已落成**追加式任务模板**与**摘要结构化收口**，
`delegate_task` 的模型可见描述也写清了用法。`mvn -q -B verify -Dowasp.skip=true` 全绿：
**Surefire 1916**（基线 1901，新增 **15** 条）/ 0 失败 / skipped 1（`ArtifactRetentionPostgresIT` 无 PostgreSQL 时 `assumeTrue`），
**Failsafe 8** / 0 失败。**零新增 Flyway 迁移（最高仍为 V20）、零新增第三方依赖。**

## 命令与结果

| 命令 | 结果 |
| --- | --- |
| `mvn spotless:apply` | 通过（格式违规自动修复后再验证） |
| `mvn -q -B verify -Dowasp.skip=true` | BUILD SUCCESS；Surefire 1916 / 0 失败 / skipped 1；Failsafe 8 / 0 失败 |
| `mvn -B -o -pl sableos-core -am test -Dtest=DefaultDelegationServiceTest` | 21 条通过（原 16 条 + 新增 5 条） |
| `mvn -B -o -pl sableos-core -am test -Dtest=DelegationResultSummaryTest,DelegationTaskTemplateTest` | 9 条通过（7 + 2） |
| `mvn -B -o -pl sableos-tool -am test -Dtest=DelegationToolsTest` | 7 条通过（原 6 条 + 新增 1 条） |

测试数按 `target/surefire-reports/TEST-*.xml` 的 `tests` 属性逐文件汇总（**不读 `.txt`**，`@Nested` 会漏计）；
分模块：726 + 69 + 411 + 182 + 83 + 31 + 272 + 36 + 106 = **1916**；Failsafe 8。

## 新增用例（15 条）

### US1 — 摘要三段收口（`DelegationResultSummaryTest`，7 条）

| 用例 | 钉住的分支 / 常量 |
| --- | --- |
| `completeReplyKeepsAllThreeSections` | 三段齐全且正文原样保留；不出现缺失标注 |
| `unstructuredReplyMarksAllSectionsMissing` | 乱答 → 依据 / 未验证项标缺失；无标题文本作为「结论」兜底，不丢信息 |
| `missingEvidenceIsAnnotatedWithoutDroppingOtherSections` | 只缺依据段时其余两段保留 |
| `tinyLimitFoldsEvidenceAndKeepsConclusionAndUnverified` | `maxChars=120` → 总长 ≤ 120、结论与未验证项保留、依据折叠为子会话引用、行号依据消失 |
| `extremeLimitStillRespectsLengthBound` | `maxChars=40` 仍恒 ≤ 40（长度约束优先于结构） |
| `structureIsJudgedAfterRedaction` | 先脱敏后判结构：`password=…` 被替换不影响「依据」段识别 |
| `blankReplyYieldsEmptySummary` | 空 / null 答复返回空串，不生成只有标题的空壳 |

### US1 / US2 / US3 — 端到端（`DefaultDelegationServiceTest`，新增 5 条）

| 用例 | 钉住的分支 |
| --- | --- |
| `evidenceTemplateDoesNotChangePromptOrFingerprint` | 子运行 prompt = 原文 + 模板；落库 `taskInputJson.prompt` 等于原文；同参重放 `deduplicated=true` 且子运行仅 1 次 |
| `structuredChildReplyBecomesThreeSectionSummary` | 结构化答复 → 摘要三段齐全，`resultSummary` 与 `summaryForParent` 同值 |
| `unstructuredReplyWithSecretIsAnnotatedAndRedacted` | 乱答 + `token=sk-…` → 缺失标注 + `[REDACTED]`，明文密钥不出现 |
| `tinySummaryBudgetFoldsEvidenceToChildSession` | `summaryMaxChars=120` → 总长 ≤ 120、结论 + 未验证项保留、折叠提示含真实 `childSessionId` |
| `disablingEvidenceContractRestoresLegacyPromptAndSummary` | 开关关闭 → prompt 严格等于原文、摘要严格等于原文（023 行为） |

### US2 — 模板纯函数（`DelegationTaskTemplateTest`，2 条）

| 用例 | 钉住的分支 |
| --- | --- |
| `templateAppendsWithoutRewritingPrompt` | 原文逐字在前；三段标题齐全；模板含「未实跑」「路径:行号」 |
| `blankPromptReturnsInstructionOnly` | 空 / null 原文只返回模板，不产生前导空行 |

### 主 Agent 可读性（`DelegationToolsTest`，1 条）

| 用例 | 钉住的分支 |
| --- | --- |
| `delegateTaskDescriptionDocumentsEvidenceContract` | 反射读 `@Tool` 描述，断言「结论 / 依据 / 未验证项 / 路径:行号」四个短语都在 |

## 生产代码改动

| 文件 | 改动 |
| --- | --- |
| `sableos-core/.../delegation/DelegationTaskTemplate.java`（新增） | 纯静态模板：三段标题常量、`INSTRUCTION`、`apply(String)` 追加 |
| `sableos-core/.../delegation/DelegationResultSummary.java`（新增） | 三段解析、缺失标注、折叠与分摊截断；总长恒 ≤ `summaryMaxChars` |
| `sableos-core/.../delegation/DelegationSettings.java` | 新增 `evidenceContractEnabled` + 10 参兼容构造（缺省 `true`） |
| `sableos-core/.../delegation/DefaultDelegationServiceImpl.java` | `execute` 用 `childTaskPrompt(...)` 传模板；抽出 `openChildRun(...)`（仅拆方法体，顺序语义不变）；`summarize` 先脱敏后收口 |
| `sableos-boot/.../delegation/DelegationProperties.java` | 新增 `evidenceContractEnabled` 绑定并透传给 `toSettings()` |
| `sableos-boot/src/main/resources/application.yaml` | 新增 `sableos.delegation.evidence-contract-enabled: true`（带注释） |
| `sableos-tool/.../builtin/DelegationTools.java` | `delegate_task` 模型可见描述写清三段回传与「先沿依据回查、依据缺失先补查」 |

## 与任务书的前提差异（以代码为准）

1. **任务书写「在现有委派任务模板中约定」**——实际**不存在任何任务模板**：`taskPrompt` 原样交给子运行。
   已按任务书的「A. 任务模板」要求新建 `DelegationTaskTemplate`，而不是去改一个不存在的模板。
2. **「只在调查类生效」的判据**：023 v1 的工单恒为只读同步调查类（写工具默认被只读硬过滤、跨 Agent / 异步默认关闭），
   没有可区分的「非调查类」；`delegate_task` 也没有 `intent` 参数。因此用全局配置
   `sableos.delegation.evidence-contract-enabled`（默认 `true`）控制，而不是给一个没人能设的 `taskData.intent`。
   理由见 spec 的 Clarifications。
3. **模板不参与 `request_fingerprint`**：`fingerprint` 与 `task_input_json.prompt` 都仍只吃调用方原文，
   既有幂等键与重放语义零变化（由 `evidenceTemplateDoesNotChangePromptOrFingerprint` 钉住）。
4. **验收里「分别派只读工单调查启动入口与环境条件」**：自动化用两条机制用例覆盖——三段齐全（启动入口类问答）
   与「未实跑 / 未验证项」保留（环境条件类问答）。两份真实调查由协调者按演示口径手跑，不属于单测范围。

## 关键口径复核

- **脱敏顺序**：`summarize` 固定为 `redact(text)` → `DelegationResultSummary.render(...)`。
  先脱敏后解析，避免「脱敏吞掉标题 → 误报依据缺失」。
- **长度约束**：折叠路径先算 `format("", "", "") + foldedEvidence` 的固定开销，再用剩余预算分摊结论与未验证项；
  上限极端小时退化为硬截断，**任何路径都不超过 `summaryMaxChars`**。
- **模板开关关闭**：`childTaskPrompt` 返回原文，`summarize` 走 023 的 `truncate(redact(text), …)`，两条路径零残留。
- **`query_work_order` 契约**：`summary` 字段仍取 `resultSummary`，返回形状未变，`DelegationToolsTest` 既有断言原样通过。
- **PMD / Checkstyle / SpotBugs**：`execute` 抽出 `openChildRun` 仅为满足 P3C 方法长度门槛；
  模板与收口类里的 `"\n"` / `'#'` / `2` 已全部提为具名常量，`mvn verify` 的 PMD 关卡通过。

## 已知遗留

- 模板与解析器共用同一份标题常量，**标题是中文**；若将来做多语言，需让模板与解析同时读取同一配置，不能只改一侧
  （否则「子运行按英文标题回传 → 解析器认不出」）。
- 是否「已实跑」仍靠子运行在「未验证项」里自述，本规格不做二次模型调用去核验依据真伪；
  「依据缺失先补查」是写进 `delegate_task` 描述的行为约束，不是强制门禁。
- 未改 `AGENTS.md`、`docs/reports/`、`WORKSPACE` 之外的任何文档（按任务书要求交回协调者）。
- 无迁移、无新表、无新依赖；`result_summary` 只是正文更结构化，旧代码按纯文本展示即可。
