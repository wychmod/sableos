# Implementation Plan: 工具按需发现、授权与只读并行

**Branch**: `021-tool-discovery-concurrency` | **Date**: 2026-12-03 | **Spec**: [spec.md](./spec.md)

**Input**: Feature specification from `/specs/021-tool-discovery-concurrency/spec.md`

## Summary

把工具治理从「仅在发给模型的定义列表阶段按 Profile 过滤、执行期仍裸查全局注册表、同轮工具全串行」升级为三条正交且可组合的运行时能力：

1. **执行期授权交集与失败审计（P1）**：`ToolAuthorizationService` 在每次工具正式执行前，实时求值 `Profile 声明 ∩ RunGrant.directTools ∩ ToolCatalog 可用性`；严格隔离**直接执行权限**（`directTools`）、**可委派权限**（`delegatableTools`，供 023 工单使用、永不扩大当前直调范围）与**发现可见状态**（`SessionToolDiscoveryState`，仅决定提示词可见定义、永不赋予执行权）。任一条件不满足或运行期撤权/工具不可用时，零副作用阻断并以 `execution_mode=DENIED` 落入 `tool_invocations`（复用 018 V8 的 `run_id`、`tool_call_id`、`execution_mode`），明确区分拒绝原因；授权通过后的涉外动作继续受 `WhitelistSandbox` 白名单硬约束。
2. **按需工具发现与会话隔离（P2）**：通过 `AGENT.md` frontmatter 可选的 `tool_discovery` 配置显式启用（默认关闭，既有 Profile 保持原定义顺序与可见性）。启用后，首轮仅发送常用工具与内置 `discover_tools`；模型按名称/描述查询时，仅返回当前运行已获准且可用的延迟工具，并仅写入当前会话的 `SessionToolDiscoveryState`（会话间隔离），后续轮次按授权交集动态并入 `ProviderRequest.availableTools` 且纳入 019 上下文预算。
3. **只读有界并行与写入屏障（P3）**：为 `SableTool` 引入不可变的 `ToolExecutionAttributes`（`readOnly`、`parallelizable`、`SideEffectClass`），默认 `UNKNOWN`（保守串行），并为现有全部 17 个内置工具建立静态分类表。`ParallelToolDispatcher` 在 `ReActLoop` 内将单轮 `response.toolCalls()` 切分为「连续且经确认可并行的只读批次」与「串行屏障调用（写操作 / 外发通知 / 未知类别 / 未授权）」，在虚拟线程 + 有界 `Semaphore(sableos.tool.parallel.max-concurrency)` 下真实并发执行只读批次；每次派发显式传播 `RuntimeContextSnapshot`（禁止 `InheritableThreadLocal`），实时按完成顺序发布 018 `RunEvent`，严格按模型原请求顺序回填 `Session` 结果，并在取消或预算耗尽时阻断所有尚未启动的排队调用。

## Technical Context

**Language/Version**: JDK 21（`maven.compiler.release=21`）。受 PMD 6.55 `targetJdk=17` 限制，避免 Java 18–21 语法（如 record patterns、pattern matching `switch`）；允许 Java 17 的 `record`、`sealed` 与常量标签 `switch`。

**Primary Dependencies**: Spring Boot `3.5.16`（EOL 线，本特性不触发 Boot 4 升级）、Spring AI `1.1.8` / Spring AI Alibaba `1.1.2.4-security-fix`（仅用 Provider 抽象、协议转换与 `@Tool` schema 生成，强制 `internalToolExecutionEnabled(false)`）、Spring Data JPA + Flyway、SnakeYAML（`sableos-core` 既有，解析 `AGENT.md` frontmatter）、MCP SDK `1.1.4`、ArchUnit（`ArchitectureTest`、`ToolSandboxWiringTest`）。**无新增第三方依赖**。

**Storage**: **无新增 Flyway 迁移脚本**。审计完全复用 018（`V8__runs_and_audit_run_id.sql`）已扩展的 `tool_invocations` 表（含 `run_id`、`tool_call_id`、`execution_mode`、`error_message`、`trace_id`、`session_id`）。按需发现状态 `SessionToolDiscoveryState` 属于单会话运行态内存状态，不落表（会话重建或进程重启后需重新按需发现，且不会跨会话泄露或保留已撤销权限）。

