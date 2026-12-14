# Tasks — 调查类子任务回传结论、依据与未验证项（052-delegation-evidence-contract）

**Status**: 全部实现，全量门禁绿

> 按 [spec.md](./spec.md) 的 FR-001 ~ FR-016 拆分。US2（模板 + 幂等）是地基，先做；
> US1（摘要结构）依赖它产出的三段答复；US3（配置开关）在两者之上收口。
> 每步跑 `mvn -B -o -pl <module> -am test -Dtest=<Class>`。

## 1. 开工与基线（H0）

- [x] T001 核对基线：`DefaultDelegationServiceImpl.execute` 调 `startChild(..., request.taskPrompt(), ...)`、
      `summarize` 只做 `truncate(redact(text), summaryMaxChars)`、`fingerprint` 覆盖原始 `taskPrompt`、
      `DelegationSettings` 为 10 参 record、`DelegationProperties.toSettings()` 是唯一绑定入口、
      `DelegationTools.delegate_task` 的描述。确认**无新增迁移**、**无新增依赖**。

## 2. US2 — 模板追加与幂等（P1，FR-001 ~ FR-004）

- [x] T002 [US2] 新增 `com.sableos.core.delegation.DelegationTaskTemplate`：三段标题常量、`INSTRUCTION` 固定要求、
      `apply(String)` 追加（原文逐字保留，空原文只返回模板）；要求里写明「路径:行号」「未实跑」。
- [x] T003 [US2] `DefaultDelegationServiceImpl` 新增 `childTaskPrompt(String)`，`execute` 把它传给 `startChild`；
      `taskInputJson` 与 `fingerprint` 仍只吃 `request.taskPrompt()` 原文。
- [x] T004 [US2] `DelegationTaskTemplateTest`：追加不改原文、三段标题齐全、模板含「未实跑」「路径:行号」、空原文只返回模板。
- [x] T005 [US2] `DefaultDelegationServiceTest` 增加端到端用例（记录子运行实收 prompt）：
      原文在首、模板在后、落库 `taskInputJson.prompt` 等于原文、同参第二次派发 `deduplicated=true` 且子运行调用 1 次。

## 3. US1 — 摘要结构化收口（P1，FR-005 ~ FR-008、FR-013、FR-014）

- [x] T006 [US1] 新增 `com.sableos.core.delegation.DelegationResultSummary`：解析 `##` / `###` 三段、
      缺失或空正文写固定标注、首段无标题文字作为结论兜底、空白答复返回空串。
- [x] T007 [US1] `DefaultDelegationServiceImpl.summarize` 改为「先脱敏 → `render(...)`」；
      开关关闭时仍走 023 的 `truncate(redact(text), …)`。
- [x] T008 [US1] `DelegationResultSummaryTest`：三段齐全、全乱答标两段缺失、只缺依据段、脱敏后判结构（不误报缺失）、
      空答复为空串。
- [x] T009 [US1] `DefaultDelegationServiceTest` 增加两条：结构化答复 → 三段齐全、`resultSummary` 等于回传摘要；
      乱答 + `token=sk-…` → 缺失标注 + `[REDACTED]`。
- [x] T010 [US1] 核验 `query_work_order` 的 `summary` 语义不变（仍取 `resultSummary`），不新增字段。

## 4. US3 — 摘要上限与配置开关（P2，FR-009 ~ FR-012）

- [x] T011 [US3] `DelegationResultSummary` 实现折叠策略：超限时保留「结论 + 未验证项」，依据折叠为
      「依据见子会话 `<childSessionId>`（摘要超限，依据未随摘要回传）」；折叠后仍超限则按剩余预算分摊截断；
      极端小上限硬截断，**总长恒 ≤ `summaryMaxChars`**。
- [x] T012 [US3] `DelegationResultSummaryTest`：`summaryMaxChars=120` 折叠依据且总长 ≤ 120；`=40` 仍不超限。
- [x] T013 [US3] `DefaultDelegationServiceTest`：`summaryMaxChars=120` 的端到端折叠用例（依据折叠提示含真实 `childSessionId`）。
- [x] T014 [US3] `DelegationSettings` 新增 `evidenceContractEnabled` + 10 参兼容构造（缺省 `true`）；
      `DelegationProperties` 新增同名属性并透传；`application.yaml` 补带注释的 `evidence-contract-enabled: true`。
- [x] T015 [US3] `DefaultDelegationServiceTest`：开关关闭 → 子运行收到原文、摘要等于原文（无模板、无结构收口）。

## 5. 主 Agent 可读性（FR-015）

- [x] T016 `DelegationTools.delegate_task` 的模型可见 `description` 写清「结论 / 依据 / 未验证项」三段、
      依据带 `路径:行号`、依据缺失应「先补查而不是直接采信」。
- [x] T017 `DelegationToolsTest`：反射读 `@Tool` 描述，断言四个关键短语都在。

## 6. 收尾

- [x] T018 回归：`DefaultDelegationServiceTest` 全 21 条（含既有 TC-023-01..04）保持通过，断言强度不削弱；
      `DelegationPolicyTest` / `DelegationQuotaManagerTest` / `DelegationToolsTest` 保持通过。
- [x] T019 `mvn spotless:apply`；`mvn -q -B verify -Dowasp.skip=true` 全绿；测试数 ≥ 1901（基线）。
- [x] T020 交回协调者：结论与用例数写进 `acceptance-report.md`；不合并、不 push、不改 `AGENTS.md` / `docs/reports/`。

## 完成判据

- 模板追加不改原文、不影响幂等，有端到端用例；
- 三段齐全 / 乱答缺失标注 / 极小上限折叠 / 脱敏后判结构四类都有自动化用例；
- 零新增 Flyway 迁移、零新增第三方依赖；
- 全量 `mvn verify` 绿，测试数 ≥ 1901。
