# Research: 工具按需发现、授权与只读并行（021）

> 每条决策按「问题 → 决策（Decision）→ 理由（Rationale）→ 被否方案（Alternatives considered）」组织，覆盖 `spec.md` 全部功能需求（FR-001..FR-006）、边界条件、跨功能契约（018/019/020）以及仓库架构与质量门禁红线。

## D-01 执行期授权交集与三权分离模型

- **问题**：现状仅在 `PromptBuilder.build` 阶段通过 `toolCatalog.toolsFor(profile)` 过滤发给模型的工具定义；到了执行期，`ToolExecutor.execute` 直接调用 `toolCatalog.find(call.name())` 从全局注册表查找工具。模型只需幻觉或被提示词注入说出全局存在的工具名（如 `shell`、`write_file`），即使当前 Profile 未声明、本次运行授权更窄、或工具已被撤销，依然会被直接执行。此外，后续 023 子代理委派需要区分「我能直接调用」与「我能委派给子代理」，而按需发现需要区分「模型当前可见定义」与「实际允许执行」。
- **Decision**：
  1. 在 `sableos-core` 引入 `ToolGrant(Set<String> directTools, Set<String> delegatableTools, Set<String> discoverableCatalog)` 与 `ToolAuthorizationService`。
  2. 每次工具**正式执行前**（而非仅在首轮构造提示词时），`ToolExecutor` 必须调用 `ToolAuthorizationService.authorize(profile, grant, toolName)` 实时求值三元交集：
     $$\text{Executable} = \text{ProfileDeclared}(profile) \cap \text{GrantDirect}(grant) \cap \text{RegistryAvailable}(catalog)$$
     其中：
     - `ProfileDeclared(profile)`：未启用发现时等于 `Set.copyOf(profile.tools())`；启用发现时等于 `profile.tools() ∪ profile.toolDiscovery().deferredTools() ∪ {"discover_tools"}`。
     - `GrantDirect(grant)`：本次运行授予的直接执行集合（默认由 `ToolGrant.fromProfile(profile)` 派生；当 023 工单、022 审批、029 Hook 或 030 试跑收窄权限时，通过 `ToolGrant.narrow(...)` 产生更窄子集，且支持运行期动态撤权检查器 `BooleanSupplier / Predicate<String>`）。
     - `RegistryAvailable(catalog)`：工具当前在 `ToolCatalog` 中已注册**且**处于可用状态（`catalog.find(name) != null && catalog.isAvailable(name)`）。
  3. 明确三权独立语义：
     - **直接执行权限（`directTools`）**：决定当前运行能否直接执行工具。
     - **可委派权限（`delegatableTools`）**：仅用于 023 委派工单签发时的上限校验，**绝不参与**当前运行的 `Executable` 并集。
     - **发现状态（`SessionToolDiscoveryState`）**：仅控制 `PromptBuilder` 向模型发送哪些工具 schema，**绝不扩大** `Executable`；即使某工具此前已被发现，一旦撤权或不可用，执行期立刻拒绝且下一轮从可见列表移除。
  4. **判定顺序（决定精准拒绝原因）**：按固定顺序逐项核验——① 工具是否在注册表存在（未知 → `UNKNOWN_TOOL`）；② Profile 是否声明（缺声明 → `PROFILE_NOT_DECLARED`）；③ 本次运行 `ToolGrant.directTools` 是否包含（缺运行授权 → `RUN_GRANT_DENIED`）；④ 运行期是否被撤权或 `catalog.isAvailable(name)` 为假（已撤权 → `TOOL_REVOKED` / 禁用或依赖失联 → `TOOL_UNAVAILABLE`）。全部通过后才进入参数解析与 `tool.execute(input)`，再由工具首行的 `WhitelistSandbox.enforce` 把守涉外白名单。
- **Rationale**：把授权裁决从「提示词过滤」前移并固化到「执行器入口」，消除 Prompt 与执行器的安全割裂；固定判定顺序让 TC-021-01 的四类拒绝各有清晰可对账的原因码；三权分离使 021 与 023/028/029/030 零冲突衔接。
- **Alternatives considered**：
  - *仅在 `PromptBuilder` 过滤，不改 `ToolExecutor`*：无法阻断模型幻觉或注入调用未声明工具，直接违反 FR-001。
  - *在 `ToolRegistry.find(name)` 内隐式读 `ProfileContext` 过滤*：把注册表与运行上下文耦合，无法区分「工具未注册」「Profile 未声明」「运行授权更窄」「已撤权」四种原因，且会破坏注册表纯索引职责。
  - *把 `delegatableTools` 合并到 `directTools`*：会导致具备委派权的协调者直接执行本应隔离给子代理的高危工具，违反 FR-001。