**Testing**: JUnit 5 + AssertJ + Mockito + 确定性 `CountDownLatch` / `CyclicBarrier`（验证只读真实重叠、并发限额与取消门禁，零 `Thread.sleep` 脆弱断言）+ ArchUnit（`ArchitectureTest`、`ToolSandboxWiringTest` 豁免校验）+ 内存/SQLite 隔离测试库（验证 `tool_invocations` 的 `run_id` / `tool_call_id` / `execution_mode` 落库与重启后对账）。

**Target Platform**: Linux / Windows / macOS 单机单体部署（JDK 21 虚拟线程）。

**Project Type**: Maven 9 模块单体应用（不新增 Maven 模块）。

**Performance Goals**:
- 授权求值与发现匹配均为纯内存集合操作，单次 < 1 ms；
- 同轮多个独立只读工具在 `max-concurrency` 限额内并行重叠，端到端耗时接近 `max(单次读取耗时)` 而非 `sum(单次读取耗时)`；
- 并发度默认有界（`sableos.tool.parallel.max-concurrency=4`），避免单轮海量工具调用打满下游 HTTP / 文件描述符 / SQLite 连接。

**Constraints**:
- **模块依赖红线（`ArchitectureTest`）**：`com.sableos.core..` 不得依赖任何其他 `com.sableos.*` 模块；所有跨模块契约（`SideEffectClass`、`ToolExecutionAttributes`、`ToolAttributes` 注解、`ToolGrant`、`EffectiveToolScope`、`ToolAuthorizationService`、`SessionToolDiscoveryState`、`ToolExecutionMode`、`ParallelToolDispatcher`）均定义在 `sableos-core`。
- **单工具模块红线（宪法 V）**：`sableos-tool` 仍是唯一工具模块；新增 `DiscoveryTools`（`discover_tools`）落 `com.sableos.tool.builtin`，不拆新模块。
- **沙箱接线红线（`ToolSandboxWiringTest`）**：`com.sableos.tool.builtin` 下每个 `@Tool` 方法首条语句须调 `sandbox.enforce(...)`，除非显式加入 `ToolSandboxWiringTest.EXEMPTIONS` 并附完整理由。`discover_tools` 仅读内存授权目录与当前会话发现状态、无任何文件/进程/网络动作，须在 `EXEMPTIONS` 登记理由并受 `exemptions_must_reference_existing_tool_methods` 反向守卫。
- **单 `TaskDecorator` 红线（AGENTS.md §5.2）**：绝不新增第二个 `TaskDecorator` bean；并行虚拟线程上下文传播由 `ParallelToolDispatcher` 内部显式捕获并安装 `RuntimeContextSnapshot` 完成，且在 `finally` 恢复原线程状态。
- **虚拟线程锁红线（AGENTS.md §5.2）**：禁止在 `synchronized` 块内执行阻塞调用（`Semaphore.acquire`、`Future.get`、工具执行、JDBC 审计写入、门闩等待）；使用 `ReentrantLock` / `Semaphore` / `ConcurrentHashMap`。
- **上下文传播红线（AGENTS.md §5.2）**：严禁使用 `InheritableThreadLocal` 或依赖 Logback MDC 隐式继承。
- **日志卫生红线（AGENTS.md §5.3）**：所有用户或模型可控字符串（工具名、查询词、拒绝原因）入日志前须经 `replaceAll("[\r\n]", "_")` 净化（保持字面量形态供 findsecbugs 识别）。
- **Spring AI 用一半红线（宪法 III）**：`internalToolExecutionEnabled(false)` 保持不变，`ToolExecutor` 仍是调用 `SableTool#execute` 的唯一出口。

**Scale/Scope**: 覆盖 17 个既有内置工具 + 1 个新增内置发现工具（`discover_tools`）+ MCP 工具保守默认；涉及 `sableos-core`、`sableos-tool`、`sableos-memory`、`sableos-storage`、`sableos-boot` 5 个既有模块；0 张新增数据库表、0 个新增 REST 端点。

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-check after Phase 1 design.*

### Phase 0（设计前检查）

