# 验收报告 — 受控子 Agent 委派（023-controlled-agent-delegation）

**验收日期**：2026-12-05
**分支**：`023-controlled-agent-delegation`
**命令**：`mvn -B clean verify -Dowasp.skip=true`（本地跳过 OWASP；CI 独立 job 为权威门禁）
**结果**：10 个模块全部 SUCCESS，978 项测试全绿（023 前 927 项，本项新增 51 项）
**环境**：JDK 21（`ms-21.0.12.1`）、Maven 3.9.9、macOS；SQLite 默认档（真 Flyway V12 迁移）

## H0 开工与依赖

| 项 | 结论 |
| --- | --- |
| 前置 017 / 018 / 021 / 022 | 均已验收并在本项回归（会话拼接、运行终态、工具授权、等待与答复归属） |
| 迁移号 | **V12**（`db/migration/{sqlite,postgresql}/V12__work_orders.sql` 双轨），未改动 V1–V11 |
| 交付范围 | v1 基线：同一业务 Agent 的**只读同步委派**，`depth = 1` |
| 条件门禁 | `cross-agent-enabled=false` / `async-enabled=false` / `parallel-write-enabled=false`（默认关闭，见下；并行写入门禁于 2026-12-08 修正为真门禁） |

## H1 设计保真

对照 `plan.md` / `data-model.md` / `contracts/` 逐项核对：

| 交付入口 | 实际落点 |
| --- | --- |
| core 委派包（零反向依赖） | `com.sableos.core.delegation`（17 个类型），`ArchitectureTest` 全绿 |
| Profile 扩展 | `Profile.DelegationConfig` / `DelegationTargetRule`，保留 10 / 11 参构造重载（既有 Agent 零改动） |
| frontmatter 解析 | `AgentLoader.parseDelegation`（缺失 → `DISABLED`） |
| 子会话标识单点 | `SessionManager.childSessionId(...)` → 唯一调 4 参 `sessionId(..., "wo-" + workOrderId)` |
| 父子锁池隔离 | `AgentService.childSessionLocks[64]`（`RunContext.parentRunId() != null` 时启用） |
| 预算共享 | `RunCoordinator.pauseForChild` / `resumeFromChild(childActiveMs)` / `remainingActiveBudgetMs` |
| 持久化 | `WorkOrderEntity`（`Persistable<String>`）+ `WorkOrderRepository`（CAS `@Modifying`）+ `JpaWorkOrderStore` |
| 内置工具 | `DelegationTools`（`delegate_task` / `query_work_order`），`ToolSandboxWiringTest.EXEMPTIONS` 精确两条 |
| Web 门面 | `WorkOrderApiController` 4 端点 + 4 DTO，固定 5 字段 `ApiResponse`，复用 018 鉴权 |
| 装配 | `DelegationProperties`（`sableos.delegation.*`）+ `DelegationConfiguration` + `ToolConfiguration`（`@Lazy` 破环） |

## H2 跨功能回归

017 粘性会话 / 018 子 run 终态 / 021 工具授权 / 022 等待与答复归属相关用例随 `mvn -B clean verify` 全量重跑，**无回归**：
`SessionManagerTest`、`RunCoordinatorWaitingTest`、`ToolAuthorizationServiceTest`、`ToolAttributesClassificationTest`、
`DefaultInteractionServiceTest`、`DispatchingReconciliationTest` 等均通过。

## H3 依赖核实

无新增第三方依赖。Spring AI 仅用 `@Tool` schema 生成，`internalToolExecutionEnabled(false)` 不变（子运行沿用同一 `ReActLoop`）。

## H4 全局不变量