## D-02 权限拒绝审计与 V8 `tool_invocations` 复用

- **问题**：现行 `ToolInvocationAuditor.record` 只有 7 个参数，不含 `runId`、`toolCallId`、`executionMode`；且需要区分「授权层在工具执行前拒绝」与「授权通过后进入工具被 `WhitelistSandbox` 拒绝」，同时不破坏既有 `SandboxViolationAuditTest` 和 `V2__tool_invocations.sql` 兼容路径。
- **Decision**：
  1. **不新增 Flyway 迁移**：直接复用 018 在 `V8__runs_and_audit_run_id.sql` 中已向 `tool_invocations` 新增的 `run_id`、`tool_call_id`、`execution_mode` 列。
  2. 在 `sableos-core` 新增 `ToolExecutionMode` 枚举：`REAL`、`SIMULATED`、`SKIPPED`、`DENIED`。
  3. 扩展 `ToolInvocationAuditor`，新增 10 参方法：
     `void record(String sessionId, String runId, String toolCallId, String toolName, String inputJson, String resultJson, boolean success, String errorMessage, ToolExecutionMode executionMode, long durationMs)`，同时将既有 7 参 `record(...)` 保留为兼容重载（默认委派或被旧单测 lambda 实现时由新方法回退委派至 7 参，保证所有历史单测源码零破坏）。
  4. **四类路径的审计口径**：
     - 授权拒绝（`PROFILE_NOT_DECLARED` / `RUN_GRANT_DENIED` / `TOOL_REVOKED` / `TOOL_UNAVAILABLE` / `UNKNOWN_TOOL`）：`success=false`、`resultJson=null`、`execution_mode=DENIED`、`error_message="[DENIED:<reasonCode>] <可读说明>"`、`retryable=false`；工具 `execute()` 零调用。
     - 授权通过后参数解析失败：`success=false`、`execution_mode=REAL`、`error_message="工具入参解析失败：..."`。
     - 授权通过后进入工具、首行 `WhitelistSandbox.enforce(...)` 抛 `SandboxViolationException`：`ToolExecutor` 捕获 `RuntimeException`，保持既有消息前缀 `"工具执行异常：" + e.getMessage()`（确保 `SandboxViolationAuditTest` 回归 100% 通过），`success=false`、`execution_mode=REAL`（工具实际对外动作次数 = 0，因 `enforce` 位于首行）。
     - 取消或预算耗尽导致排队工具未启动：**绝不调用** `ToolExecutor.execute()`；按 TC-021-04 判据「第三项启动数为零，在途项按真实结果审计」，未启动项不制造虚假的 `REAL` 执行记录（可选仅在调度日志/终态摘要记录跳过计数，或在需要时以 `SKIPPED` 审计——本决策选定：**未启动项零启动、不写 `REAL` 审计、可选记 `SKIPPED` 仅由显式跳过策略触发；默认取消后直接终止派发循环，不补写未执行工具的 `tool_invocations` 行**，避免混淆“已启动”与“未启动”，在途已启动项无论最终成功或因中断失败均按真实结果写 `REAL` 审计）。
  5. `JpaToolInvocationAuditor` 继续保持 fail-closed（写库异常记 CRLF 净化日志并抛 `IllegalStateException`），`trace_id` 仍从当前线程 `TraceContext.traceId()` 读取（并行虚拟线程经 D-06 显式传播后与主运行完全一致）。
- **Rationale**：与 018 审计对账契约无缝对齐；不破坏 `SandboxViolationAuditTest` 与 17/20/24 节单测；通过 `execution_mode=DENIED` + 结构化错误码前缀，管理员按 `run_id` 和 `tool_call_id` 即可一次查清拒绝归属与原因。
- **Alternatives considered**：
  - *为 021 单独加 `V11__tool_authz_audit.sql` 新表*：割裂工具审计事实源，违反宪法 VI 与跨特性基线第 2 节（021 不分配新迁移版本）。
  - *在 `ToolExecutor` 中 `instanceof SandboxViolationException` 改写错误前缀*：违反 `ArchitectureTest`（`core` 不得依赖 `tool`），且会破坏 `SandboxViolationAuditTest` 对 `"工具执行异常："` 的断言。

