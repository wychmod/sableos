# 验收报告：021 工具按需发现、授权与只读并行

**路线图**：04 · 021 工具按需发现、授权与只读并行  
**规格**：`specs/021-tool-discovery-concurrency/`  
**分支**：`021-tool-discovery-concurrency`（stacked on `020-provider-message-capabilities`，`d586a02`）  
**日期**：2026-12-03  
**环境**：OpenJDK 21.0.3（Java HotSpot 21.0.3+7-LTS-152），Apache Maven 3.9.8，Windows 10 Pro  
**提交**：见本文件末尾「提交」一节。

## H0 开工与依赖

018 运行事件（`ddec2cc`）与 019 上下文预算（`cf30717`）已在 main；020 消息与能力在本分支栈底（PR #29）。本项**不新增 Flyway 迁移**，完全复用 V8 的 `tool_invocations.run_id / tool_call_id / execution_mode` 三列。

交付范围：

- **US1（P1）**：`ToolGrant` 三权分离、`ToolAuthorizationService` 固定判定顺序、`ToolExecutor` 执行前授权、`execution_mode=DENIED` 审计。
- **US2（P2）**：`tool_discovery` frontmatter、`discover_tools` 内置工具、`SessionToolDiscoveryState` 会话隔离、`PromptBuilder` 可见集过滤。
- **US3（P3）**：`ToolExecutionAttributes` 全量分类、`ToolBatchPlan` 批次切分、`ParallelToolDispatcher` 有界虚拟线程 + 写屏障 + 原序回填 + 取消门禁。

## H1 设计保真

对照 `spec.md`、`plan.md`、`research.md`、`data-model.md`、`contracts/`、`quickstart.md`。已知偏差（均为计划描述与实现语义对齐）：

- **`ToolInvocationAuditor` 十参契约**：计划写新增独立 10 参方法；实现按 020 既定形态**同时**保留 `record(ToolInvocationAuditEntry)` 与新增 10 参默认方法，`JpaToolInvocationAuditor` 两者都覆写。`ToolExecutor` 统一走 `ToolInvocationAuditEntry`，无运行上下文时 `run_id=null`、`execution_mode` 仍落库。
- **`ToolAuthorizationService` 实现命名**：计划写 `DefaultToolAuthorizationService`；P3C `ServiceOrDaoClassShouldEndWithImplRule` 要求 `Impl` 结尾，实际类为 `ToolAuthorizationServiceImpl`。
- **`ExecutionGate`**：接口与 `gateFor(RunContext, Clock)` 静态工厂落在 `ParallelToolDispatcher`（计划同），但 `onCancel` 默认方法未保留——取消唤醒由 `Semaphore.tryAcquire(25ms)` 轮询 + `gate.isHalted()` 实现，行为等价且无回调泄漏面。
- **`ToolGrant.effectiveFor(Profile)`**：`RunContext` 持有 `AtomicReference<ToolGrant>`，未显式设置时按 Profile 派生（`ToolGrant.fromProfile`），保证 021 之前的调用路径零改动。
- **E2E 剧本拆分**：计划列了单个 `ToolDiscoveryConcurrencyE2ETest` 承载四条 TC；实际按 TC 拆为多类（授权单测 + 授权 E2E + 发现单测 + 并行单测 + ReAct 接线单测），断言覆盖不变、定位更细。见 H6。

## H2 跨功能回归

`mvn -B -o clean verify` 全绿（默认排除 `@Tag("integration")`，本地跳过 OWASP）。模块实跑数（最终以本次 verify 报告为准）：

| 模块 | Tests run |
| --- | --- |
| sableos-core | 261（+16：授权 11 / 并行 3 / frontmatter 4，另含既有用例改断言） |
| sableos-provider | 40 |
| sableos-tool | 226（+9：分类 4 / 发现 5，含既有沙箱回归） |
| sableos-storage | 85（+2：十参审计） |
| sableos-memory | 44（+2：属性契约） |
| sableos-channel-cli | 2 |
| sableos-web | 128 |
| sableos-cli | 10 |
| sableos-boot | 56（+3：并行接线 / 授权 E2E / ReactAssembly 授权补齐） |

合计 852。

重点回归：

