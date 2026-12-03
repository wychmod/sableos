# Implementation Plan: 受控子 Agent 委派

**Branch**: `023-controlled-agent-delegation` | **Date**: 2026-12-03 | **Spec**: [spec.md](./spec.md)

**Input**: Feature specification from `/specs/023-controlled-agent-delegation/spec.md`

## Summary

在 SableOS 既有运行、会话、工具授权与交互底座之上，交付**受控、可审计、权限收窄的子 Agent 委派能力**。

- **首版交付范围（v1 基线）**：聚焦**同一业务 Agent 的只读同步委派**，强制限制为 **1 层子工单深度**（`depth = 1`，子运行剥离再委派权）。主 Agent 通过内置工具 `delegate_task` 派发工单并由 `query_work_order` 查询进度；每次合法派发生成稳定 `workOrderId`、独立子会话（经 `SessionManager.sessionId` 单点生成）、独立子运行（关联 `runs.parent_run_id`）及严格收窄的三方交集工具权限；主会话仅保留工单引用、状态与结果摘要，不复制子会话历史，审计经子 `runId` 逐项对账且零串账。
- **渐进扩展条件门禁（Incremental Gates）**：数据结构与契约一次性前向预留，但以下三项能力默认关闭、仅在满足前置条件并显式开启开关后生效：
  1. **跨业务 Agent 委派（FR-006）**：需开启 `sableos.delegation.cross-agent-enabled=true`，且父 Agent 的 `AGENT.md` frontmatter `delegation.allowed_targets` 显式授权目标 Agent、最小可传递数据字段白名单与允许委派工具集；目标 Agent 保持独立会话与 `agents/<target>/MEMORY.md` 记忆归属。
  2. **异步工单（FR-004）**：需开启 `sableos.delegation.async-enabled=true` 且单张工单显式指定独立预算 `asyncBudgetMs`；父运行终结后以子运行真实终态为准，结果摘要通过主会话串行化通道追加。
  3. **并行写入（FR-004 / 衔接 025）**：必须以 `025-safe-file-changes` 交付 `TaskWorkspace`（独立任务工作目录 + 沙箱边界绑定）为硬前置，并开启 `sableos.delegation.parallel-write-enabled=true`；未满足条件时，所有委派工单的有效工具集硬性过滤为已验证的 `SideEffectClass.READ_ONLY` 工具，任何写工具/外部通知/未知副作用工具一律拒斥并落 `DENIED` 审计。

技术路径：在 `sableos-core` 新增 `com.sableos.core.delegation` 契约与编排核心（`WorkOrder`、`DelegationGrant`、`WorkOrderStore`、`DelegationService`、`DelegationQuotaManager`），扩展 `Profile` 增加向后兼容的 `DelegationConfig`；在 `sableos-storage` 通过 Flyway `V12__work_orders.sql` 双轨落地 `work_orders` 表与 `JpaWorkOrderStore`；在 `sableos-tool` 新增 `DelegationTools`（`delegate_task` / `query_work_order`）并登记 `ToolSandboxWiringTest` 定点豁免；在 `sableos-web` 新增薄门面 `WorkOrderApiController` 暴露 4 个查询/审计/取消端点并复用 018 鉴权与 022 父会话互动路由；装配收口在 `sableos-boot`。

## Technical Context

**Language/Version**: JDK 21（`maven.compiler.release=21`），虚拟线程处理并发子运行；受限于项目接入的 PMD 6.55（`targetJdk=17`），源码与测试**禁止使用 Java 18–21 专属语法**（如 record patterns、pattern matching for `switch`），允许 Java 17 的 `record` 与 `sealed`。

**Primary Dependencies**: Spring Boot `3.5.16`（OSS 终版，本特性不触发 Boot 4 升级）、Spring AI `1.1.8` / Spring AI Alibaba `1.1.2.4-security-fix`（只用 Provider 抽象、协议转换与 `@Tool` schema 生成，禁用自动 tool 执行）、Spring Data JPA + Flyway、SnakeYAML（已有，用于解析 `AGENT.md` frontmatter `delegation` 段）、SQLite JDBC `3.53.4.0`、PostgreSQL `42.7.12`、springdoc `2.8.17` / swagger-ui `5.32.13`。无新增第三方依赖。