| 原则 | 判定 | 依据 |
| --- | --- | --- |
| I. JDK 21 + Boot 3.x 单体 | ✅ | 不新增模块，基于 JDK 21 虚拟线程实现有界只读并行，不使用 Java 22+ 特性，满足 PMD `targetJdk=17` 解析约束 |
| II. 自实现 ReAct 循环 | ✅ | 批次切分与并行调度完全收口在 `sableos-core` 的 `ReActLoop` + `ParallelToolDispatcher`，不引入任何 Spring AI Agent 抽象 |
| III. Spring AI 只用一半 | ✅ | 仅复用 `@Tool` schema 生成与 `ToolCallbacks.from`；`internalToolExecutionEnabled(false)` 不变，所有工具仍由 `ReActLoop` → `ParallelToolDispatcher` → `ToolExecutor` 独占调度 |
| IV. Provider 显式映射 | ✅ | 不改动 Provider 映射与装配；`PromptBuilder` 继续向既有 `ProviderService` 传递过滤后的 `availableTools` |
| V. Tool 三档接入且只有一个模块 | ✅ | `DiscoveryTools`（`discover_tools`）、`AnnotatedToolAdapter` 属性传递与 `ToolRegistry` 可用性管理全部落在唯一模块 `sableos-tool`；`AGENT.md` frontmatter 解析归 `sableos-core` 的 `AgentLoader` |
| VI. 审计 day one 落库 | ✅ | 权限拒绝、已撤权/不可用、沙箱拦截与并发执行的全部调用均经 `ToolInvocationAuditor` fail-closed 落入 `tool_invocations` 表，带 `run_id` / `tool_call_id` / `execution_mode` |
| VII. Sandbox 接口先行 | ✅ | 授权检查是前置层而非替代品；授权通过后所有涉外内置工具仍首行调用 `WhitelistSandbox.enforce`；`discover_tools` 无涉外目标，按纪律写入 `ToolSandboxWiringTest.EXEMPTIONS` |
| VIII. 范围收敛：核心运行时内核 | ✅ | 仅落地运行时权限交集、按需发现与有界只读并行；完整 RBAC/多租户策略管理与远端 MCP 治理留给对应后续规格（028/029/030），本节只预留 `ToolGrant` 与可用性接口 |
| IX. 每个 US 可演示 | ✅ | US1（TC-021-01）、US2（TC-021-02）、US3（TC-021-03、TC-021-04）均具备确定性自动化验收用例与可独立执行的 Maven 验证命令 |

### Phase 1（设计后复核）

| 核查重点（宪章 §开发流程与质量门槛） | 复核结论 | 说明 |
| --- | --- | --- |
| Memory 是否被简化成与 Session 合并？ | ✅ 未偏离 | `MemoryTools` 保持独立，仅补充 `@ToolAttributes` 元数据（`recall_memory` 只读可并行，`save_memory` 写操作屏障）；`SessionToolDiscoveryState` 只保存会话工具可见性，不碰记忆存储 |
| Tool 是否被拆成多模块？ | ✅ 未偏离 | 无新增模块；`sableos-tool` 仍是唯一工具模块 |
| Agent 目录是否被当成 Tool？ | ✅ 未偏离 | `tool_discovery` frontmatter 解析留在 `sableos-core` 的 `AgentLoader` 与 `Profile` |
| 是否启用了 Spring AI 自动 tool 执行？ | ✅ 未偏离 | `AnnotatedToolAdapter` 仅增加只读 `ToolExecutionAttributes` 字段，执行入口仍在 `ToolExecutor` |
| 是否绕过或弱化 `WhitelistSandbox`？ | ✅ 未偏离 | 权限通过后仍须经过 `WhitelistSandbox.enforce`（TC-021-01 第 4 项直证）；`ToolSandboxWiringTest` 豁免项带完整理由且受反向存在性测试保护 |

**Verdict**: PASS（无宪章偏离；Phase 0 与 Phase 1 全部绿灯）。

## Project Structure

### Documentation (this feature)

```text
specs/021-tool-discovery-concurrency/
├── spec.md                                  # 功能规格（既定输入，只读）
├── plan.md                                  # 本文件：实施计划与架构门禁
├── research.md                              # Phase 0 设计决策 D-01..D-08 与 17 内置工具分类表
├── data-model.md                            # 运行态领域模型、V8 审计映射与 Profile frontmatter 扩展
├── quickstart.md                            # TC-021-01..04 确定性验证场景与 Maven 命令
└── contracts/
    ├── tool-authz-and-discovery.md          # 授权交集、发现状态、discover_tools schema 与沙箱豁免契约
    └── parallel-dispatcher.md               # 并行调度器、批次屏障、上下文传播、事件与取消契约
```

### Source Code (repository root)