- **018 取消/事件**：`ReActLoopTest`、`RunCoordinatorTest`、`RunEventsIT`（手动）全绿；取消时不再发起下一轮模型由 `ParallelDispatcherWiringTest#cancellationStopsRemainingCallsAndNextTurn` 直证。
- **019 预算**：`PromptBuilderBudgetTest`、`ContextBudgetIntegrationTest`（手动）全绿；可见工具过滤只在注入授权服务时生效，未启用发现时仍走 `toolCatalog.toolsFor`。
- **020 工具往返**：`PromptBuilderStructuredMessageTest`、`StructuredToolRoundTripTest` 全绿；`ReActLoop` 回填 `toolCallId` 由 `ParallelDispatcherWiringTest` 再加一道。
- **既有沙箱**：`WhitelistSandboxTest`（33）、`SandboxViolationAuditTest` 全绿；`ToolSandboxWiringTest` 豁免表新增 `discover_tools` 并通过反向存在性校验。

## H3 依赖核实

没有新增第三方依赖。并行调度只用 JDK 21 虚拟线程（`Executors.newVirtualThreadPerTaskExecutor()`）与 `Semaphore`；`@ToolAttributes` 是 core 自有的运行时注解；审计复用 018 V8 列。无新增 Flyway 迁移，`data-model.md` §3 的列口径与 `V8__runs_and_audit_run_id.sql` 一致（`ToolInvocationAuthorizationAuditTest` 实跑验证）。

## H4 全局不变量

- core 不依赖其他 `com.sableos.*` 模块；全部新契约落 `com.sableos.core.tool` / `com.sableos.core.profile`，`ArchitectureTest` 通过。
- **执行权唯一**：`ToolExecutor` 仍是调用 `SableTool#execute` 的唯一出口；`ParallelToolDispatcher` 只编排调用时机，不执行工具（`ParallelToolDispatcherTest` 用 mock 执行器与计数证实）。
- **授权先于执行**：能力/授权拒绝发生在参数解析与 `execute()` 之前；`ToolAuthorizationEndToEndTest` 证明未声明工具 `execute()` 零调用且审计 `execution_mode=DENIED`。
- **沙箱不放松**：`discover_tools` 无涉外目标，按纪律登记 `ToolSandboxWiringTest.EXEMPTIONS`；其余内置工具首行 `enforce` 不变。
- **上下文显式传播**：`ParallelToolDispatcher` 在派发前 `RuntimeContextSnapshot.capture()`，每个工作线程 `openInCurrentThread()`；无 `InheritableThreadLocal`，无第二个 `TaskDecorator`。
- **锁纪律**：`Semaphore.tryAcquire` / `Future.get` 均在主线程、无 `synchronized`；`SessionToolDiscoveryState` 全 `ConcurrentHashMap`。
- **发现不赋权**：`SessionToolDiscoveryState` 只影响可见集；执行期仍实时求交，已发现后被撤权的工具下一轮消失且执行被拒（`ToolAuthorizationServiceTest#discoveredButRevokedDisappears`）。
- **审计 fail-closed**：`JpaToolInvocationAuditor` 写库异常仍抛 `IllegalStateException`；`trace_id` 从当前线程读取，并行工作线程经快照传播后一致。

## H5 实现质量

`mvn -B -o clean verify`：BUILD SUCCESS（提交前最终一次实跑）。Spotless、P3C PMD、Checkstyle、SpotBugs + FindSecBugs 通过；OWASP 本地跳过，以 CI 为准。

本轮门禁修复记录：

| 关卡 | 问题 | 处理 |
| --- | --- | --- |
| PMD | `AgentLoader` 的 `"enabled"` / `"deferred_tools"` 魔法值 | 提为类常量 |
| PMD | `ToolAuthorizationServiceImpl` 原名不满足 `ServiceOrDaoClassShouldEndWithImplRule` | 改名 `ToolAuthorizationServiceImpl` |
| PMD | `ToolBatchPlan` 魔法数 `2` | `MIN_PARALLEL_BATCH_SIZE` |
| PMD | `ToolExecutionAttributes` 复杂条件 | 拆 `isReadOnlyClass` 并拆开两条不变量 |
| Spring 装配 | `ToolRegistry` → `ToolAuthorizationService` → `ToolRegistry` 构造环 | 授权 bean 的 `ToolCatalog` 参数加 `@Lazy` |
| AssertJ | `EffectiveToolScope` 用 `Set.copyOf` 导致工具顺序抖动（`discover_tools` 排在 `common_read` 前） | 改 `LinkedHashSet` 保序不可变副本 |
| 测试 | `ToolExecutorTest` 四例仍断言旧七参 `record` | 改为捕获 `ToolInvocationAuditEntry` 并断言 `executionMode` / `toolCallId` |