## D-03 可选按需工具发现（`discover_tools`）与会话级状态隔离

- **问题**：当 Agent 挂载大量 MCP 工具时，每轮将全部工具 schema 注入模型请求会快速耗尽上下文窗口；但对于工具数量少的既有 Agent，开启发现会多一次工具往返并改变既有工具定义顺序。此外，同一 Profile 下的不同会话（如用户 A 和用户 B）不能共享发现结果。
- **Decision**：
  1. **Opt-in 开关（默认关闭）**：在 `Profile` 中新增不可变嵌套记录 `ToolDiscoveryConfig(boolean enabled, List<String> deferredTools)`（`AGENT.md` frontmatter 可选键 `tool_discovery.enabled` 与 `tool_discovery.deferred_tools`），默认 `ToolDiscoveryConfig.DISABLED`（`enabled=false, deferredTools=List.of()`）。既有未声明 `tool_discovery` 的 `AGENT.md` 行为 100% 不变（顺序、可见性均保持原样，FR-004）。
  2. **按需目录与首轮可见集**：
     - 当 `tool_discovery.enabled == true` 时：
       - 首轮 `PromptBuilder.build(session, profile)` 发送的工具列表 = `eagerAuthorizedTools`（按 `profile.tools()` 原序，经当前 `ToolGrant.directTools` 与可用性过滤）+ `discover_tools`（自动附加，除非 `RunGrant` 显式禁用）。**延迟列表 `deferredTools` 首轮发送数为 0**。
       - 后续轮次：在上述基础上追加 `SessionToolDiscoveryState.discoveredFor(session.id()) ∩ authorizedDeferredTools`，去重且按 `profile.toolDiscovery().deferredTools()` 声明顺序稳定输出，避免提示词抖动（利于 020 prompt cache 命中）。
       - 追加后的工具定义整体进入 `ProviderRequest.availableTools`，天然计入 019 `ContextBudgetPolicy` 的工具定义预算。
  3. **内置工具 `discover_tools`（`com.sableos.tool.builtin.DiscoveryTools`）**：
     - 放置在 `sableos-tool` 的 `com.sableos.tool.builtin` 包，通过 `ToolRegistry.registerAnnotated(...)` 注册（不新增模块，遵守宪法 V）。
     - 入参：`query`（必填字符串，关键词/短语，按空白拆词做大小写不敏感的名称或描述匹配，支持 `*` / 空串报错拒绝防止全量倾倒或可选 `limit` 默认 10、上限 20）。
     - 执行语义：从当前线程上下文取 `sessionId`（`TraceContext.business(MDC_SESSION_ID)`）、`Profile`（`ProfileContext.current()`）与当前 `ToolGrant`；缺失上下文时清晰失败（同 `TodoTools` 纪律）。查询 `ToolAuthorizationService.discoverableTools(profile, grant)`（已做 `Profile.deferredTools ∩ Grant.directTools ∩ Grant.discoverableCatalog ∩ Registry.available` 过滤），**绝不访问未授权的全局工具**。将命中项写入 `SessionToolDiscoveryState.markDiscovered(sessionId, matchedNames)`，返回命中工具的名称与简述列表（若无匹配返回可读空提示）。
     - 沙箱接线豁免：在 `ToolSandboxWiringTest.EXEMPTIONS` 中显式登记 `com.sableos.tool.builtin.DiscoveryTools.discoverTools(java.lang.String, java.lang.Integer)`，理由为「只读取内存授权工具目录并更新当前会话发现状态，不产生文件、进程或网络动作，无涉外目标可供校验」。
  4. **会话隔离与撤权联动**：
     - `SessionToolDiscoveryState` 以 `ConcurrentHashMap<String, Set<String>>` 按 `sessionId` 分桶（使用 `ConcurrentHashMap.newKeySet()`，无锁并发读、有界容量上限防单会话滥用，会话归档/关闭时提供 `clear(sessionId)` 回收）。
     - 同一 Profile 的会话 A 调用 `discover_tools` 仅改写 `map.get(sessionA)`，会话 B 的 `map.get(sessionB)` 恒不变。
     - 每次 `PromptBuilder` 渲染可见工具与每次 `ToolExecutor` 执行前都重新与实时授权交集求交，因此若已发现工具被撤权或下线，下一轮立即从可见集合消失且执行期被拒绝。
