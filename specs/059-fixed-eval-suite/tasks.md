# Tasks — 固定评测集（059-fixed-eval-suite）

**Status**: 全部完成

> 按 [spec.md](./spec.md) 的 FR-001 ~ FR-019 与 [plan.md](./plan.md) 的 D-01 ~ D-06 拆分。
> 顺序是「判定地基 → 隔离执行 → 报告与对照 → CLI → 验收」：前一段不成立时，后一段的数字没有意义。

## 1. 开工与依赖（H0）

- [x] T001 核对前置：018 `runs`（`entry_point` / `mode` 列）、021 `ToolGrant`、025 `TaskWorkspaceService` 普通目录模式、030 `RunMode.PREFLIGHT` 与 `PreflightToolGate`、035/048 `RunAuditReader` 最小化摘要、043 `ToolPreExecutionGuard`。确认**零新增 Flyway 迁移**（当前最高 V20）与**零新增依赖**（SnakeYAML 已在 core 的 compile 依赖里）。
- [x] T002 确认判定输入必须是**审计事实**：`read_file` 的 `inputSummary.path`（048 保留 `path` / `offset` / `limit`）与 `execution_mode` 是唯一证据来源；答复文本只作为关键词输入。
- [x] T003 确认复用 `RunMode.PREFLIGHT` 但不能复用 030 的试跑策略：新增评测入口名 `eval`，让 `PreflightToolGate` 直接放行、由 `EvalToolGuard` 接管副作用拒绝。不新增 `RunMode` 枚举值（会牵动三处生产分支与历史 `runs.mode` 数据）。

## 2. US1 — 跑一遍固定题库并拿到可信判定（P1，FR-001 ~ FR-005 / FR-009）

- [x] T004 题库 schema：`evals/suite-001/questions.yaml`（`schemaVersion` / `suiteVersion` / 每题 `id` / `title` / `prompt` / `sampleVersion` / `allowedTools` / `fixtures` / `expected` / `maxIterations` / `timeoutMs`），首批三题 `boot-main-class` / `missing-file` / `survey-only`。
- [x] T005 `EvalSuiteLoader`：SnakeYAML `SafeConstructor`、禁止重复键、逐层拒绝未知字段、`id` 必须 kebab-case 且唯一、`allowedTools` 非空、`expected` 至少一条规则、`fixtures` 只接受安全的仓库相对路径；语法错误点名文件与「行:列」，结构错误点名字段路径。坏题快速失败，绝不跳过。
- [x] T006 判定器 `EvalJudge`（纯函数）：`contains` / `containsAny` / `fileReadRequired` / `answerMentionsPath` / `noWrite` / `nonEmpty`，未通过原因带固定前缀。`fileReadRequired` 只看审计事实，「猜中但没读」必判失败。
- [x] T007 测试：`EvalSuiteLoaderTest`（8 例，含语法错误点名、未知字段、重复 id、空工具集、空判定规则、绝对 fixture 路径、不支持的 schema）、`EvalJudgeTest`（12 例，含猜中无读取、读错文件、路径归一、缺失文件否定语义、写尝试、实际改动、空答复、缺路径）。

## 3. US2 — 每题隔离执行（P1，FR-003 / FR-006 / FR-007 / FR-011 / FR-012）

