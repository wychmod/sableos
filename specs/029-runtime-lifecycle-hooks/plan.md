# Implementation Plan: 生命周期 Hook

**Branch**: `029-runtime-lifecycle-hooks` | **Date**: 2026-12-03 | **Spec**: [spec.md](./spec.md)

**Input**: Feature specification from `/specs/029-runtime-lifecycle-hooks/spec.md`

## Summary

在 SableOS 既有工具执行链与运行生命周期的三个明确节点（`PRE_TOOL`、`POST_TOOL`、`RUN_END`）引入可管理、有界、可审计的生命周期 Hook 引擎，复用 018 的可信身份/运行事件/唯一终态语义、021 的工具授权交集与 `tool_invocations` 审计模型、022 的审批目标版本校验，以及 `WhitelistSandbox` 白名单防线：

1. **前置决策 Hook（`PRE_TOOL`，P1）**：管理员可按 `(hookPoint, profile, tool)` 配置带确定性优先级（`priority ASC, createdAt ASC, hookId ASC`）的规则，首版提供有明确契约的声明式校验（`RULE_VALIDATE`）与观察记录（`AUDIT_LOG`）。严格执行 **6 步管道顺序**：`(1) 021 基础授权 → (2) 022 所需审批 → (3) PRE_TOOL Hook（仅允许继续或进一步拒绝；拒绝、异常、超时或无法识别的决定一律 fail-closed 阻断；允许绝不扩大权限）→ (4) 执行前即时复检（021 实时授权/撤权 + 022 已批准目标与版本 + 取消门禁 + WhitelistSandbox）→ (5) 实际工具执行与审计 → (6) POST_TOOL Hook`。
2. **后置观察 Hook（`POST_TOOL` / `RUN_END`，P2）**：`POST_TOOL` 消费与 018 `TOOL_FINISHED` 同源的事件标识和实际工具结果摘要，`RUN_END` 仅在 018 `RunCoordinator` 单终态 CAS 胜出并发布唯一 `RUN_TERMINAL` 后触发一次。所有后置 Hook 在独立有界虚拟线程（显式传播 `RuntimeContextSnapshot`，不注册第二个 `TaskDecorator`）上以单 Hook 硬超时隔离运行：单个 Hook 失败、超时或命中沙箱拒绝只写入自身的 `hook_executions` 审计记录，**绝不改变实际工具结果、绝不产生第二个运行终态、绝不阻断同事件其他健康 Hook**。
3. **输入净化、去重与试跑边界（FR-004、FR-006）**：所有 Hook 仅接收经 `HookContextProjector` 白名单投影与 `SensitiveDataSanitizer` 脱敏/CRLF 净化后的安全摘要 DTO，绝不传入原始凭据或不可见字段；`hook_executions` 通过 `UNIQUE (hook_id, event_id)` 实现原子占坑（claim-then-update）至多一次去重；在 030 `RunMode.PREFLIGHT` 试跑模式下，外发型 `NOTIFY_CHANNEL` Hook 强制按试跑策略模拟或跳过，正式接收端投递数为零，且正常模式下的 `NOTIFY_CHANNEL` 必须先经 `WhitelistSandbox.enforce(HTTP_REQUEST, url)` 再调用 `NotifyChannelAdapter.send`。

## Technical Context

**Language/Version**: JDK 21（`maven.compiler.release=21`）。受 PMD 6.55 `targetJdk=17` 限制，源码禁用 Java 18–21 语法（如 record patterns、pattern matching `switch`）；允许 Java 17 的 `record`、`sealed` 与常量标签 `switch`。

**Primary Dependencies**: Spring Boot `3.5.16`（EOL 线，本特性不触发 Boot 4 升级）、Spring AI `1.1.8` / Spring AI Alibaba `1.1.2.4-security-fix`（仅用 Provider 抽象、协议转换与 `@Tool` schema 生成，保持 `internalToolExecutionEnabled(false)`）、Spring Data JPA + Flyway、Jackson（`sableos-core` 既有，解析规则配置 JSON）、ArchUnit（`ArchitectureTest`、`ToolSandboxWiringTest`）。**无新增第三方依赖**（不引入脚本引擎/表达式执行器如 Groovy/SpEL/Nashorn）。