- **Rationale**：默认关闭保证零破坏兼容；按声明顺序稳定追加兼顾确定性测试与 020 缓存前缀复用；`discover_tools` 复用既有 `@Tool` 管道并遵守 `ToolSandboxWiringTest` 门禁。
- **Alternatives considered**：
  - *全局默认开启按需发现*：破坏既有 Agent 的首轮工具顺序与端到端行为，直接违反 FR-004。
  - *把发现状态存进 `Profile` 实例*：会导致同一 Profile 下的多会话互相污染，直接违反 SC-002。
  - *在 `Session` 的 `messages_json` 中解析历史 `discover_tools` 返回来推导可见集*：脆弱、受 019 历史裁剪/摘要影响，且难以在撤权时保持简洁语义；独立内存态 `SessionToolDiscoveryState` 更清晰可控。

## D-04 全部 17 个既有内置工具 + 新增/MCP 工具的 `ToolExecutionAttributes` 分类表

- **问题**：并发执行必须建立在「只读且经验证无共享状态竞争」的明确契约之上；任何未声明或类别未知的工具必须保守退回串行（FR-005、Assumptions）。当前 `SableTool` 无执行属性声明。
- **Decision**：
  1. 在 `sableos-core` 定义：
     - `SideEffectClass`：`READ_ONLY`、`WRITE`、`EXTERNAL_NOTIFY`、`UNKNOWN`
     - `ToolExecutionAttributes(boolean readOnly, boolean parallelizable, SideEffectClass sideEffectClass)`，含构造不变量校验：**仅当 `readOnly == true && sideEffectClass == SideEffectClass.READ_ONLY` 时才允许 `parallelizable == true`**，否则构造直接抛 `IllegalArgumentException`（从类型层面杜绝「写工具被误标为可并行」）。
     - 预置常量：`READ_ONLY_PARALLEL`、`READ_ONLY_SERIAL`、`WRITE_SERIAL`、`EXTERNAL_NOTIFY_SERIAL`、`DEFAULT_UNKNOWN`（`readOnly=false, parallelizable=false, UNKNOWN`）。
     - `SableTool.executionAttributes()` 默认方法返回 `ToolExecutionAttributes.DEFAULT_UNKNOWN`。
     - `@ToolAttributes` 运行时注解（`sableos-core`），供 `sableos-tool` 与 `sableos-memory` 中的 `@Tool` 方法声明属性；`ToolRegistry.registerAnnotated(Object bean)` 反射读取该方法上的 `@ToolAttributes` 并传入 `new AnnotatedToolAdapter(callback, attributes)`（无注解时回退 `DEFAULT_UNKNOWN`）。
  2. **全量工具分类清单（17 既有内置 + 1 新增内置 + MCP 默认）**：