```text
sableos-core/src/main/java/com/sableos/core/
├── profile/
│   └── Profile.java                         # 修改：新增可选 ToolDiscoveryConfig（保留 10 参兼容构造）
├── agent/
│   └── AgentLoader.java                     # 修改：解析 frontmatter 可选 tool_discovery 段并校验
├── prompt/
│   └── PromptBuilder.java                   # 修改：按授权交集与当前会话 SessionToolDiscoveryState 过滤 visible tools（未启用发现时保原序）
├── react/
│   └── ReActLoop.java                       # 修改：将单轮 toolCalls 委派给 ParallelToolDispatcher，按原顺序回填 Session，检查取消/预算门禁
└── tool/
    ├── SideEffectClass.java                 # 新增：READ_ONLY / WRITE / EXTERNAL_NOTIFY / UNKNOWN
    ├── ToolExecutionAttributes.java         # 新增：record(readOnly, parallelizable, sideEffectClass) + DEFAULT_UNKNOWN
    ├── ToolAttributes.java                  # 新增：运行时注解，供 @Tool 方法声明执行属性（sableos-tool / sableos-memory 共用）
    ├── ToolExecutionMode.java               # 新增：REAL / SIMULATED / SKIPPED / DENIED（对齐 018 V8）
    ├── SableTool.java                       # 修改：新增 default ToolExecutionAttributes executionAttributes()
    ├── ToolCatalog.java                     # 修改：新增 default boolean isAvailable(String) 与 default List<SableTool> allTools()
    ├── ToolGrant.java                       # 新增：record(directTools, delegatableTools, discoverableCatalog) + 工厂与交集收窄方法
    ├── EffectiveToolScope.java              # 新增：当前运行有效工具范围视图与逐工具裁决结果
    ├── ToolDenialReason.java                # 新增：PROFILE_NOT_DECLARED / RUN_GRANT_DENIED / TOOL_REVOKED / TOOL_UNAVAILABLE / UNKNOWN_TOOL
    ├── ToolAuthorizationDecision.java       # 新增：record(allowed, denialReason, message)
    ├── ToolAuthorizationService.java        # 新增：核心授权与发现过滤契约 + DefaultToolAuthorizationService 实现
    ├── SessionToolDiscoveryState.java       # 新增：按 sessionId 隔离的发现状态表（线程安全、不跨会话、不赋执行权）
    ├── ToolInvocationAuditor.java           # 修改：新增 10 参重载（带 runId / toolCallId / executionMode），保留 7 参 default 兼容
    ├── ToolExecutor.java                    # 修改：执行前强校验 ToolAuthorizationService，拒绝落 DENIED 审计且零副作用；保留 2 参兼容构造
    ├── ToolBatchPlan.java                   # 新增：连续只读并行批 vs 串行屏障项的不可变计划模型
    └── ParallelToolDispatcher.java          # 新增：批次切分、有界虚拟线程 Semaphore、RuntimeContextSnapshot 显式传播、事件与原序回填、取消/预算门禁

sableos-tool/src/main/java/com/sableos/tool/
├── AnnotatedToolAdapter.java                # 修改：持只读 ToolExecutionAttributes，覆写 executionAttributes()
├── ToolRegistry.java                        # 修改：registerAnnotated 读取 @ToolAttributes；新增可用性/撤权控制（setAvailable / unregister）
├── builtin/
│   ├── DiscoveryTools.java                  # 新增：discover_tools 内置工具（受授权过滤，仅更新当前会话发现状态）
│   ├── FileTools.java                       # 修改：补 @ToolAttributes（read_file/list_dir/grep/glob=READ_ONLY 可并行；write/edit/multi_edit=WRITE）
│   ├── HttpTools.java                       # 修改：补 @ToolAttributes（http_get=READ_ONLY 可并行；http_post=WRITE）
│   ├── WebFetchTools.java                   # 修改：补 @ToolAttributes（web_fetch=READ_ONLY 可并行）
│   ├── WebSearchTools.java                  # 修改：补 @ToolAttributes（web_search=READ_ONLY 可并行）
│   ├── ShellTools.java                      # 修改：补 @ToolAttributes（shell=WRITE 串行屏障）
│   ├── TodoTools.java                       # 修改：补 @ToolAttributes（todo_write=WRITE 串行屏障）
│   ├── InteractionTools.java                # 修改：补 @ToolAttributes（ask_user=WRITE 串行屏障）
│   └── NotifyTools.java                     # 修改：覆写 executionAttributes() 返回 EXTERNAL_NOTIFY 串行屏障
└── mcp/
    └── McpToolAdapter.java                  # 复核：继承 SableTool 默认 DEFAULT_UNKNOWN（保守串行），失联时由可用性探针/注册表标记不可用

sableos-memory/src/main/java/com/sableos/memory/
└── tool/
    └── MemoryTools.java                     # 修改：补 @ToolAttributes（recall_memory=READ_ONLY 可并行；save_memory=WRITE 串行屏障）

sableos-storage/src/main/java/com/sableos/storage/
└── JpaToolInvocationAuditor.java            # 修改：实现 10 参 record(...)，持久化 run_id / tool_call_id / execution_mode（复用 018 V8 实体列）

sableos-boot/src/main/java/com/sableos/boot/
├── tool/
│   ├── ToolParallelProperties.java          # 新增：@ConfigurationProperties("sableos.tool.parallel")（maxConcurrency 默认 4）
│   └── ToolConfiguration.java               # 修改：注册 DiscoveryTools、ToolAuthorizationService、SessionToolDiscoveryState
└── react/
    └── ReactConfiguration.java              # 修改：装配 ParallelToolDispatcher 并接入 ToolExecutor / PromptBuilder / ReActLoop

sableos-core/src/test/java/com/sableos/core/tool/
├── ToolAuthorizationServiceTest.java        # 新增：TC-021-01 授权交集、撤权与 DENIED 审计单测
├── SessionToolDiscoveryStateTest.java       # 新增：TC-021-02 会话隔离、未授权不泄露与对照组保序单测
├── ParallelToolDispatcherTest.java          # 新增：TC-021-03 CountDownLatch 重叠/屏障/原序回填与上下文传播单测
└── ParallelToolCancellationTest.java        # 新增：TC-021-04 并发限额=2 时取消与预算耗尽阻断第 3 项启动单测

sableos-tool/src/test/java/com/sableos/tool/
├── ToolAttributesClassificationTest.java    # 新增：17 个既有内置工具 + discover_tools + MCP 默认属性全量契约测试
├── builtin/DiscoveryToolsTest.java          # 新增：discover_tools 名称/描述过滤、授权过滤与会话隔离单测
└── sandbox/ToolSandboxWiringTest.java       # 修改：EXEMPTIONS 补录 DiscoveryTools.discoverTools(...) 及豁免理由

sableos-boot/src/test/java/com/sableos/boot/
└── tool/ToolDiscoveryConcurrencyE2ETest.java # 新增：TC-021-01..04 端到端装配与 SQLite 审计对账验收测试
```