**Storage**: 新增 Flyway 双轨迁移 **`V17__hook_rules_and_executions.sql`**（同步提供 `sableos-storage/src/main/resources/db/migration/sqlite/V17__hook_rules_and_executions.sql` 与 `postgresql/V17__hook_rules_and_executions.sql`），落两张表：`hook_rules`（管理员配置的 Hook 规则）与 `hook_executions`（独立 Hook 执行审计与 `UNIQUE (hook_id, event_id)` 去重约束）。`ddl-auto=none`；时间戳延续 SQLite `INTEGER`（毫秒，匹配 `hibernate.type.preferred_instant_jdbc_type: TIMESTAMP`）与 PostgreSQL `TIMESTAMPTZ` 约定。前置阻断同步复用 018/021 的 `tool_invocations`（`execution_mode='DENIED'`）。

**Testing**: JUnit 5 + AssertJ + Mockito + 确定性 `CountDownLatch`（用于 TC-029-02 在前置 Hook 暂停期间并发执行撤权与目标版本变更、TC-029-03 模拟后置超时并验证健康兄弟 Hook 完成，避免 `Thread.sleep` 脆弱断言）+ `MockMvcBuilders.standaloneSetup`（管理 API 鉴权 `401/403` 与 5 字段信封校验）+ SQLite 隔离测试库（验证 Flyway `V17` 双轨与 `UNIQUE (hook_id, event_id)` 并发去重）+ ArchUnit（`ArchitectureTest` 与既有 `SandboxViolationAuditTest` 回归）。

**Target Platform**: Linux / Windows / macOS 单机单体部署（JDK 21 虚拟线程）。

**Project Type**: Maven 9 模块单体应用（不新增 Maven 模块）。

**Performance Goals**:
- 零匹配规则热路径开销 < 0.2 ms（内存只读规则快照 `AtomicReference<List<HookRule>>`，写库后原子刷新，与 `WhitelistSandbox` 一致）；
- 单条 `RULE_VALIDATE` 纯内存校验 < 2 ms，且正则匹配输入长度与耗时受硬上限约束防 ReDoS；
- `PRE_TOOL` 单 Hook 默认超时 `2000ms`（上限 `10000ms`），`POST_TOOL` / `RUN_END` 单 Hook 默认超时 `3000ms`（上限 `15000ms`），并发度由有界 `Semaphore`（默认 `8`）控制，避免慢 Hook 拖垮其他运行。

**Constraints**:
- **模块依赖红线（`ArchitectureTest`）**：`com.sableos.core..` 不得依赖 `provider`/`storage`/`memory`/`tool`/`web`/`cli`/`channel.cli`/`boot`。全部 Hook 契约（`HookPoint`、`HookActionType`、`HookDecision`、`HookRule`、`HookContext`、`HookExecutionResult`、`HookRuleStore`、`HookExecutionAuditor`、`HookNotifyDispatcher`、`LifecycleHookEngine`）均定义在 `sableos-core`；外发通知通过 `HookNotifyDispatcher` 依赖倒置接口由 `sableos-tool` 实现（内部先 `Sandbox.enforce(HTTP_REQUEST, url)` 再 `NotifyChannelAdapter.send`）。
- **单工具模块红线（宪法 V）**：不新增 Maven 模块，`sableos-tool` 仍是唯一工具模块；Hook 通知适配实现落 `com.sableos.tool.notify`。
- **JPA 唯一归属（AGENTS.md / `SableOsRuntime`）**：`SableOsRuntime` 仍是 `@EnableJpaRepositories("com.sableos.storage")` 与 `@EntityScan("com.sableos.storage")` 的唯一声明处；`JpaHookRuleStore` 与 `JpaHookExecutionAuditor` 在 `sableos-storage` 提供实现，由装配根显式 `@Bean` 接线。
- **单 `TaskDecorator` 红线（AGENTS.md §5.2）**：全容器只允许 `ObservabilityConfig` 注册的唯一 `TaskDecorator` bean；Hook 虚拟线程执行器不得注册任何 `TaskDecorator` bean，而是通过 `RuntimeContextSnapshot.capture()` 显式传播 `TraceContext` / `ProfileContext` / `ToolExecutionContext` / `PrincipalContext` / `RunContext`，并在 `finally` 恢复原线程状态。
- **虚拟线程锁红线（AGENTS.md §5.2）**：禁止在 `synchronized` 内执行阻塞调用（Hook 规则执行、JDBC 占坑/审计写入、HTTP Webhook 调用、门闩/Future 等待）；使用 `ReentrantLock`、`Semaphore`、`AtomicReference` 与无锁读快照。
- **上下文传播红线（AGENTS.md §5.2）**：严禁使用 `InheritableThreadLocal` 或依赖 Logback MDC 隐式继承。
- **日志与响应卫生（AGENTS.md §5.3）**：所有用户/模型/规则可控字符串入日志或落审计前先经 `SensitiveDataSanitizer` 脱敏并以字面形态 `String.replaceAll("[\r\n]", "_")` 净化（满足 findsecbugs 校验）；全部 REST 端点返回固定 5 字段 `ApiResponse` 信封（不加 `@JsonInclude(NON_NULL)`）。
- **Spring AI 用一半红线（宪法 III）**：`internalToolExecutionEnabled(false)` 保持不变，`ReActLoop` + `ToolExecutor` 仍是工具调度的唯一权威入口。