| # | 工具名 | 所属类（模块） | `SideEffectClass` | `readOnly` | `parallelizable` | 分类依据与并发边界 |
| --- | --- | --- | --- | --- | --- | --- |
| 1 | `read_file` | `FileTools`（`sableos-tool`） | `READ_ONLY` | `true` | `true` | 纯只读本地文件窗口，无共享可变状态 |
| 2 | `list_dir` | `FileTools`（`sableos-tool`） | `READ_ONLY` | `true` | `true` | 纯只读目录列举，无副作用 |
| 3 | `grep` | `FileTools`（`sableos-tool`） | `READ_ONLY` | `true` | `true` | 纯只读文件内容正则扫描，无副作用 |
| 4 | `glob` | `FileTools`（`sableos-tool`） | `READ_ONLY` | `true` | `true` | 纯只读路径通配查找，无副作用 |
| 5 | `recall_memory` | `MemoryTools`（`sableos-memory`） | `READ_ONLY` | `true` | `true` | 纯只读长期记忆检索；并发依赖显式传播的 `ProfileContext` / `ToolExecutionContext` |
| 6 | `web_fetch` | `WebFetchTools`（`sableos-tool`） | `READ_ONLY` | `true` | `true` | 只读 HTTP GET + HTML 转 Markdown；受并发 `Semaphore`、单次 15s 超时与 2MB 响应体上限双重有界保护 |
| 7 | `web_search` | `WebSearchTools`（`sableos-tool`） | `READ_ONLY` | `true` | `true` | 只读搜索引擎查询；受并发 `Semaphore` 与共享 `RestClient` 超时有界保护 |
| 8 | `http_get` | `HttpTools`（`sableos-tool`） | `READ_ONLY` | `true` | `true` | 只读 HTTP GET；受并发 `Semaphore` 与 `RestClient` 超时有界保护 |
| 9 | `write_file` | `FileTools`（`sableos-tool`） | `WRITE` | `false` | `false` | 覆盖写磁盘文件，必须串行屏障 |
| 10 | `edit_file` | `FileTools`（`sableos-tool`） | `WRITE` | `false` | `false` | 局部修改磁盘文件，必须串行屏障 |
| 11 | `multi_edit` | `FileTools`（`sableos-tool`） | `WRITE` | `false` | `false` | 批量原子修改磁盘文件，必须串行屏障 |
| 12 | `shell` | `ShellTools`（`sableos-tool`） | `WRITE` | `false` | `false` | 外部进程可能产生任意文件系统/状态副作用，必须串行屏障 |
| 13 | `http_post` | `HttpTools`（`sableos-tool`） | `WRITE` | `false` | `false` | 非幂等外部写请求，必须串行屏障 |
| 14 | `notify` | `NotifyTools`（`sableos-tool`） | `EXTERNAL_NOTIFY` | `false` | `false` | 对外 webhook 通知推送，覆写 `SableTool#executionAttributes()` 为外发屏障 |
| 15 | `save_memory` | `MemoryTools`（`sableos-memory`） | `WRITE` | `false` | `false` | 写 `MEMORY.md` / SQLite / Mem0 长期记忆，必须串行屏障 |
| 16 | `todo_write` | `TodoTools`（`sableos-tool`） | `WRITE` | `false` | `false` | 覆盖写当前会话任务清单，必须串行屏障 |
| 17 | `ask_user` | `InteractionTools`（`sableos-tool`） | `WRITE` | `false` | `false` | 人工交互阻塞点（022 扩展为挂起审批/提问），必须串行屏障 |
| 18 | `discover_tools` *(新增)* | `DiscoveryTools`（`sableos-tool`） | `WRITE` | `false` | `false` | 修改当前会话 `SessionToolDiscoveryState`，作为串行屏障确保状态可见性确定 |
| — | MCP 工具与未标注插件 | `McpToolAdapter` / 自定义 `SableTool` | `UNKNOWN` | `false` | `false` | 默认 `DEFAULT_UNKNOWN`，除非未来在可信配置/契约显式声明为只读可并行，否则一律串行 |

- **Rationale**：白名单式开启并行、黑名单/未知一律退回串行，并在 `ToolExecutionAttributes` 紧凑构造器里用代码不变量防止误配；17 个既有工具逐一落实到契约测试 `ToolAttributesClassificationTest`，防止后续改名或新增工具遗漏分类。
- **Alternatives considered**：
  - *把 `web_fetch` / `web_search` / `http_get` 全部禁止并行*：日报/资料汇总场景（US3 核心动机）正是同时抓取多个网页或文档，禁止它们并行会大幅削弱 US3 价值；通过 `Semaphore` 限流 + 既有单请求超时即可安全有界并发。
  - *信任 MCP server 自报的 `readOnlyHint` 直接开启并行*：远端 MCP 工具属于外部不可信声明（与 spec Assumptions「由管理员或可信工具契约给出可并行属性，默认使用顺序语义」一致），首版默认 `UNKNOWN` 串行更安全。

## D-05 `ParallelToolDispatcher` 批次切分、有界虚拟线程与回填/事件语义