**Structure Decision**: 严格沿用现有 9 个 Maven 模块。所有核心抽象、授权、发现状态、批次切分与虚拟线程并行调度放在 `sableos-core`（零 Spring Web/Storage 依赖，支持高速纯单测）；`discover_tools` 与 17 个工具的分类声明落在 `sableos-tool`（与 `sableos-memory` 中的 `MemoryTools`）；`sableos-storage` 仅补齐 10 参审计持久化映射；`sableos-boot` 负责配置属性绑定与 Bean 装配。

## Complexity Tracking

| Violation / Trade-off | Why Needed | Simpler Alternative Rejected Because |
| --- | --- | --- |
| `ToolSandboxWiringTest.EXEMPTIONS` 新增 `DiscoveryTools.discoverTools`（遵循原则 VII 纪律） | `discover_tools` 只检索内存中的授权工具目录并写入当前会话的 `SessionToolDiscoveryState`，不触碰文件系统、进程或外部网络，不存在 `SandboxAction` 目标 | 强行伪造虚拟 `SandboxAction` 违背 `ToolSandboxWiringTest` 先例（同 `TodoTools.todoWrite` / `InteractionTools.askUser`），且会污染白名单语义 |
| `ToolExecutor` 保留旧 2 参构造器与旧 7 参 `ToolInvocationAuditor.record` | 既有 17/20/24 节测试（如 `SandboxViolationAuditTest`、`ToolExecutorTest`）在无 `ProfileContext` / `RunContext` 条件下直接实例化 `ToolExecutor` 并验证沙箱异常文案 | 强行破坏旧构造器会牵连历史测试套件；生产路径统一由 `ReactConfiguration` 注入强授权 `ToolAuthorizationService` 且 `ReActLoop` 始终走带 `Profile` + `ToolGrant` 的 fail-closed 入口，两者互不冲突 |
| 在 `sableos-core` 引入轻量注解 `@ToolAttributes` 而非在 `ToolRegistry` 硬编码名称表 | `MemoryTools` 位于 `sableos-memory`，其余内置工具位于 `sableos-tool`；声明贴近方法本体可由契约测试一次核验全部 17+1 个工具，避免名称拼写漂移 | 在 `ToolRegistry` 集中写 `Map<String, ToolExecutionAttributes>` 容易在工具改名或新增工具时静默漏配，导致安全/并发属性与代码本体脱节 |
