# Tasks — 运行收尾原因与工具调用诊断（035-run-outcome-tool-diagnostics）

**Status**: 待实现

> 按 [spec.md](./spec.md) 的 FR-001 ~ FR-013 拆分。三个用户故事之间**只有 US2 依赖 US1 的终态语义**，
> 其余可并行；US3 涉及新的停止条件与 `Profile` 字段，风险最高，排在最后。

## 1. 开工与依赖（H0）

- [ ] T001 核对前置：018 的 `terminalReason` 字段与 `RUN_TERMINAL` 事件、019 的 `RunAuditReader`、020 的 `attempt_index`、021 的 `ToolExecutionMode`、022 的 `paramsHash` 口径；确认**无新增 Flyway 迁移**（`runs.terminal_reason` 已存在）。
- [ ] T002 确认 `ToolExecutor` 里 `ToolExecutionMode.REAL` 的确切写入分支（含 `tool == null` 的「工具不存在」分支也写 `REAL`），据此确定 `toolExecutedCount` 的判定方式。

## 2. US1 — 区分运行是怎么结束的（P1，FR-001 ~ FR-004）

- [ ] T003 [US1] `ReActOutcome.Finished` 增加结构化停止原因（`RunStopReason`：`NATURAL` / `MAX_ITERATIONS`），两处构造点分别传值；保留只带 `reply` 的兼容构造器，避免破坏既有调用方。
- [ ] T004 [US1] `RunCoordinator.complete()` 接受停止原因并写入 `terminalReason`；取值为 `COMPLETED`（自然）与 `MAX_ITERATIONS`（轮数上限）。取消 / 超时 / 失败路径**不得改动**。
- [ ] T005 [US1] CLI（`chat` 与 `sableos run`）与管理台运行结果处展示该原因；前端 `RunStatusView` 类型已含 `terminalReason`，只补展示逻辑与文案。
- [ ] T006 [US1] 测试：正常答完、达到轮数上限、取消、超时四种路径各一条，断言 `terminalReason` 取值与 `RUN_TERMINAL` 唯一性。

## 3. US2 — 按 runId 看运行摘要（P2，FR-005 ~ FR-008）

- [ ] T007 [US2] core 新增 `RunSummary` 值对象（`runId` / `llmCallCount` / `attemptCount` / `retryCount` / `toolExecutedCount` / `toolDeniedCount`）与聚合口。
- [ ] T008 [US2] 实现聚合：从 `llm_calls` 与 `tool_invocations` 按 `runId` 汇总；`attemptCount` 取 `attempt_index` 最大值或按行计数（二者取一并在 Javadoc 写明），`retryCount = attemptCount - 1`（下限 0）；`toolExecutedCount` 必须排除「工具不存在 / 参数校验失败 / 授权拒绝 / Hook 拒绝」。
- [ ] T009 [US2] 运行终态后暴露摘要（core 端口 + web 端点或并入既有 run 查询；CLI 与管理台消费）。
- [ ] T010 [US2] 测试：构造一次含模型重试 + 工具执行 + 授权拒绝的运行，逐项核对五个计数；补一条「工具不存在不计入」的用例。

## 4. US3 — 连续重复失败的只读工具提前收尾（P3，FR-009 ~ FR-013）

- [ ] T011 [US3] core 新增运行内重复失败状态（按 `toolName` + 参数指纹 + 失败类别计连续次数），参数指纹复用 022 的 `paramsHash` 口径。
- [ ] T012 [US3] `ReActLoop` 在工具结果回填后判定阈值；达到即停止并产生可识别的终态原因，携带工具调用 ID 与**脱敏后**的失败摘要。
- [ ] T013 [US3] `Profile` 增加第 14 个组件（重复失败配置：`enabled` 默认 false + 阈值），保留既有构造器重载；`AgentLoader` 解析 `AGENT.md` 对应字段。
- [ ] T014 [US3] 测试：重复失败 `grep` 触发停止；更换条件 / 工具成功 / 并发运行独立计数各自一条。

## 5. 装配、文档与验收

- [ ] T015 装配与配置：`application.yaml` 与 `AGENT.md` 示例补默认关闭的配置项；`AGENTS.md` §10 补索引与硬约定。
- [ ] T016 验收：四种收尾可区分；摘要与明细一致；重复失败停止生效且可关闭；全量 `mvn -B clean verify` 全绿，无新增依赖。
- [ ] T017 更新 `docs/reports/SableOS-阶段一待办与-PRD-核查.md` §6.6 的勾选与落点，并在 `spec.md` 状态改为 Implemented。