- **问题**：同一轮模型可能返回混合调用序列，例如 `[read_A, read_B, unknown_X, write_1, write_2]`（TC-021-03）。必须保证：相邻可并行只读调用真正重叠且不超 `maxConcurrency`；任何未知或写操作作为执行屏障（等待前面所有批次彻底完成后再按原序逐个执行，且其后的读取不得越过写操作提前启动）；回填到 `Session` 的工具结果严格保持模型原请求顺序，同时 018 `RunEvent` 反映真实开始与完成顺序。
- **Decision**：
  1. **贪心连续切分算法（`ToolBatchPlan.plan(...)`）**：
     - 遍历本轮 `List<ToolCallRequest>`，对每一项先在规划阶段解析目标工具（仅查只读元数据，**不执行**）：
       - 仅当工具已注册、可用且 `tool.executionAttributes().isParallelReadOnly()` 为 `true`（即 `readOnly && parallelizable && sideEffectClass == READ_ONLY`）时，标为 `PARALLEL_CANDIDATE`。
       - 其余全部（`WRITE`、`EXTERNAL_NOTIFY`、`UNKNOWN`、未注册/不可用工具）标为 `SERIAL_BARRIER`。
     - 将**相邻**的 `PARALLEL_CANDIDATE` 合并为一个 `ParallelBatch`（若长度 == 1，直接退化为单次顺序执行，零线程开销）；每个 `SERIAL_BARRIER` 独占一个 `SerialStep`。
     - 举例：`[read_A, read_B, unknown_X, write_1, write_2]` → `[ParallelBatch(read_A, read_B), SerialStep(unknown_X), SerialStep(write_1), SerialStep(write_2)]`。若后续还有 `[read_C, read_D]`，则形成新的 `ParallelBatch(read_C, read_D)`，绝不越过 `write_2` 提前启动。
  2. **有界虚拟线程执行**：
     - 配置项：`sableos.tool.parallel.max-concurrency`（正整数，默认 `4`，最小 `1`；设为 `1` 等价全串行）。
     - 每个 `ParallelBatch` 使用一个 `Semaphore(maxConcurrency)` 控流，任务提交到虚拟线程执行器（`Executors.newVirtualThreadPerTaskExecutor()`，按 `ShellTools` 既定先例标注 `@SuppressWarnings("PMD.ThreadPoolCreationRule")`）。
     - **严禁在 `synchronized` 块中调用 `semaphore.acquire()`、`future.get()` 或工具执行**（JDK 21 虚拟线程钉住红线）。
     - 在每个工作线程内：`semaphore.acquire()` → 再次检查取消/预算门禁（D-07）→ 安装 `RuntimeContextSnapshot`（D-06）→ 发布 `TOOL_STARTED` → 调用 `ToolExecutor.execute(...)` → 发布 `TOOL_FINISHED` → `finally` 恢复上下文并 `semaphore.release()`。
  3. **原序回填 vs 实时事件**：
     - `ParallelBatch` 按任务下标 `i` 将结果存入预分配数组 `ToolResult[] results = new ToolResult[batch.size()]`，待该批次全部已启动任务结束（join）后，由主调用线程按原下标 `0..n-1` 依次写入最终返回列表，再由 `ReActLoop` 按原序调用 `session.appendToolResult(...)`（遵循 020 `tool_call_id` 精确配对）。
     - 018 `RunEvent`（`TOOL_STARTED` / `TOOL_FINISHED`）在工作线程实际开始与完成时刻实时通过线程安全的 `RunEventSink`（经 `RunCoordinator` 单调 `seq` 分配）发布，因此当 `read_B` 先于 `read_A` 完成时，事件流中 `TOOL_FINISHED(read_B)` 真实早于 `TOOL_FINISHED(read_A)`，而 `Session` 回填列表仍保持 `[result(read_A), result(read_B)]`（完全满足 FR-006 与 TC-021-03）。
- **Rationale**：连续批次切分保证读写因果依赖永不被破坏（写前读全部落定、写后读不会看到写前旧态）；预分配下标数组无锁且 100% 保持原序；事件实时发布让用户实时看到先完成的读取，同时确保给下一轮模型的消息序列严格对齐原始 `toolCalls`。
- **Alternatives considered**：
  - *基于参数路径/URL 做细粒度 DAG 依赖图调度*：文件路径可能经软链或相对路径指向同一目标，静态分析容易误判且复杂度过高；连续只读批 + 写屏障语义直观、可证明安全。
  - *按完成顺序回填 `Session`*：会破坏部分严格校验 `tool_call_id` 顺序的模型 Provider 协议，且难以核对，直接违反 FR-006。

## D-06 跨虚拟线程的显式 `RuntimeContextSnapshot` 传播