**Storage**:
- 新增 Flyway 双轨迁移 **`V12__work_orders.sql`**（同时提供 `sableos-storage/src/main/resources/db/migration/sqlite/V12__work_orders.sql` 与 `postgresql/V12__work_orders.sql`），新建 `work_orders` 表，含唯一约束 `UNIQUE (parent_run_id, idempotency_key)` 与 `UNIQUE (child_run_id)`、`UNIQUE (child_session_id)`；`ddl-auto=none`。
- 复用既有 `sessions`（V3 + V8 `owner_principal_id` / `visibility` / `history_version`）、`runs`（V8 `parent_run_id`）、`llm_calls`（V1 + V8 `run_id`）、`tool_invocations`（V2 + V8 `run_id` / `tool_call_id` / `execution_mode`）及 `run_interactions`（V11）。
- JPA 扫描仍由 `sableos-cli` 中的 `SableOsRuntime` 唯一持有（`@EnableJpaRepositories("com.sableos.storage")` / `@EntityScan("com.sableos.storage")`）。

**Testing**: JUnit 5 + AssertJ + Mockito + `MockMvcBuilders.standaloneSetup`（web 门面）+ 注入式可控 `Clock`（验证同步预算共享、022 等人暂停计时与超时收敛）+ `CountDownLatch`/虚拟线程并发门闩（验证并发配额、幂等冲突与取消传播）+ ArchUnit（`ArchitectureTest`、`ToolSandboxWiringTest`）。集成用例打 `@Tag("integration")`。

**Target Platform**: Linux / Windows / macOS 单机单实例部署（fat JAR，嵌入式 SQLite 默认档，兼容 PostgreSQL）。

**Project Type**: Maven 多模块单体应用（沿用现有 9 个模块，不新增模块）。

**Performance Goals**:
- 单张工单受理与幂等检查（不含子模型/工具调用）控制在 20 ms 以内；
- 同步委派不额外放大父运行执行时间预算（同一活跃时间段仅计一次）；
- 取消传播从父 `CancellationToken` 触发到子运行 `CancellationToken` 生效在毫秒级完成，阻断后续步骤与新工单派发。

**Constraints**:
- **`ArchitectureTest` 红线**：`com.sableos.core..` 严禁依赖任何其他 `com.sableos.*` 模块；模块切片无循环依赖；禁用 `java.util.logging`。
- **单 `TaskDecorator` 红线**：`sableos-boot` 的 `ObservabilityConfig` 保持全容器唯一 `TaskDecorator`；子运行虚拟线程派发一律通过 `RuntimeContextSnapshot` 显式捕获与恢复，严禁注册第二个 `TaskDecorator` 或使用 `InheritableThreadLocal`。
- **JDK 21 虚拟线程防钉住**：派发配额、并发槽位、状态协调、取消回调与会话写串行严禁在 `synchronized` 块内执行任何阻塞 I/O（JDBC / LLM / MCP / `await`）；统一使用 `ReentrantLock`、`Semaphore` 或无锁 CAS；且子会话锁条纹池与父会话锁条纹池按深度隔离，消除 64 条纹哈希碰撞导致的同步委派死锁。
- **单点身份与边界**：子会话 ID 只能经 `SessionManager.sessionId(...)` 拼接；禁止热点路径调用 `UUID.randomUUID()`（使用 `TraceIds` / 基于 `ThreadLocalRandom` 的 ID 生成器）。
- **Web 契约与日志卫生**：全部新增 REST 接口返回固定 5 字段 `ApiResponse`（无 `@JsonInclude(NON_NULL)`）；日志中所有外部/用户可控字符串（含 `workOrderId`、`idempotencyKey`、`targetProfile`、`taskTitle`）必须先经 `String.replaceAll("[\r\n]", "_")` 净化并通过 `SensitiveDataSanitizer` 脱敏。
- **Spring AI 只用一半**：子运行 `ReActLoop` 同样强制 `internalToolExecutionEnabled(false)`，工具执行唯一收敛于 `ToolExecutor` + 021 `ToolAuthorizationService` + 24 节 `Sandbox.enforce`。

