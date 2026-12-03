# Quickstart：021 工具按需发现、授权与只读并行

> 目标：在隔离工作区与受控测试替身下，用确定性自动化测试逐条验证 `TC-021-01` 至 `TC-021-04` 及全部跨功能/架构回归，全程零外部 API key、零 `Thread.sleep` 脆弱断言。

## 1. 前置检查

```bash
java -version   # 必须为 JDK 21
mvn -v          # Maven 3.9+
```

确认以下门禁测试在改动前基线为绿：

```bash
mvn -q -B test -pl sableos-tool -Dtest=ToolSandboxWiringTest,WhitelistSandboxTest,SandboxViolationAuditTest
mvn -q -B test -pl sableos-boot -Dtest=ArchitectureTest
```

## 2. 验收用例与确定性验证方案

### TC-021-01 · 执行权限交集与白名单（P1 / 权限）

- **追溯**：`FR-001`、`FR-002`、`SC-001`
- **对应测试类**：
  - `sableos-core/src/test/java/com/sableos/core/tool/ToolAuthorizationServiceTest.java`
  - `sableos-boot/src/test/java/com/sableos/boot/tool/ToolDiscoveryConcurrencyE2ETest.java#tc021_01_authorizationIntersectionAndSandbox`
- **夹具设计**：
  1. 在 `ToolRegistry` 全局注册 4 个带执行计数 `AtomicInteger` 的工具：
     - `t_undeclared`：全局存在，但当前 `Profile.tools` 未声明；
     - `t_ungranted`：Profile 已声明，但本次 `ToolGrant.directTools` 已收窄不包含它（即使把它放入 `delegatableTools` 也不得直调）；
     - `t_revoked`：初始在 Profile 与 Grant 中（且可在会话中已被发现），但在本次调用前被显式 `grant.revoke("t_revoked")` 或 `registry.setAvailable("t_revoked", false)`；
     - `t_sandbox_denied`：Profile 声明、Grant 授权、Registry 可用三者齐全，内部首行调 `WhitelistSandbox.enforce(FILE_WRITE, outsidePath)` 指向白名单外路径，后接计数递增。
  2. Mock 模型在同一次 Run（固定 `runId`、`sessionId`、`traceId`）中依次请求调用上述 4 项（各自带唯一 `toolCallId`: `tc-1`..`tc-4`）。
- **必验断言**：
  - 4 个工具的实际副作用计数**全部等于 0**；
  - `tool_invocations` 表落库 4 条失败审计，均带相同的 `run_id`、`session_id`、`trace_id` 及对应 `tool_call_id`；
  - 前 3 项 `execution_mode == DENIED`，`error_message` 分别明确包含 `PROFILE_NOT_DECLARED`、`RUN_GRANT_DENIED`、`TOOL_REVOKED`（或 `TOOL_UNAVAILABLE`）；
  - 第 4 项通过授权后被 `WhitelistSandbox` 拦下，`error_message` 包含被拒路径且仍通过既有 `SandboxViolationAuditTest` 回归。

### TC-021-02 · 发现只影响当前会话（P1 / 隔离）

- **追溯**：`FR-003`、`FR-004`、`SC-002`
- **对应测试类**：
  - `sableos-core/src/test/java/com/sableos/core/tool/SessionToolDiscoveryStateTest.java`
  - `sableos-tool/src/test/java/com/sableos/tool/builtin/DiscoveryToolsTest.java`
  - `sableos-boot/src/test/java/com/sableos/boot/tool/ToolDiscoveryConcurrencyE2ETest.java#tc021_02_discoverySessionIsolationAndLegacyOrder`