- **问题**：`TraceContext`（MDC `traceId`/`spanId`/`sessionId`/`profileName`/`channel`）、`ProfileContext`、`ToolExecutionContext`、018 引入的 `PrincipalContext` 与 `RunContext` 均为普通 `ThreadLocal`（仓库禁止 `InheritableThreadLocal`）。当 `ParallelToolDispatcher` 在新虚拟线程中执行只读工具（例如 `recall_memory` 读 `ProfileContext` / `ToolExecutionContext`，`JpaToolInvocationAuditor` 读 `TraceContext.traceId()`，事件发布读 `RunContext`）时，若不显式传播，子线程全部拿到 `null`，造成记忆查错、审计丢 `trace_id` / `run_id`、日志断链。
- **Decision**：
  1. 在 `ParallelToolDispatcher` 派发前，于主线程调用 018 共享契约 `RuntimeContextSnapshot.capture()`，捕获五类线程上下文：`TraceContext.snapshot()`、`ProfileContext.current()`、`ToolExecutionContext.agentName()`、`PrincipalContext.current()`、`RunContext.current()`。
  2. 在每个子虚拟线程执行前调用 `try (RuntimeContextSnapshot.Scope scope = snapshot.installWithChildSpan())`，该作用域：
     - 安装快照中的 `TraceSnapshot` 并调用 `TraceContext.openSpan()` 为该并发工具分配独立子 `spanId`（保持相同 `traceId` 与业务 MDC 键 `sessionId`/`profileName`/`channel`）；
     - 同步安装 `ProfileContext`、`ToolExecutionContext`、`PrincipalContext`、`RunContext`；
     - 在 `finally`（`Scope.close()`）中严格将五类 `ThreadLocal` 与 MDC **恢复为进入前原值**（虚拟线程场景即彻底清空，不留任何泄漏）。
  3. 绝不新增第二个 `TaskDecorator` bean（全容器保持 `ObservabilityConfig` 的唯一 `TraceTaskDecorator`）。
- **Rationale**：与 AGENTS.md §5.2 和跨特性基线完全一致；子 `spanId` 让同一轮并行调用在结构化日志中可区分彼此又归属同一 `traceId` 与 `runId`。
- **Alternatives considered**：
  - *把 `ProfileContext` / `ToolExecutionContext` 改为 `InheritableThreadLocal`*：违反 AGENTS.md §5.2 硬约束，在线程池复用场景下极易引发跨会话串台。
  - *依赖 Spring `TaskDecorator`*：`ParallelToolDispatcher` 位于 `sableos-core` 且直接使用 JDK 21 虚拟线程，不经过 Spring `SimpleAsyncTaskExecutor`，显式 `RuntimeContextSnapshot` 无框架耦合且单测可直接验证。

## D-07 取消与运行预算门禁（防排队调用继续启动）

- **问题**：TC-021-04 要求：并发限额设为 2，同一轮至少 3 个获准只读调用，前两个停在门闩上；分别在首批运行时触发「运行取消」与「预算/截止时间耗尽」，释放门闩后断言第 3 项的启动次数恒为 **0**，且前两个在途项按真实结果审计。
- **Decision**：
  1. 定义轻量门禁接口（或直接复用 018 `RunContext`）：`ExecutionGate` 判定 `boolean isHalted()`（满足以下任一条件即为 `true`：① `CancellationToken.isCancelled()`；② 当前时间 `clock.instant()` 已达或超过 `RunContext.deadlineAt()`；③ 运行级剩余预算已耗尽，如工具调用次数/时间/token 预算超限）。
  2. **三道检查点（Double-Check Around Semaphore）**：
     - **检查点 1（批次启动前）**：`ReActLoop` / `ParallelToolDispatcher` 在进入每个 `ParallelBatch` 或 `SerialStep` 前检查 `gate.isHalted()`，已中止则立刻停止派发后续批次/步骤。
     - **检查点 2（任务提交/抢占许可前）**：`ParallelBatch` 采用**受控并发派发（或许可获取前检查）**：主线程在提交每个任务前**先在 `gate` 检查 + `semaphore.acquire()`**（或等待许可时响应中断），而不是一次性无节制地启动 100 个虚拟线程各自卡在 `acquire()`！
       - 更细化：当 `maxConcurrency=2` 且有 3 个任务 `[t1, t2, t3]` 时：
         - 主线程为 `t1` 获取第 1 个许可 → 检查 `gate` 未中止 → 启动虚拟线程运行 `t1`；
         - 主线程为 `t2` 获取第 2 个许可 → 检查 `gate` 未中止 → 启动虚拟线程运行 `t2`；
         - 主线程准备为 `t3` 获取许可：此时两个许可均被 `t1`/`t2` 占用，主线程阻塞等待许可（同时向 `CancellationToken` 注册中断回调以唤醒等待，或使用可响应取消信号的条件等待 `ReentrantLock` + `Condition` / `acquireInterruptibly`）；
         - 一旦在 `t1`/`t2` 阻塞期间触发取消或截止时间到达，主线程立刻被唤醒或被条件检查拦截，**绝不为 `t3` 启动虚拟线程、绝不调用 `ToolExecutor.execute(t3)`**！
         - 随后主线程等待已在途的 `t1`、`t2` 结束（允许它们按真实执行或中断完成并各自落审计），收集其结果并返回中止信号给 `ReActLoop`。
     - **检查点 3（工作线程进入 `ToolExecutor.execute` 前）**：即使在极端竞态下线程已启动，进入 `ToolExecutor.execute` 前再做一次 `gate.isHalted()` 检查，若已中止直接返回不启动工具。
  3. **时间源可注入**：`ParallelToolDispatcher` 接受可注入 `Clock`（默认 `Clock.systemUTC()`），让 TC-021-04 能在毫秒级确定性触发截止时间/预算耗尽，无需真实等待超时。