**Scale/Scope**: 1 张新数据表（`work_orders`）、`core.delegation` 包约 12 个接口/值对象/服务类、2 个内置工具（`delegate_task` / `query_work_order`）、4 个 REST 端点、1 组 `sableos.delegation.*` 配置属性，以及与 017 / 018 / 021 / 022 / 025 的精确契约衔接。

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-check after Phase 1 design.*

### Phase 0 前置检查（Pre-Design）

| 原则 | 判定 | 依据 |
| --- | --- | --- |
| I. JDK 21 + Boot 3.x 单体 | ✅ | 锁定 JDK 21 / Boot 3.5.16，复用既有 9 模块不新增模块，虚拟线程执行受控子运行，遵守 PMD `targetJdk=17` 语法边界 |
| II. 自实现 ReAct | ✅ | 子运行仍复用 `sableos-core` 自实现的 `ReActLoop`，不引入 Spring AI Agent 抽象；迭代、预算与取消完全可控 |
| III. Spring AI 只用一半 | ✅ | 子运行与父运行共用同一 `ProviderService` 与 `ToolExecutor`，保持 `internalToolExecutionEnabled(false)`；`DelegationTools` 仅利用 `@Tool` 生成 Schema |
| IV. Provider 显式映射 | ✅ | 同 Agent 委派沿用当前 Profile 的显式 Provider 映射；跨 Agent 委派按目标 `Profile.provider()` 查显式映射表，不做类路径扫描 |
| V. Tool 单模块 + Agent 目录归 core | ✅ | `DelegationTools` 归入唯一 `sableos-tool` 模块；`Profile.DelegationConfig` 与 `AgentLoader` 解析归 `sableos-core` |
| VI. 审计 day one 落库 | ✅ | `work_orders` 经 Flyway V12 落 SQLite/PG；子运行全部模型与工具调用（含越权 `DENIED`）按子 `runId` 落 `llm_calls` / `tool_invocations` |
| VII. Sandbox 接口先行 | ⚠️ 需说明 | `DelegationTools` 为内部编排工具，无直接文件/进程/网络目标，需在 `ToolSandboxWiringTest` 登记定点豁免；但子运行内调用的任何涉外工具仍 100% 强制经过 `ToolAuthorizationService` 与 `Sandbox.enforce`。详见 Complexity Tracking |
| VIII. 范围收敛 | ✅ | 首版聚焦同 Agent 只读同步委派（1 层深度）；跨 Agent / 异步 / 并行写入走条件门禁；不引入多租户、组织级审批流、团队任务依赖图（归 024）或 OS 级进程沙箱 |
| IX. 每个 US 可演示 | ✅ | US1（只读子工单 + 重放 + 审计对账）与 US2（权限交集 + 跨 Agent 门禁 + 父会话互动转发）各有完整独立 Harness（`TC-023-01`–`TC-023-04`） |

### Phase 1 设计后复核（Post-Design）

- ✅ **Memory 与 Session 隔离未混淆**：子会话独立落 `sessions` 表，主会话仅存工单引用/状态/摘要；跨 Agent 启用时子运行通过 `ToolExecutionContext` 切换至目标 Agent 名，读写各自 `agents/<name>/MEMORY.md`，不串写记忆。
- ✅ **Tool 模块未拆分**：`DelegationTools` 仅落 `sableos-tool/src/main/java/com/sableos/tool/builtin/`，不新增模块。
- ✅ **Agent 目录仍归 core**：`AGENT.md` frontmatter `delegation` 段由 `sableos-core` 的 `AgentLoader` 解析并派生到 `Profile`，不被当成 Tool。
- ✅ **Spring AI 自动执行仍禁用**：`DelegationService` 通过 `ReActLoop` / `RunCoordinator` 驱动子运行，不开启自动工具执行。
- ✅ **全局不变量核查（H4）**：会话 ID 唯一收口于 `SessionManager.sessionId`；父子预算共享不双计；委派权与直调权在 `ToolGrant` 严格分离；跨线程上下文通过 `RuntimeContextSnapshot` 显式传播；锁按父/子深度隔离且使用 `ReentrantLock`。

