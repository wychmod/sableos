# Tasks — 022 审批复检与目标漂移的自动化留证（040-approval-recheck-evidence）

**Status**: 全部实现，全量门禁绿

> 纯测试补齐。按 [spec.md](./spec.md) 的 FR-001 ~ FR-009 拆分。
> 两个用户故事可以并行写，但都落在 `sableos-core` 的同一个测试类族里，**串行更省冲突**：US1 → US2。
> 每步跑 `mvn -B -pl sableos-core test -Dtest=ToolExecutorApprovalTest`。

## 1. 开工与依赖（H0）

- [x] T001 核对基线：`ToolExecutor.executeInteractive` 的挂起构造（`RunSuspendException` 四个载荷）、
      `executeApproved` 的六步顺序、`InteractionStore.markExecutionClosed` 的 `reason` 取值、
      `RunSuspendException` 的字段访问器、`TargetVersionResolver` 与 `InteractionSandboxChecker` 的接口签名；
      `ToolExecutorApprovalTest` 现有两条用例与其 `InteractionStore` 桩。确认**无新增迁移**、**无新增依赖**。

## 2. US1 — 挂起时目标完好可达（P1，FR-001 ~ FR-003）

- [x] T002 [US1] 新增用例：可解析目标的审批工具进入挂起，断言 `RunSuspendException` 携带的
      `ResolvedTarget` 五个字段与解析结果**逐项相等**，且 `call.toolCallId` / `toolName` 正确。
- [x] T003 [US1] 断言挂起载荷（`payloadJson`）可反序列化回等价目标。
- [x] T004 [US1] 回归：解析为空时不挂起、直接失败、`tool.execute()` 零调用（原用例保留，不削弱）。

## 3. US2 — 批准后的四类复检（P2，FR-004 ~ FR-008）

- [x] T005 [US2] 取消：`CancellationToken` 已取消 → 拒绝，原因为 `[DENIED:CANCELLED]`；超时取消 → `[DENIED:TIMED_OUT]`。
- [x] T006 [US2] 授权撤销：授权服务返回不允许 → 拒绝，`markExecutionClosed` 收到 `PRE_EXEC` + `AUTHORIZATION_REVOKED`。
- [x] T007 [US2] 漂移三态：`targetVersion` 变、`paramsHash` 变、`resolvedTarget` 变各自拒绝，
      `markExecutionClosed` 收到 `TARGET_DRIFT`；`repromptOnTargetDrift=true` 时改为重新抛 `RunSuspendException`。
- [x] T008 [US2] 沙箱：`InteractionSandboxChecker` 抛异常 → 拒绝，`markExecutionClosed` 收到 `SANDBOX_DENIED`。
- [x] T009 [US2] 统一断言：以上每条拒绝路径 `tool.execute()` 调用次数为 0，且审计器收到一条失败记录。

## 4. 收尾

- [x] T010 回归：`DefaultInteractionServiceTest` / `DispatchingReconciliationTest` / `RunCoordinatorWaitingTest`
      与 `ToolExecutorApprovalTest` 原两条全部通过，断言强度不变；用例**不打** `@Tag("integration")`。
- [x] T011 全量 `mvn -B clean verify` 全绿；无新增依赖。
- [x] T012 交回协调者：022 验收报告 H6 与 `AGENTS.md` §10-A 的「022 验收留证缺口」由**协调者统一更新**。
      完成报告请给出：新增用例名（逐个）、各自钉住的分支与 `reason` 常量、以及是否发现生产代码与规格不符
      （若发现，只报告不改）。

## 完成判据

- TC-022-02 / TC-022-03 各有多条独立自动化断言，失败时能指出是哪一道复检回归了；
- 零生产代码改动（除非报告里说明的必要修正，且需协调者批准）；
- 全量门禁绿；不修改 `AGENTS.md`、`docs/reports/`。
