# 功能规格 — 022 审批复检与目标漂移的自动化留证

**Feature**: `040-approval-recheck-evidence`

**Created**: 2026-12-08

**Status**: Implemented

**Input**: [AGENTS.md §10-A「022 验收留证缺口」](../../AGENTS.md)、[022 验收报告 H6](./../022-web-interaction-approval/acceptance-report.md)。

## 背景与目标

022 的验收报告在 H6 里给两行写了「尚无独立自动化用例」：

- **TC-022-02（审批前目标版本与摘要）**：`ToolExecutor.executeInteractive` 挂起前先解析
  `ResolvedTarget`（`logicalTarget` / `resolvedTarget` / `targetVersion` / `paramsHash` / `paramsSummary`），
  解析不出来就直接拒绝、不挂起。这条路径**没有**断言把「解析出的目标字段真的写进了 `RunSuspendException`」钉住。
- **TC-022-03（批准后复检）**：`ToolExecutor.executeApproved` 的顺序是
  取消 → 021 授权 → 目标版本 / 参数漂移 → 沙箱 → `casMarkDispatching` → 执行。
  现有 `ToolExecutorApprovalTest` 只覆盖「目标解析为空即拒」与「成功后回写 `tool_invocations.id`」，
  **每一道前置拒绝都没有断言**，漂移重审（`repromptOnTargetDrift`）也没有。

TC-022-06（重启对账）已由 `InteractionRestartReconciliationIT` 覆盖，不在本规格内。

本规格是**纯测试补齐**：不改生产代码语义，只把已经写好的分支变成可回归的断言。

## User Scenarios & Testing

### 用户故事 1 — 挂起前解析出的目标必须完好可达（P1）

作为审批人，我看到的「将要执行什么」必须就是运行时解析出的那份目标，而不是一份空壳。

**独立验收** 造一个可解析目标的审批工具，断言挂起异常携带的字段与解析器返回逐项相等。

**验收场景**

1. 给定需审批工具与可解析目标，当执行进入挂起时，`RunSuspendException` 的 `ResolvedTarget`
   的 `logicalTarget` / `resolvedTarget` / `targetVersion` / `paramsHash` / `paramsSummary` 与解析结果逐项相等。（FR-001）
2. 同一情形下，挂起载荷的序列化文本（`payloadJson`）可反序列化回等价目标，供前端展示。（FR-002）
3. 解析器返回空时保持现语义：不挂起、直接失败并落审计（既有用例已覆盖，本规格只做回归）。（FR-003）

### 用户故事 2 — 批准后的每一道复检都能拒绝（P2）

作为安全负责人，我希望「批准之后环境变了」的每一种情形都能被拦下，且工具 `execute()` 零调用。

**独立验收** 针对每个前置条件各造一条「批准时成立、执行前不成立」的用例，断言拒绝原因与零执行。

**验收场景**

1. 取消后批准不执行（`[DENIED:CANCELLED]` / `[DENIED:TIMED_OUT]`）。（FR-004）
2. 授权被撤后批准不执行，交互行收 `AUTHORIZATION_REVOKED`。（FR-005）
3. 目标版本漂移、参数哈希漂移、解析目标变化三种情形各自拒绝；`repromptOnTargetDrift=true` 时重新挂起而非失败。（FR-006）
4. 沙箱预检拒绝时零执行，交互行收 `SANDBOX_DENIED`。（FR-007）
5. 任何拒绝路径都必须留下一条失败审计，且 `tool.execute()` 调用次数为 0。（FR-008）

## Requirements

### 功能需求

- **FR-001** 断言挂起时目标五个字段与解析结果逐项相等。
- **FR-002** 断言挂起载荷可往返序列化。
- **FR-003** 解析为空不挂起、零执行的既有语义有回归断言（不得因新增用例而削弱）。
- **FR-004** 取消（含超时取消）在批准后执行前被拦，零执行。
- **FR-005** 授权撤销在批准后执行前被拦，交互行收 `AUTHORIZATION_REVOKED`。
- **FR-006** 目标版本 / 参数哈希 / 解析目标三类漂移均被拦；`repromptOnTargetDrift` 开启时转为重新挂起。
- **FR-007** 沙箱预检失败被拦，交互行收 `SANDBOX_DENIED`。
- **FR-008** 上述每个拒绝路径：`tool.execute()` 零调用 + 至少一条失败审计。
- **FR-009** 不改生产代码语义；如发现分支与规格不符，**只报告不改**（由协调者定夺）。

## Success Criteria

- **SC-001** TC-022-02 有独立自动化用例，断言到字段级。
- **SC-002** TC-022-03 的取消 / 授权 / 漂移 / 沙箱四类复检各有拒绝断言，且都证明零执行。
- **SC-003** 既有 022 用例（`DefaultInteractionServiceTest`、`DispatchingReconciliationTest`、
  `ToolExecutorApprovalTest` 原两条、`RunCoordinatorWaitingTest`）全部保持通过，断言强度不削弱。
- **SC-004** 全量 `mvn -B clean verify` 全绿，无新增依赖。

## Assumptions

- 复用 `ToolExecutorApprovalTest` 的测试骨架（Mockito + 手写 `InteractionStore` 桩 + `RunContext` 夹具），
  不引入新的测试基础设施。
- 用例放在 `sableos-core`（`ToolExecutor` 同模块），随默认构建执行、**不打 `@Tag("integration")`**
  ——否则默认构建会排除它，回归永远不跑（022 的 `InteractionRestartReconciliationIT` 就吃过这个亏）。
- 断言用 AssertJ，风格与既有 core 测试一致。

## 范围之外

- 不补 TC-022-06（已有 `InteractionRestartReconciliationIT`）。
- 不改 `InteractionPolicy` 默认审批名单。
- 不做 Web 端点级端到端审批流（那属 022 的 quickstart 人工验收）。