**Scale/Scope**: 3 个 Hook 节点（`PRE_TOOL`、`POST_TOOL`、`RUN_END`）、3 种首版有界动作（`RULE_VALIDATE`、`AUDIT_LOG`、`NOTIFY_CHANNEL`）、2 张数据表（`V17`）、6 个 REST 端点（5 个规则 CRUD + 1 个运行 Hook 审计查询）；涉及 `sableos-core`、`sableos-tool`、`sableos-storage`、`sableos-web`、`sableos-cli`、`sableos-boot` 6 个既有模块。

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-check after Phase 1 design.*

### Phase 0（设计前检查）

| 原则 | 判定 | 依据 |
| --- | --- | --- |
| I. JDK 21 + Boot 3.x 单体 | ✅ | 不新增 Maven 模块，沿用 JDK 21 虚拟线程处理有界 Hook 超时与后置隔离，遵守 PMD `targetJdk=17` 语法边界 |
| II. 自实现 ReAct 循环 | ✅ | 不引入任何 Spring AI Agent 抽象；Hook 嵌入 `sableos-core` 的 `ToolExecutor` 与 `RunCoordinator`，ReAct 循环完全可控 |
| III. Spring AI 只用一半 | ✅ | 不启用 Spring AI 自动 tool 执行；`ToolExecutor` 独占 6 步工具管道（含前置 Hook 与执行前复检），绝不出现双次执行或绕过 |
| IV. Provider 显式映射 | ✅ | 不触碰 Provider 映射与装配；Hook 不直接调用 LLM Provider |
| V. Tool 三档接入且只有一个模块 | ✅ | `sableos-tool` 仍是唯一工具模块；Hook 的 `NOTIFY_CHANNEL` 复用既有 `NotifyChannelStore` + `WhitelistSandbox` + `NotifyChannelAdapter`，不拆新模块，也不把 `AGENT.md` 当成 Tool |
| VI. 审计 day one 落库 | ✅ | 新增 Flyway `V17` 双轨表 `hook_executions` 独立记录每次 Hook 触发、决定、耗时与失败；前置阻断同步写入既有 `tool_invocations(execution_mode='DENIED')`，带 `run_id`/`tool_call_id`/`trace_id` |
| VII. Sandbox 接口先行 | ✅ | `PRE_TOOL` Hook 只能收窄权限，放行后仍执行 021 实时授权、022 目标版本复检与 `WhitelistSandbox.enforce`；`NOTIFY_CHANNEL` 外发 Hook 同样先过 `WhitelistSandbox.enforce(HTTP_REQUEST, url)` 再发送，绝不绕开沙箱，不使用 `SecurityManager` |
| VIII. 范围收敛：核心运行时内核 | ✅ | 首版仅交付有明确契约的 `RULE_VALIDATE` / `AUDIT_LOG` / `NOTIFY_CHANNEL` 三种动作；无限制自定义脚本、独立编排系统、多租户策略引擎均不在本规格范围内 |
| IX. 每个 US 可演示 | ✅ | US1（TC-029-01、TC-029-02）与 US2（TC-029-03、TC-029-04）均具备确定性自动化验收用例与可独立运行的 Maven 验证命令 |