## H6 用例证据

| 用例 | 证据 |
| --- | --- |
| TC-021-01 | `ToolAuthorizationServiceTest`（11）：UNKNOWN_TOOL / PROFILE_NOT_DECLARED / RUN_GRANT_DENIED / TOOL_REVOKED / TOOL_UNAVAILABLE / 放行 / RunContext 收窄优先 / 发现不赋权。`ToolAuthorizationEndToEndTest`：真实装配下模型请求未声明 `shell` → 两轮结束、`shell` 零执行、`tool_invocations` 一条 `execution_mode=DENIED` + `PROFILE_NOT_DECLARED` + `tool_call_id=c1`。`ToolInvocationAuthorizationAuditTest`：十参 DENIED 与旧七参兼容。`ReactAssemblyTest#process_registeredToolSuccess_landsSuccessAudit`：授权通过后沙箱白名单放行成功路径仍落 `REAL` 审计。 |
| TC-021-02 | `DiscoveryToolsTest`（5）：名称命中、中文描述命中、未授权 `admin_secret_purge` 零泄露、会话隔离、空查询/非法 limit/缺上下文清晰失败、零命中提示。`ToolAuthorizationServiceTest#visibleToolsDiscovery` / `#visibleToolsLegacyOrder` / `#discoveredButRevokedDisappears`：首轮仅常用 + `discover_tools`，发现后按声明序追加，另一会话不变；未启用发现保持原序且不含 `discover_tools`。`AgentLoaderToolDiscoveryTest`（4）：frontmatter 缺省 / enabled / disabled / 常用优先。 |
| TC-021-03 | `ParallelToolDispatcherTest#parallelReadsOverlapAndSerialBarriersHold`：`CountDownLatch` 两读真实重叠（`maxInFlight=2`），未知与写严格串行且晚于两读，结果按原下标 `[0..4]` 回填。`#planSplitsContiguousReads`：`[r1,r2,w1,r3]` → 并行批 + 串行 + 串行。`ParallelDispatcherWiringTest#dispatcherResultsBackfilledInOriginalOrder`：`ReActLoop` 把 `c-1/c-2` 与结果按原序带 `toolCallId` 写进 Session，然后发起下一轮。`ToolAttributesClassificationTest`（4）：18 个内置工具逐一分类，MCP 默认 UNKNOWN，写工具标并行被构造器拒绝。 |
| TC-021-04 | `ParallelDispatcherTest#cancellationStopsQueuedCalls`：限额 2、3 个只读，前两个停在门闩，取消后第 3 项启动数 0、`skippedCount=1`、在途两项按真实结果落 `REAL`。`ParallelDispatcherWiringTest#cancellationStopsRemainingCallsAndNextTurn`：第一个工具执行中取消令牌，`w_2`/`w_3` 零启动，`providerService.chatStream` 恰好 1 次（不再发起下一轮），Session 只有 1 条工具结果。截止时间路径由 `gateFor(RunContext, Clock)` 的可注入时钟覆盖（`run.deadlineAt` 判定与取消同门禁）。 |

## 条件与后续

- 按需发现严格 opt-in：未声明 `tool_discovery` 的 Profile 行为与 020 完全一致；`discover_tools` 不会出现在其可见列表。
- `SessionToolDiscoveryState` 是**进程内**状态：重启或会话重建后需重新发现，这与 `data-model.md` 的有意取舍一致；`clear(sessionId)` 供会话归档调用，当前尚无调用点（会话归档由后续规格接入）。
- `RunContext.toolGrant` 的收窄入口（`narrowToolGrant`）已就绪，022 审批 / 023 工单 / 029 Hook / 030 试跑可直接使用；本节不抢跑实现。
- MCP 工具默认 `UNKNOWN` 串行；028 远端 MCP 治理接入后再按可信契约声明只读属性。
- 本地没有跑 OWASP；CI 的 dependency-check job 仍是依赖 CVE 门禁。

## 提交

实现、测试、文档与本报告在同一 PR（分支 `021-tool-discovery-concurrency`，stacked on PR #29），提交哈希以 PR 页面为准。