- **Rationale**：把 `Semaphore` 许可获取放在派发侧（配合可中断/取消唤醒机制）并叠加工作线程二次检查，可以从根源上保证「并发数严格 ≤ `maxConcurrency`」且「取消/耗尽后排队的第 3 项启动次数精确为 0」，同时不会强制杀死或丢弃在途任务的真实审计记录。
- **Alternatives considered**：
  - *一次性把所有任务 `submit()` 到虚拟线程执行器再在线程内 `semaphore.acquire()`*：取消发生时如果前两项刚好释放许可，第 3 项可能在检查前抢到 CPU 启动，制造偶发竞态；派发侧控流 + 二次检查彻底消除该竞态。
  - *取消时直接 `executor.shutdownNow()` 后立刻返回不等在途任务*：可能导致在途任务尚未写完 `tool_invocations` 审计就被主流程宣布终态，违反 018「在途项按真实结果审计」及 SC-003 对账要求。

## D-08 运行期动态撤权、不可用处理与下游扩展点

- **问题**：Edge Cases 要求：「未知、已禁用、被撤销或依赖服务失联的工具，在执行时清楚失败。已经发现的定义不能维持已撤销权限。授权与执行并发变更时，以每次调用正式执行前的授权检查为准。」同时 022（审批）、023（委派工单）、028（远端 MCP 治理）、029（Hook）、030（试跑）都需要收窄或拦截同一套工具执行管道。
- **Decision**：
  1. `ToolCatalog` 增加 `default boolean isAvailable(String name)`（默认 `find(name) != null`）；`ToolRegistry` 维护线程安全的不可用/禁用集合 `Set<String> disabledTools = ConcurrentHashMap.newKeySet()` 与 `setAvailable(String name, boolean available)` / `unregister(String name)`，支持运行期禁用工具或由 028 MCP 探针在依赖服务失联时摘除可用性。
  2. `ToolGrant` 支持不可变集合叠加可选实时撤销谓词（或通过 `RunContext` 持有 `AtomicReference<ToolGrant>` 供审批/撤权操作原子收窄），`ToolAuthorizationService` 每次调用前读取最新 `ProfileRegistry`（或当前运行快照 + 实时撤权集合）与 `ToolCatalog.isAvailable(name)`。
  3. 明确与后续特性的衔接边界（本节只留清晰接口，不抢跑实现）：
     - **018 运行事件**：复用 `RunContext`、`CancellationToken`、`RunEventSink`、`RuntimeContextSnapshot` 与 V8 `tool_invocations`。
     - **019 上下文预算**：`PromptBuilder` 在按需发现后产出的 `availableTools` 列表直接送入 019 预算估算器，发现的新增定义自动计入工具 schema 预算。
     - **020 Provider 消息**：`ReActLoop` 按原顺序回填的 `ToolResult` 保留 `toolCallId` 与 `toolName`，无缝适配原生消息往返。
     - **022 审批 / 023 工单 / 029 Hook / 030 试跑**：均可通过收窄 `ToolGrant` 或在 `ToolExecutor` 前置扩展点（策略拦截器）施加更严格约束，但永远无法绕过或放宽本节的 `Profile ∩ Grant ∩ Available` 基线与 `WhitelistSandbox`。
- **Rationale**：无锁 `ConcurrentHashMap` + `AtomicReference` 满足 JDK 21 虚拟线程高并发无阻塞要求，同时保证“每次调用正式执行前以最新授权与可用性为准”。
- **Alternatives considered**：
  - *在运行开始时一次性把授权结果缓存为静态 `Map<String, SableTool>` 贯穿整个 Run*：无法感知运行中发生的撤权或 MCP 断连，直接违反 Edge Cases。
