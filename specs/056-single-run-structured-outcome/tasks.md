# Tasks — 单次运行区分正常完成 / 部分完成 / 提前停止（056-single-run-structured-outcome）

**Status**: 全部完成

> 按 [spec.md](./spec.md) 的 FR-001 ~ FR-015 拆分。US1（结构化结果）与 US2（未完成原因）共用同一套推导核心，
> US3（旧格式零破坏 + 显式 v2）是输出层接线，US4（退出码）只依赖 US1 的 `outcome`。顺序实施，前两个由 core 单测独立演示。

## 1. 开工与依赖（H0）

- [x] T001 核对前置：018 的 `RunStatus` / `terminalReason`、035 的 `RunStopReason`（`COMPLETED` / `MAX_ITERATIONS` /
  `REPEATED_FAILURE`）、024 的 `SessionTodoStore.get(sessionId)` 与 `SessionTodoItem`、033 的 `SingleRunOutputFormat` /
  `SingleRunExitCode` / `SingleRunOutputWriter`；确认**无新增 Flyway 迁移**（最高仍 V20）。
- [x] T002 确认委派同步语义：023 `DefaultDelegationServiceImpl.dispatch → runWithPermit → execute → awaitChild`
  在父运行返回前收敛工单；`DelegationMode.ASYNC` 仍走同一同步 `execute`，无「先返回后跑」分支 →
  「父运行完成但仍有排队工单」不可构造，按 `NOT_APPLICABLE` 输出并在 spec Clarifications 写明。

## 2. US1 — 只读结构化结果就能分辨怎么结束的（P1，FR-001、FR-002、FR-006、FR-007）

- [x] T003 [US1] core 新增 `SingleRunOutcome`：六值枚举 + `from(RunStatus, terminalReason)` 唯一推导入口；
  `STOPPED` 不引入。
- [x] T004 [US1] core 新增 `SingleRunTaskSource` / `SingleRunSubtaskState` / `SingleRunIncompleteCode` /
  `SingleRunIncompleteReason`（不可变副本、非空校验）。
- [x] T005 [US1] core 新增 `SingleRunOutcomeDetail`：`outcome` / `stopReason` / `completed` / `taskSource` /
  `subtasks` / `incompleteReasons` / `partialOutputIncomplete`，构造期不可变化。
- [x] T006 [US1] core 新增 `SingleRunOutcomeResolver`：按状态决定是否读 `SessionTodoStore`；取消 / 超时不读、不改写；
  存储异常降级 `NOT_AVAILABLE`；`MAX_ITERATIONS` / `REPEATED_FAILURE` 各产出一条原因。
- [x] T007 [US1] `SingleRunExitCode` 增 `PARTIAL(3)`；`fromStatus` 保持不变（`COMPLETED → 0`）。
- [x] T008 [US1] 测试：`SingleRunOutcomeTest` 覆盖 6 种状态 × 原因组合 + 未知原因 + `REJECTED`；
  `SingleRunOutcomeResolverTest` 覆盖取消 / 超时不读待办、存储异常降级、`MAX_ITERATIONS` / `REPEATED_FAILURE` 原因项。

## 3. US2 — 部分完成时列出没做完的事（P1，FR-003、FR-004、FR-005、FR-014）

- [x] T009 [US2] `SingleRunOutcomeResolver` 读 `session_todos`：只取 `pending` / `in_progress`；`relatedTaskIds`
  用终端快照内的 `todo:<n>`；`message` 走 `SensitiveDataSanitizer` + `replaceAll("[\r\n]", "_")` + 截断。
- [x] T010 [US2] `completed` = `outcome == COMPLETED` 且无 `SESSION_TODO_INCOMPLETE`；有未完成待办时正常收尾
  必须 `completed=false`（「声称完成但没做完」）。