- [x] T008 `EvalToolGuard`：评测运行里写 / 外发 / Shell 类工具**无条件**拒绝，拒绝原因固定 `[DENIED:EVAL]`；非评测运行零影响。分类表 `EvalToolClasses` 与授权层解耦，避免「工具下线后历史违规消失」。
- [x] T009 装配：`EvalToolGuardConfiguration` 把评测守卫与 043 的 `shellArgumentGuard` 合成唯一 `@Primary` bean（执行器只注入一个守卫）；按 bean 名取 043 的守卫，避免自引用。
- [x] T010 `PreflightToolGate` 对 `EvalRuns.ENTRY_POINT` 直接放行——否则试跑只读白名单会把 `read_file` 记成 `SKIPPED`，评测永远拿不到读取证据。
- [x] T011 `DefaultEvalRunner`：每题派生 Agent（只含题目白名单与迭代上限）、开独立 `eval` 渠道 `PROTECTED` 会话、经 025 普通目录模式建独立工作区并复制样本、`RunMode.PREFLIGHT` 受理一次运行、在虚拟线程里调 `AgentService.process`、按 `runId` 读审计判定。上下文一律经 `RuntimeContextSnapshot` 显式安装（无 `InheritableThreadLocal`、无第二个 `TaskDecorator`）。
- [x] T012 并发有界：`sableos.eval.concurrency`（默认 1，上限 8），`Semaphore` + 虚拟线程执行器；完成顺序不影响报告顺序（按题库声明顺序重排），未出结果的题记 `SKIPPED`。
- [x] T013 环境故障与判定失败分列：provider 不可达 / 恢复中止 / 样本源缺失 → `ERROR`；正常收尾但规则未满足 → `FAILED`；非 `COMPLETED` 终态按 FR-011 记 `FAILED` 并写明终态。
- [x] T014 读取路径口径：审计里可能是绝对路径，判定前折算成「相对仓库根」再比；仓库外的绝对路径不折算，因此不会被误判成读了目标文件。
- [x] T015 评测临时会话与试跑会话一样从普通会话列表排除：`SessionRepository.findVisible` / `search` 增加第二个排除渠道，`JpaSessionManager` 传 `eval`。
- [x] T016 测试：`EvalRunnerTest`（11 例，含 SC-001 通过 / 绝对路径折算 / 仓库外路径不算证据 / SC-002 猜中无读取 / SC-006 写尝试 / SC-003 缺失文件 / SC-012 provider 故障 / 样本源缺失 / 沙箱前置 / 逐题独立会话与运行 / 声明顺序）、`EvalToolGuardTest`（4 例）、`EvalSuiteEndToEndTest`（3 例整机：真库真 ReAct 真审计、写工具 `DENIED` 零执行、provider 故障记 `ERROR`）。

## 4. US3 — 报告与对照（P1，FR-008 / FR-013 ~ FR-015）

- [x] T017 `EvalReport` / `EvalQuestionResult` / `EvalReportSummary`：逐题 `status` / `failureReasons` / `runId` / `usage` / `toolCallCount` / `executedToolCount` / `durationMs` / `violations` / `notes`；汇总通过率分母只含 `PASSED + FAILED`，用量三态合计（任一题缺失即整体 null）。
- [x] T018 `EvalEnvironment` + `EvalFingerprints`：`suiteVersion`、样本 `sha256`、模型、provider、提示词指纹、工具配置指纹，全部进报告。
- [x] T019 `EvalComparator` / `EvalComparison`：按题号比状态，`newlyPassed` / `regressed` / `notExecuted` / `stillFailing`；`PASSED → ERROR` 也算退步；题库版本或模型不同时 `comparable=false` 并列出原因，仍给结构性差异。
- [x] T020 测试：`EvalComparisonTest`（7 例，含 SC-004「总通过率上升仍点名退步」）、`EvalReportSummaryTest`（6 例，含 ERROR 不进分母、全 ERROR 通过率为 n/a、用量三态）、`EvalFingerprintsTest`（6 例）。

## 5. US4 — CLI 入口（P2，FR-016 ~ FR-019）

- [x] T021 `sableos eval --suite/--baseline/--out/--agent/--output/--concurrency`，`--help` 可用；题库路径相对当前工作目录。参数与题库校验在起 Spring **之前**完成，错误零运行、零审计。
- [x] T022 退出码自成一套：全过 `0`、有 `FAILED` `1`、有 `ERROR` `2`、参数 / 题库错误 `3`（显式不复用 `SingleRunExitCode` 的输入错误 `2`）。
- [x] T023 `EvalJsonCodec`（手写，报告可被 `--baseline` 读回）+ `EvalTextReporter`（人读摘要只写 stderr，退步单独一段）。
- [x] T024 `application.yaml` 补 `sableos.eval.agent` / `sableos.eval.concurrency` 默认值与注释；`EvalProperties` 绑定并夹取越界值。
- [x] T025 测试：`EvalCommandTest`（9 例：`--output` 非法、`--concurrency` 越界、题库坏、基准缺失、全过、三种失败状态退出码、JSON 到 stdout、`--out` 落盘、对照点名退步）。

## 6. 装配、文档与验收

- [x] T026 `EvalConfiguration`：`EvalRunner` 生产实现 + `EvalSandboxProbe`（工作区根不在沙箱白名单内时整集 `ERROR`，而不是让每题「莫名其妙地失败」）；025 未装配时用明确失败的占位实现，不阻塞启动。
- [x] T027 零迁移、零新依赖、零 `ddl-auto`、零前端改动，已按约束逐项核对。
- [x] T028 全量 `mvn spotless:apply` + `mvn -q -B verify -Dowasp.skip=true` 全绿，测试数 ≥ 1901（见 acceptance-report）。
- [x] T029 更新 [acceptance-report.md](./acceptance-report.md)，`spec.md` 状态改为 Implemented。