| 不变量 | 核验 |
| --- | --- |
| 独立子会话与父子审计可对账 | 子 `run_id` / 子 `session_id` 各自 UNIQUE；`TC-023-01` 断言审计 `llmCalls` 全部归属子 `runId` |
| 委派权与直调权隔离 | `DelegationGrant.effectiveTools()` 只进子 `ToolGrant.directTools`，父 `delegatableTools` 永不并入直调 |
| 父子预算不叠加放大 | `RunCoordinatorChildBudgetTest`：父 5s + 子 25s = 30s 剩余，30s 后才 TIMED_OUT |
| 等人期不计时、恢复不重置 | `TC-023-04` 推进 90s 不触发超时；`RunCoordinatorChildBudgetTest` 断言恢复后剩余预算按已消耗递减 |
| 跨线程显式传播 | 子虚拟线程经 `RuntimeContextSnapshot.openInCurrentThread()`；无第二个 `TaskDecorator`、无 `InheritableThreadLocal` |
| 锁内零阻塞 IO | `DelegationQuotaManager` 只用 `Semaphore` + `ReentrantLock`，等待在锁外 |
| 会话标识单点 | `childSessionId` 唯一调 `sessionId`；`JpaSessionManagerChildSessionTest` 断言后缀 `:wo-wo_abc` |
| 日志净化 | 全部外部可控字符串经 `replaceAll("[\r\n]", "_")`（SpotBugs `CRLF_INJECTION_LOGS` 零告警） |
| ID 生成 | `WorkOrderIds` / `RunIds` 均用 `ThreadLocalRandom`，无 `UUID.randomUUID()` |

## H5 实现质量

- `mvn -B clean verify` 全绿：Spotless / Checkstyle / 阿里 P3C / SpotBugs（含 Find Security Bugs）全部通过。
- 本项不引入需 key 的 integration 用例；全部 51 项新增用例随默认构建运行。

### 条件门禁启用状态

| 门禁 | 默认 | 触发条件 | 本次适用结果 |
| --- | --- | --- | --- |
| `cross-agent-enabled` | `false` | 父 Agent `AGENT.md` 显式登记 `allowed_targets` 且显式开启 | 未启用。`TC-023-02` 断言未开启时跨 Agent 委派被拒（零子会话 / 零子运行）；门禁开启但目标未获授权仍被拒 |
| `async-enabled` | `false` | 开启后单张工单仍须显式给正数 `asyncBudgetMs` | 未启用。`DelegationPolicyTest` 断言未开启即拒、开启后无预算即拒 |
| `parallel-write-enabled` | `false` | 硬前置 025 `TaskWorkspace` **已装配**；开启后写工单必须能拿到任务工作区 | 未启用。**2026-12-08 修正**：该开关此前只有定义、没有读取分支（死配置），现已成为真门禁——关闭时有效工具集硬过滤为 `readOnly && sideEffectClass == READ_ONLY` 且不分配工作区；开启时 `WRITE` 类工具可进入交集，每张含写工具的工单分配 / 复用 025 `TaskWorkspace` 并把 `workspaceId` 写进 `DelegationGrant` 与 `WorkOrder`，子线程经 `RuntimeContextSnapshot` 安装；含写工具却拿不到工作区时以 `WRITE_REQUIRES_TASK_WORKSPACE` 拒绝（fail-closed，零子会话）。`EXTERNAL_NOTIFY` / `UNKNOWN` 在任何状态下都剔除。用例见 `DelegationPolicyTest#writeGate*` |

## H6 验收与留证