**Verdict**: PASS（原则 VII 的 `ToolSandboxWiringTest` 豁免与条件门禁设计均已落入 Complexity Tracking 并具备自动测试防线）。

## Project Structure

### Documentation (this feature)

```text
specs/023-controlled-agent-delegation/
├── spec.md                       # 既有功能规格（本阶段只读）
├── plan.md                       # 本文件：实施计划与架构边界
├── research.md                   # Phase 0 设计决策 D-01..D-08
├── data-model.md                 # V12 双轨 DDL、状态机与 Profile frontmatter schema
├── quickstart.md                 # TC-023-01..04 端到端验收场景与测试命令
└── contracts/
    ├── delegation-core.md        # com.sableos.core.delegation.* 与内置工具契约
    └── work-order-api.md         # REST 端点、018 鉴权与 022 父会话互动路由契约
```

### Source Code (repository root)

```text
sableos-core/src/main/java/com/sableos/core/
├── profile/
│   └── Profile.java                             # 修改：新增 DelegationConfig / DelegationTargetRule 及向后兼容 10 参构造重载
├── agent/
│   ├── AgentLoader.java                         # 修改：解析与校验 frontmatter delegation 段
│   └── AgentService.java                        # 修改：父/子会话深度隔离条纹锁或委托子运行执行路径，防 64 条纹碰撞死锁
├── session/
│   └── SessionManager.java                      # 修改：新增 default childSessionId(...) 仅委托调用唯一单点 sessionId(...)
└── delegation/                                  # 新增包（严格零反向依赖其他 sableos-* 模块）
    ├── DelegationMode.java                      # SYNC / ASYNC
    ├── WorkOrderStatus.java                     # CREATED / RUNNING / WAITING_INPUT / COMPLETED / FAILED / TIMED_OUT / CANCELLED
    ├── DelegationGrant.java                     # 三方交集授权快照
    ├── WorkOrder.java                           # 工单领域聚合 record
    ├── WorkOrderRequest.java                    # 派工请求值对象
    ├── WorkOrderOutcome.java                    # 派工结果（含 deduplicated 与父会话摘要）
    ├── WorkOrderAuditView.java                  # 工单级子运行审计对账视图
    ├── WorkOrderStore.java                      # 持久化端口（依赖倒置）
    ├── DelegationPolicy.java                    # 深度、只读、跨 Agent、配额与防环规则
    ├── DelegationQuotaManager.java              # 并发槽位（Semaphore + ReentrantLock）与单父运行工单计数
    ├── ChildInteractionRouter.java              # 与 022 衔接：父会话呈现子运行提问/审批并绑定子 runId
    ├── DelegationConflictException.java         # 幂等键参数冲突 / 配额超限 / 深度超限等领域异常
    └── DelegationService.java                   # 委派主编排：校验 → 幂等落单 → 创建子会话/子运行 → 同步/异步执行 → 取消传播

sableos-storage/src/main/
├── java/com/sableos/storage/
│   ├── JpaSessionManager.java                   # 修改：子会话继承父 ownerPrincipalId / visibility 的创建支持（沿用 018 openOwned）
│   └── delegation/                              # 新增包（由 SableOsRuntime 的 @EntityScan/@EnableJpaRepositories 统一扫描）
│       ├── WorkOrderEntity.java                 # JPA 实体（实现 Persistable<String> 防 merge 误覆盖）
│       ├── WorkOrderRepository.java             # Spring Data JPA 仓库（含条件 CAS UPDATE）
│       └── JpaWorkOrderStore.java               # WorkOrderStore 实现（含 SQLite/PG 唯一键冲突回查）
└── resources/db/migration/
    ├── sqlite/V12__work_orders.sql              # 新增：SQLite work_orders 表与唯一索引
    └── postgresql/V12__work_orders.sql          # 新增：PostgreSQL work_orders 表与唯一索引

sableos-tool/src/main/java/com/sableos/tool/
└── builtin/
    └── DelegationTools.java                     # 新增：@Tool delegate_task 与 query_work_order

sableos-tool/src/test/java/com/sableos/tool/sandbox/
└── ToolSandboxWiringTest.java                   # 修改：为 DelegationTools 两个方法登记精确豁免与理由

sableos-web/src/main/java/com/sableos/web/
├── GlobalExceptionHandler.java                  # 修改：映射 DelegationConflictException（409/429 等）保持 5 字段信封
└── api/
    ├── WorkOrderApiController.java              # 新增：4 个工单只读/审计/取消端点（复用 018 鉴权）
    └── dto/
        ├── WorkOrderView.java                   # 新增：工单摘要与状态视图
        ├── WorkOrderListView.java               # 新增：父运行工单列表视图
        ├── WorkOrderAuditResponseView.java      # 新增：子运行审计对账视图
        └── WorkOrderCancelView.java             # 新增：幂等取消结果视图

sableos-boot/src/main/java/com/sableos/boot/
├── delegation/
│   ├── DelegationProperties.java                # 新增：@ConfigurationProperties("sableos.delegation")
│   └── DelegationConfiguration.java             # 新增：装配 JpaWorkOrderStore、DelegationQuotaManager、DelegationService
└── tool/
    └── ToolConfiguration.java                   # 修改：向 ToolRegistry 注册 DelegationTools（仅当 DelegationService 存在时）
```