### Phase 1（设计后复核）

| 核查重点（宪章 §开发流程与质量门槛 & AGENTS.md §5） | 复核结论 | 说明 |
| --- | --- | --- |
| Memory 是否被简化成与 Session 合并？ | ✅ 未偏离 | 不触碰 `sableos-memory` 与 `Session` 存储语义 |
| Tool 是否被拆成多模块？ | ✅ 未偏离 | 仅在既有 `sableos-tool` 中新增 `SandboxCheckedHookNotifyDispatcher` 实现 `core` 契约 |
| Agent 目录是否被当成 Tool？ | ✅ 未偏离 | Hook 规则独立存于 `hook_rules` 表，通过 `scope_profiles_json` 按名称匹配 Profile，不污染 `AGENT.md` 契约 |
| 是否启用了 Spring AI 自动 tool 执行？ | ✅ 未偏离 | 6 步管道全部收口于 `ToolExecutor.execute(...)`，未触碰 `ToolSchemaAdapter` |
| Hook 是否可能弱化 Sandbox / 021 授权 / 022 审批？ | ✅ 未偏离 | 6 步顺序强制基础授权与审批先行；前置 Hook 仅可维持或收窄；放行后立即复检 021 实时授权与 022 目标版本，工具入口仍执行 `WhitelistSandbox.enforce` |
| 是否引入第二个 `TaskDecorator` 或 `synchronized` 阻塞？ | ✅ 未偏离 | `HookConfiguration` 仅装配虚拟线程执行器与有界信号量，不注册任何 `TaskDecorator`；跨线程显式传递 `RuntimeContextSnapshot`，全程零 `synchronized` 阻塞 |

**Verdict**: PASS（无宪章偏离；Phase 0 与 Phase 1 全部绿灯）。

## Project Structure

### Documentation (this feature)

```text
specs/029-runtime-lifecycle-hooks/
├── spec.md                                  # 功能规格（既定输入，只读）
├── plan.md                                  # 本文件：实施计划与架构门禁
├── research.md                              # Phase 0 设计决策 D-01..D-08
├── data-model.md                            # 实体模型、Flyway V17 双轨 DDL、状态机与校验规则
├── quickstart.md                            # TC-029-01..04 确定性验证场景与 Maven 命令
└── contracts/
    ├── hooks-core.md                        # com.sableos.core.hook.* 核心契约、管道与 SPI
    └── hooks-admin-api.md                   # /api/v1/hooks 与 /api/v1/runs/{runId}/hooks REST 契约与配置项
```

### Source Code (repository root)