| 用例 | 测试类 / 方法 | 结果 |
| --- | --- | --- |
| **TC-023-01** 两张只读工单及重放 | `DefaultDelegationServiceTest#tc023_01_twoWorkOrdersAndReplay`（仅 2 个子会话 / 2 次子运行、重放 `deduplicated=true`、父会话历史未被污染、审计按子 `runId` 零串账）；`DefaultDelegationServiceTest#idempotencyKeyWithDifferentParametersRejected`（同键异参 → 409 级冲突，零额外执行） | 通过 |
| **TC-023-02** 授权交集与跨 Agent | `DefaultDelegationServiceTest#tc023_02_grantIntersectionAndCrossAgentGate`（请求含 `write_file` 时生效集仅 `grep`/`read_file`；跨 Agent 门禁关闭即拒）；`DefaultDelegationServiceTest#tc023_02_unauthorizedTargetRejectedWhenGateOpen`；`DefaultDelegationServiceTest#tc023_02_crossAgentSuccessPath`（2026-12-08 补：门禁全开后的成功委派，子会话 / 子运行各 1、`grantedTools` 为交集、任务数据按 `allowedDataFields` 过滤、审计按子 `runId` 归档）；`DelegationPolicyTest#resolveGrantIntersection` / `#askUserOnlyWhenInteractive` / `#emptyIntersectionRejected` / `#taskDataFilteredByAllowedFields` | 通过 |
| 并行写入门禁（2026-12-08 补） | `DefaultDelegationServiceTest#writeGateOffKeepsReadOnlyFilterAndNoWorkspace` / `#writeGateOnWithoutWorkspaceServiceRejected` / `#writeGateOnAllocatesAndBindsWorkspace` / `#writeGateOnAllocatesWorkspaceEvenForReadOnlyWorkOrder`；`DelegationPolicyTest#writeGateOffKeepsReadOnlyFilterEvenWithWorkspace` / `#writeGateOnWithoutWorkspaceRejected` / `#writeGateOnWithWorkspaceAllowsWrite` / `#writeGateOnReadOnlyRequestNeedsNoWorkspace` | 通过 |
| **TC-023-03** 配额、预算与取消 | `DefaultDelegationServiceTest#tc023_03_quotaExceededRejectsWithoutExtraExecution`；`DefaultDelegationServiceTest#tc023_03_parentCancelCascadesToChild`（父取消 → 子 CANCELLED、工单单终态、取消后新派发被拒）；`DefaultDelegationServiceTest#tc023_03_parentCancelWhileChildWaiting`（子正处于 022 等待时父被取消 → 工单立即 CANCELLED，不挂到交互到期变 TIMED_OUT）；`DefaultDelegationServiceTest#tc023_03_depthLimitBlocksNestedDelegation`；`DelegationQuotaManagerTest#concurrencySlotRejectsWhenFull` / `#slotsRecycledAfterRelease` / `#workOrderQuotaUsesSmallerLimit`；`RunCoordinatorChildBudgetTest#childPauseSharesBudgetWithoutDoubleCounting` / `#pauseAndResumeAreIdempotent` | 通过 |
| **TC-023-04** 父会话答复子运行 | `DefaultDelegationServiceTest#tc023_04_interactiveChildQuestionRoutedToParent`（子 WAITING_INPUT → 工单与父运行同步 WAITING_INPUT；推进 90s 不超时；决定只落子 `runId` 一次；恢复后工单 COMPLETED）；`DefaultDelegationServiceTest#tc023_04_unattendedChildFailsFastWithoutWaiting`（快速失败、零等待行）；`RunCoordinatorChildBudgetTest#waitingWhileChildPausedKeepsBudgetPaused` | 通过 |
| 持久化与单终态 | `JpaWorkOrderStoreTest`（幂等落单、状态迁移 CAS、终态不可覆盖、按父运行列出与计数、非终态入参拒绝） | 通过 |
| 子会话 | `JpaSessionManagerChildSessionTest`（标识单点、继承属主与可见性、幂等、受保护会话必须带属主） | 通过 |
| 内置工具边界 | `DelegationToolsTest`（无运行上下文拒绝、子运行再委派拒绝、空 prompt 拒绝、只含引用 / 状态 / 摘要的 JSON、委派异常原样上抛、只读查询） | 通过 |
| frontmatter 解析 | `AgentLoaderDelegationTest`（缺失 → DISABLED、完整派生、`max_work_orders` 非正拒绝、`delegate_task` 禁入可委派池、目标重复 / 缺 target 拒绝） | 通过 |
| Web 契约 | `WorkOrderApiControllerTest`（4 端点、固定 5 字段信封、404 / 409 / 429、取消幂等 `alreadyTerminal`） | 通过 |
| 沙箱豁免登记 | `ToolSandboxWiringTest`（精确两条豁免 + 方法数下限 15） | 通过 |

### 新增测试数

| 模块 | 测试数 |
| --- | --- |
| sableos-core | 323 |
| sableos-provider | 43 |
| sableos-tool | 234 |
| sableos-storage | 100 |
| sableos-memory | 44 |
| sableos-channel-cli | 17 |
| sableos-web | 146 |
| sableos-cli | 14 |
| sableos-boot | 57 |
| **合计** | **978** |