- [x] T011 [US2] 有界：最多 50 条未完成原因，超出追加一条「另有 N 条未列出」；`subtasks` 恒为 `NOT_APPLICABLE`
  并在 Javadoc 写明 023 同步语义依据。
- [x] T012 [US2] 测试：一条完成 + 两条未完成的清单在正常完成 / 轮数上限 / 取消三种收尾下的 `completed` 与
  `incompleteReasons`；全完成清单 `completed=true`；>50 条有界；换行与凭据样式内容被净化。

## 4. US3 — 旧格式零破坏 + 显式 v2 输出（P1，FR-008 ~ FR-011、FR-015）

- [x] T013 [US3] `SingleRunOutputFormat` 新增 `JSON_V2("json2")` / `JSONL_V2("jsonl2")`，`cliValue` 改为显式字段；
  新增 `isVersion2()` / `isJson()` 判定，旧三值语义与 `fromCli` 单点解析不变。
- [x] T014 [US3] `SingleRunRequest` 增 `Boolean exitOnPartial`（保留 7 参兼容构造，null = 未指定）。
- [x] T015 [US3] `SingleRunOutput` 增 `SingleRunOutcomeDetail outcome`（第 16 分量），保留 12 / 13 / 14 / 15 参
  兼容构造（`outcome` 缺省 null）。
- [x] T016 [US3] `DefaultSingleRunService`：注入可选 `SessionTodoStore`（保留既有构造器）；`toOutput` 推导 outcome；
  按 `exitOnPartial` 覆盖 `PARTIAL` 退出码；`enrich` 只对 v2 在唯一 `RUN_TERMINAL` payload 追加 `outcome`；
  合成终态同理。
- [x] T017 [US3] `AgentConfiguration.singleRunService` 注入 `ObjectProvider<SessionTodoStore>`。
- [x] T018 [US3] `SingleRunOutputWriter`：`JSON_V2` 在旧 13 字段后追加 `outcome` 原样；旧 `JSON` / `TEXT` / `JSONL`
  分支零改动。
- [x] T019 [US3] 测试：旧 `json` 13 字段逐字节快照不变（含键顺序）；v2 = 旧 13 字段同值同序 + 第 14 字段；
  v2 JSONL 唯一 `RUN_TERMINAL` 且 payload 有 `outcome`、旧 JSONL payload 无该键；`text` 字节不变。

## 5. US4 — 退出码默认不打扰（P2，FR-012、FR-013）

- [x] T020 [US4] `RunCommand` 新增 `--exit-on-partial`；阶段 A：与 `text` / `json` / `jsonl` 同用时
  `INVALID_ARGUMENT`（退出码 2），零运行。
- [x] T021 [US4] `RunCommand` 的 `--output` 描述与阶段 A 错误文案更新为 `text | json | jsonl | json2 | jsonl2`。
- [x] T022 [US4] 测试：退出码矩阵（0 / 1 / 2 / 124 / 130 / PARTIAL 默认 0 / PARTIAL + 开关 3）；
  断言 `INPUT_ERROR=2` 永不被 `PARTIAL` 占用；`--exit-on-partial` + 旧格式被拒。

## 6. 验收与文档

- [x] T023 `mvn spotless:apply` + `mvn -q -B verify -Dowasp.skip=true` 全绿；SpotBugs / PMD 按既有先例处理
  （`EI_EXPOSE_REP2` 协作者、`Default*` 前缀 PMD 误报）。
- [x] T024 写 `acceptance-report.md`（结论、用例数、命令与结果、与任务书前提的差异——
  尤其是「子任务仍在排队」按 `NOT_APPLICABLE` 处理）。
- [x] T025 更新 spec 的 `Status: Draft → Implemented`。
  `docs/reports/SableOS-阶段一待办与-PRD-核查.md` §6.14 的勾选与 `AGENTS.md` §10-B 索引行**交回协调者统一更新**
  （§6.14 同时被 055 引用，并行分支各自改会冲突；与 055 同一先例）。