```text
sableos-core/src/main/java/com/sableos/core/
├── hook/
│   ├── HookPoint.java                       # 新增：PRE_TOOL / POST_TOOL / RUN_END
│   ├── HookActionType.java                  # 新增：RULE_VALIDATE / AUDIT_LOG / NOTIFY_CHANNEL
│   ├── HookDecision.java                    # 新增：ALLOW / DENY
│   ├── HookExecutionStatus.java             # 新增：RUNNING / SUCCEEDED / DENIED / FAILED / TIMEOUT / INVALID_DECISION / SANDBOX_DENIED / SIMULATED / SKIPPED
│   ├── HookScope.java                       # 新增：适用 Profile 列表与 Tool 列表匹配值对象
│   ├── HookRule.java                        # 新增：不可变规则领域记录（含 priority / allowedInputFields / timeoutMs / allowExternalSideEffect）
│   ├── HookContext.java                     # 新增：经白名单投影与 SensitiveDataSanitizer 净化后的不可变摘要 DTO
│   ├── HookContextProjector.java            # 新增：把工具入参/结果/运行终态投影为安全 HookContext（剔除不可见字段 + 脱敏 + CRLF 净化）
│   ├── HookExecutionRecord.java             # 新增：单次 Hook 执行审计记录（对应 hook_executions）
│   ├── HookExecutionResult.java             # 新增：单条 Hook 执行结果（含 deduplicated 标记）
│   ├── PreToolHookOutcome.java              # 新增：PRE_TOOL 聚合裁决结果（allowed / denialReason / executions）
│   ├── HookRuleStore.java                   # 新增：规则持久化契约接口（依赖倒置）
│   ├── HookExecutionAuditor.java            # 新增：审计与原子占坑去重契约接口（tryClaim / complete / findByRunId）
│   ├── HookNotifyDispatcher.java            # 新增：外发通知依赖倒置接口（由 sableos-tool 实现并先验 Sandbox）
│   ├── HookActionHandler.java               # 新增：受控内置动作处理器 SPI（RuleValidate / AuditLog / NotifyChannel 及测试夹具扩展）
│   ├── RuleValidateHookHandler.java         # 新增：RULE_VALIDATE 声明式校验处理器（正则/必填/禁填/白名单/长度上限，防 ReDoS）
│   ├── AuditLogHookHandler.java             # 新增：AUDIT_LOG 净化日志记录处理器
│   ├── NotifyChannelHookHandler.java        # 新增：NOTIFY_CHANNEL 处理器（030 PREFLIGHT 守卫 + HookNotifyDispatcher 委派）
│   ├── HookEngineProperties.java            # 新增：超时上限、并发度、正则长度与试跑外发策略值对象
│   ├── LifecycleHookEngine.java             # 新增：核心引擎接口（evaluatePreTool / dispatchPostTool / dispatchRunEnd / reloadRules）
│   └── DefaultLifecycleHookEngine.java      # 新增：确定性排序、虚拟线程有界超时、RuntimeContextSnapshot 传播、fail-closed 与兄弟隔离实现
├── tool/
│   └── ToolExecutor.java                    # 修改：串联 6 步管道（021 授权 → 022 审批 → PRE_TOOL → 实时复检 → 执行 → POST_TOOL），保留既有兼容构造
└── run/
    └── RunCoordinator.java                  # 修改：在单终态 CAS 胜出且发布唯一 RUN_TERMINAL 后触发 dispatchRunEnd(runTerminalEvent)

sableos-tool/src/main/java/com/sableos/tool/
└── notify/
    └── SandboxCheckedHookNotifyDispatcher.java  # 新增：实现 HookNotifyDispatcher；查 NotifyChannelStore → Sandbox.enforce(HTTP_REQUEST, url) → NotifyChannelAdapter.send

sableos-storage/src/main/resources/db/migration/
├── sqlite/
│   └── V17__hook_rules_and_executions.sql   # 新增：SQLite 建表与 UNIQUE (hook_id, event_id) 索引
└── postgresql/
    └── V17__hook_rules_and_executions.sql   # 新增：PostgreSQL 建表与 UNIQUE (hook_id, event_id) 索引

sableos-storage/src/main/java/com/sableos/storage/
└── hook/
    ├── HookRuleEntity.java                  # 新增：hook_rules JPA 实体
    ├── HookRuleRepository.java              # 新增：Spring Data JPA 仓库
    ├── JpaHookRuleStore.java                # 新增：HookRuleStore JPA 实现
    ├── HookExecutionEntity.java             # 新增：hook_executions JPA 实体
    ├── HookExecutionRepository.java         # 新增：Spring Data JPA 仓库（含按 runId、hookId+eventId 查询）
    └── JpaHookExecutionAuditor.java         # 新增：HookExecutionAuditor JPA 实现（短事务 tryClaim + 捕获唯一约束冲突实现原子去重 + complete）

sableos-web/src/main/java/com/sableos/web/
├── api/
│   └── HookApiController.java               # 新增：/api/v1/hooks CRUD 与 GET /api/v1/runs/{runId}/hooks（接入 018 认证/授权与 5 字段信封）
└── api/dto/
    ├── CreateHookRuleRequest.java           # 新增：创建规则请求 DTO
    ├── UpdateHookRuleRequest.java           # 新增：更新规则请求 DTO
    ├── HookRuleResponse.java                # 新增：规则响应 DTO
    └── HookExecutionResponse.java           # 新增：Hook 执行审计响应 DTO

sableos-cli/src/main/java/com/sableos/cli/
└── SableOsRuntime.java                      # 修改：显式注册 HookRuleStore / HookExecutionAuditor Bean（与现有 Jpa*Store 保持一致）

sableos-boot/src/main/java/com/sableos/boot/
└── hook/
    ├── HookBootProperties.java              # 新增：@ConfigurationProperties("sableos.hooks")
    └── HookConfiguration.java               # 新增：装配 HookNotifyDispatcher、HookContextProjector、LifecycleHookEngine（不注册 TaskDecorator）

sableos-core/src/test/java/com/sableos/core/hook/
├── PreToolHookPipelineTest.java             # 新增：TC-029-01（顺序、允许/拒绝/超时/缺失决定、fail-closed）
├── PreToolReCheckConcurrencyTest.java       # 新增：TC-029-02（门闩暂停期间撤权与 022 目标版本变化复检）
├── PostAndRunEndHookIsolationTest.java      # 新增：TC-029-03（工具成功/失败 + 后置超时隔离 + 唯一终态 + 健康兄弟完成）
└── HookSanitizationAndDedupTest.java        # 新增：TC-029-04（假凭据/不可见字段/CRLF 净化 + eventId 去重 + PREFLIGHT 模拟/跳过）

sableos-storage/src/test/java/com/sableos/storage/hook/
└── JpaHookPersistenceAndDedupTest.java      # 新增：V17 迁移、CRUD 与并发 UNIQUE (hook_id, event_id) 去重测试

sableos-tool/src/test/java/com/sableos/tool/notify/
└── SandboxCheckedHookNotifyDispatcherTest.java  # 新增：InOrder 验证先 Sandbox.enforce 后 adapter.send，违规零请求

sableos-web/src/test/java/com/sableos/web/api/
└── HookApiControllerTest.java               # 新增：管理端 CRUD、401/403 鉴权、参数校验 400、5 字段 ApiResponse 契约测试
```