## 已知边界（v1 有意取舍）

- **重启期间的父运行等待**：同步委派中父线程阻塞等待子运行；父进入 WAITING_INPUT 时写入的 `suspended_state_json` 是委派来源标记（`origin=CHILD_WORK_ORDER`）而非可恢复的 `SuspendedRunState`。022 的启动对账只对 `suspended_state_json` 为空的等待运行做收敛，因此**进程重启后该父运行会停在 WAITING_INPUT**，不会自动恢复，须由运维按子运行真实终态处置。属单实例 v1 的有意取舍（v1 未做委派态的跨重启恢复）。
- **同步委派父线程阻塞**：父线程在 `delegate_task` 内阻塞等待子运行，期间持有父会话条纹锁（但**不**持有子会话锁池的锁）。同一父会话的并发运行按既有串行化规则排队。
- **`idempotencyKey` 缺省**：由请求指纹派生（`auto-<sha256>`），同父运行内参数完全相同的两次派发视为重放。

## 评审整改（PR #35 独立评审）

评审发现 2 条阻断 + 6 条重要问题，全部已修并补自动化回归：

| 级别 | 问题 | 修法 | 回归证据 |
| --- | --- | --- | --- |
| 阻断 | `RunCoordinator.resumeFromWaiting` 在子暂停分支把内存中的 `Instant.MAX` 落库到 `runs.deadline_at`（真实 JPA 档会抛异常或写入垃圾值） | 落库改用按剩余预算算出的真实截止时间，内存仍保持暂停 | `RunCoordinatorChildBudgetTest#waitingWhileChildPausedKeepsBudgetPaused` 断言落库 `deadlineAt` 非 `Instant.MAX` 且等于 `now + 剩余预算` |
| 阻断 | 父取消级联只传播子令牌；子运行处于 022 WAITING_INPUT 时工单会挂到交互到期被误收成 `TIMED_OUT` | `registerCascade` 回调内显式收口子运行 + 关闭子运行 PENDING 交互 + 工单 `transitionToTerminal(CANCELLED)` | 新增 `DefaultDelegationServiceTest#tc023_03_parentCancelWhileChildWaiting` |
| 重要 | `execute` 中建子会话 / 受理子运行抛异常时工单永久停在 `CREATED` 并占用配额 | 该阶段包 try/catch，一律收敛为 `FAILED` 后重抛 | 代码路径（异常分支） |
| 重要 | 鉴权 fail-open：子 / 父运行记录都不存在时静默放行 | `authorizeOnOrder` 改为 fail-closed，拿不到运行记录即 `WorkOrderNotFoundException`（404） | 代码路径 |
| 重要 | 配额按含终态行计数，一次槽位争用永久吃掉名额 | 端口新增 `countActiveByParentRunId`，配额只计非终态工单 | `DelegationQuotaManagerTest`、`tc023_03_quotaExceededRejectsWithoutExtraExecution`（新增「终态工单不占名额」样本） |
| 重要 | `awaitChild` 的「子线程已退出但记录未终态」分支无上限，父线程永久持锁 | 加 `MAX_EXITED_ROUNDS` 上限，超限主动取消子运行促收敛 | 代码路径 |
| 重要 | 请求指纹只取 `taskData` 的键集合、不含标题，同键异参会被误判为重放 | 指纹覆盖标题 + `taskData` 键值（`TreeMap` 规范化） | `idempotencyKeyWithDifferentParametersRejected` |
| 重要 | `markWaitingInput` / 取消路径把 `active_duration_ms` 覆盖成 0 | 等待写回 `ChildLink.activeMs`；取消保留工单已累计耗时与 token | `tc023_04_interactiveChildQuestionRoutedToParent` |
| 建议 | `WorkOrderStore` 端口 javadoc 声称指纹不同会抛冲突（实现由调用方裁决）；`finish` 在终态 CAS 输给取消时仍回传子答复 | javadoc 改为与实现一致；`finish` 只在工单真实终态为 `COMPLETED` 时回传子答复 | `tc023_03_parentCancelWhileChildWaiting`（摘要为空） |