- **夹具设计**：
  1. 全局注册 4 个业务工具：`common_read`（常用）、`billing_query`（延迟获准，描述含「账单查询」）、`crm_lookup`（延迟获准，描述含「客户档案」）、`admin_secret_purge`（全局存在但未授权给该 Profile，描述故意也含「账单」字样用于检验无泄露），外加内置 `discover_tools`。
  2. Profile `discovery-agent` 开启 `tool_discovery.enabled=true`，`tools=[common_read]`，`deferred_tools=[billing_query, crm_lookup]`；构造该 Profile 的两个独立会话 `session-A` 与 `session-B`。
  3. 对照组 Profile `legacy-agent` 未启用发现（`tool_discovery` 缺省），`tools=[crm_lookup, common_read, billing_query]`（刻意固定非字母顺序）。
- **执行与必验断言**：
  1. 捕获 `session-A` 与 `session-B` 首轮 `ProviderRequest.availableTools`：两者均**只含** `[common_read, discover_tools]`，延迟定义数为 **0**；
  2. 在 `session-A` 依次调用 `discover_tools(query="billing")`（按名）和 `discover_tools(query="客户档案")`（按描述）：
     - 返回结果仅含 `billing_query` 与 `crm_lookup`，**绝不包含** `admin_secret_purge`；
     - `session-A` 后续轮次的 `availableTools` 仅新增 `billing_query`、`crm_lookup`（按声明顺序稳定追加，且工具定义计入 019 schema 预算）；
     - `session-B` 后续轮次的 `availableTools` 仍仅为 `[common_read, discover_tools]`，零变化；
  3. 撤销 `billing_query` 权限后，`session-A` 下一轮 `availableTools` 自动移除 `billing_query`，且直接调用被拒；
  4. 对照组 `legacy-agent` 首轮 `availableTools` 严格保持原顺序 `[crm_lookup, common_read, billing_query]`，且不含 `discover_tools`。

### TC-021-03 · 只读真实重叠与写入屏障（P1 / 并发）

- **追溯**：`FR-005`、`FR-006`、`SC-003`
- **对应测试类**：
  - `sableos-core/src/test/java/com/sableos/core/tool/ParallelToolDispatcherTest.java`
  - `sableos-boot/src/test/java/com/sableos/boot/tool/ToolDiscoveryConcurrencyE2ETest.java#tc021_03_parallelReadOnlyOverlapAndWriteBarrier`
- **确定性 `CountDownLatch` 重叠验证设计**：
  1. 配置 `sableos.tool.parallel.max-concurrency=2`。
  2. 单轮模型一次请求 5 个获准工具：`[read_1, read_2, unknown_3, write_4, write_5]`：
     - `read_1`（`READ_ONLY_PARALLEL`）：进入时 `bothReadsStarted.countDown()` → `bothReadsStarted.await(5s)`（**若串行此处必死锁超时，从而 100% 确定性证明两者真实重叠**）→ 再等 `read2Finished.await(5s)` 后才返回（故意让后提交的 `read_2` 先完成）；
     - `read_2`（`READ_ONLY_PARALLEL`）：进入时 `bothReadsStarted.countDown()` → `bothReadsStarted.await(5s)` → 立即完成并 `read2Finished.countDown()`；
     - `unknown_3`（`DEFAULT_UNKNOWN`）：断言进入时 `activeInFlight.get() == 1` 且 `read_1`/`read_2` 均已完成；
     - `write_4`、`write_5`（`WRITE_SERIAL`）：断言进入时 `activeInFlight.get() == 1`，且 `write_5` 开始时间晚于 `write_4` 结束时间；
     - 每个工具内同时记录所在线程的 `TraceContext.traceId()`、`ProfileContext.current().name()`、`ToolExecutionContext.agentName()`、`RunContext.current().runId()`。