**Structure Decision**: 严格沿用现有 9 模块结构与依赖倒置原则。`sableos-core` 承载全部 Hook 模型、投影净化、超时编排与 6 步管道逻辑（零反向依赖，可纯单测）；`sableos-tool` 仅提供受 `WhitelistSandbox` 保护的 `HookNotifyDispatcher` 实现；`sableos-storage` 承载 Flyway `V17` 与 JPA 适配器；`sableos-web` 只做鉴权与参数薄门面；`sableos-boot` / `sableos-cli` 完成装配且不触碰 `ObservabilityConfig` 的唯一 `TaskDecorator`。

## Complexity Tracking

*无违反宪章原则的设计项。下表仅记录一项跨模块依赖倒置的显式边界说明，以便评审核对。*

| Design Choice | Why Needed | Simpler Alternative Rejected Because |
| --- | --- | --- |
| 在 `sableos-core` 定义 `HookNotifyDispatcher` 接口，在 `sableos-tool` 实现 `SandboxCheckedHookNotifyDispatcher` | `ArchitectureTest` 禁止 `com.sableos.core..` 依赖 `com.sableos.tool..`（含 `Sandbox` 与 `NotifyChannelAdapter`），而 `NOTIFY_CHANNEL` Hook 必须复用既有 `WhitelistSandbox` 与 `WebhookNotifyAdapter` | 在 `core` 内直接发 HTTP 会绕开 `WhitelistSandbox`（违反宪法 VII 与重定向禁用红线）；把整个 `LifecycleHookEngine` 移进 `sableos-tool` 会导致 `ToolExecutor` 与 `RunCoordinator` 无法在 `core` 内直接编排或引入循环依赖 |