**Structure Decision**: 严格遵守既有 9 模块边界与 `ArchitectureTest` 依赖倒置红线：`sableos-core` 持有全部委派领域模型、策略与存储端口接口；`sableos-storage` 负责 `V12` 双轨表与 JPA 适配；`sableos-tool` 仅提供薄注解工具门面（零业务逻辑复制）；`sableos-web` 提供薄 REST 控制器与 5 字段信封 DTO；`sableos-boot` 负责配置属性绑定与 Bean 装配，绝不新增 Maven 模块。

## Complexity Tracking

| Violation | Why Needed | Simpler Alternative Rejected Because |
| --- | --- | --- |
| `DelegationTools` 在 `ToolSandboxWiringTest` 登记豁免（原则 VII） | `delegate_task` 与 `query_work_order` 是内部运行编排/查询工具，不直接执行文件、Shell、HTTP 或外发通知，没有具体涉外目标可传给 `Sandbox.enforce`；豁免形式与既有的 `InteractionTools`、`TodoTools` 及 021 `DiscoveryTools` 完全一致 | 强行构造伪 `SandboxAction` 会污染 `WhitelistSandbox` 语义；且子运行内实际调用的任何涉外工具都会由 021 `ToolAuthorizationService` + 工具首行 `sandbox.enforce(...)` 逐次强制校验，沙箱防护零弱化 |
| 保留条件门禁开关（`cross-agent-enabled` / `async-enabled` / `parallel-write-enabled`） | PRD（FR-004 / FR-006）要求首版先落地同 Agent 只读同步委派，同时明确规定跨 Agent、异步预算与并行写入（依赖 025 `TaskWorkspace`）的条件边界与验收条目；将开关与预留字段前置到 V12 和 `DelegationPolicy` 可避免未来破坏性迁移 | 若完全不建 `mode` / `workspace_id` / `allowed_targets` 结构，后续迭代需对 SQLite 做不可逆表改写；若在 025 未落地前直接开放并行写入，则会违反 FR-004「开放并行写入前须有受沙箱约束的任务工作区」硬约束 |
| 父/子会话锁按深度分层（不共用同一 64 条纹池） | `AgentService` 对父会话使用 64 条纹 `ReentrantLock`；同步委派中若子运行在独立虚拟线程执行而父线程等待，子会话哈希有 1/64 概率撞上父会话同一条纹导致确定性偶发死锁 | 改为单一全局大锁会严重破坏不同会话并发度；改用 `synchronized` 会违反 JDK 21 虚拟线程防钉住红线 |