- **必验断言**：
  - `maxObservedConcurrency == 2`（真实重叠且不超配置上限 2）；
  - `read_1` 与 `read_2` 均观测到非空且与主运行一致的 `traceId`、`profileName`、`runId`（显式传播验证）；
  - `RunEvent` 序列中 `TOOL_FINISHED(read_2).seq < TOOL_FINISHED(read_1).seq`（事件反映真实完成顺序）；
  - `Session` 回填顺序严格为 `[read_1, read_2, unknown_3, write_4, write_5]`（原请求顺序配对）；
  - `unknown_3`、`write_4`、`write_5` 严格串行无重叠；
  - `tool_invocations` 落库 5 条审计，全部归属同一 `run_id`、`session_id`、`trace_id`，`tool_call_id` 逐条对账无串账。

### TC-021-04 · 运行取消或耗尽（P1 / 状态）

- **追溯**：`FR-005`、`FR-006`、`SC-003`
- **对应测试类**：
  - `sableos-core/src/test/java/com/sableos/core/tool/ParallelToolCancellationTest.java`
  - `sableos-boot/src/test/java/com/sableos/boot/tool/ToolDiscoveryConcurrencyE2ETest.java#tc021_04_cancellationAndBudgetHaltQueuedCalls`
- **确定性双子场景设计**：
  - 配置 `sableos.tool.parallel.max-concurrency=2`，单轮请求 3 个获准只读工具 `[read_1, read_2, read_3]`。
  - `read_1` 与 `read_2` 进入后 `firstTwoStarted.countDown()` 并阻塞在 `releaseFirstTwo.await(5s)`；`read_3` 维护启动计数器 `AtomicInteger read3Starts`。
  - **子场景 A（主动取消）**：主测试线程 `firstTwoStarted.await(5s)` → 触发 `cancellationToken.cancel()` → `releaseFirstTwo.countDown()` → 等待运行收口。
  - **子场景 B（预算/截止时间耗尽）**：使用可推进的 `MutableClock`，`firstTwoStarted.await(5s)` → 将时钟推进越过 `deadlineAt`（或将剩余工具预算置 0）→ `releaseFirstTwo.countDown()` → 等待运行收口。
- **必验断言（两个子场景均满足）**：
  - `read3Starts.get() == 0`（第 3 项零启动，无 `TOOL_STARTED(read_3)`，无 `REAL` 审计行）；
  - `read_1` 与 `read_2` 在 `tool_invocations` 中均按各自真实执行结果落库，且带完整 `run_id`、`tool_call_id`、`trace_id`；
  - 整个运行落唯一终态（子场景 A 为 `CANCELLED`，子场景 B 为 `TIMED_OUT` / 预算耗尽失败），不发起下一轮模型调用。

## 3. 执行命令清单

### 3.1 定向单测与契约测试

```bash
# 1. core 层：授权交集、发现隔离、并行重叠、取消与预算门禁
mvn -q -B test -pl sableos-core -Dtest=ToolAuthorizationServiceTest,SessionToolDiscoveryStateTest,ParallelToolDispatcherTest,ParallelToolCancellationTest

# 2. tool 层：17+1 工具分类契约、discover_tools 单测、沙箱接线红线与既有沙箱回归
mvn -q -B test -pl sableos-tool -Dtest=ToolAttributesClassificationTest,DiscoveryToolsTest,ToolSandboxWiringTest,WhitelistSandboxTest,SandboxViolationAuditTest

# 3. boot 层：架构红线 + TC-021-01..04 端到端装配验收
mvn -q -B test -pl sableos-boot -Dtest=ArchitectureTest,ToolDiscoveryConcurrencyE2ETest
```

### 3.2 跨功能回归与全量门禁（H2 & H5）

```bash
# 格式化（改动 Java 后必跑）
mvn spotless:apply

# 全量构建与四层质量门禁（Spotless + P3C PMD + Checkstyle + SpotBugs + 全模块单测）
mvn -B clean verify
```

> 若存在带 `@Tag("integration")` 的必验集成测试，按 spec H5 另行执行：
> `mvn -B test -DexcludedGroups= -Dgroups=integration -pl sableos-boot -Dtest=ToolDiscoveryConcurrencyE2ETest`
