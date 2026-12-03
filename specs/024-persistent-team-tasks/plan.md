# Implementation Plan: 任务清单与团队协作

**Branch**: `024-persistent-team-tasks` | **Date**: 2026-12-03 | **Spec**: [spec.md](./spec.md)

**Input**: Feature specification from `/specs/024-persistent-team-tasks/spec.md`

## Summary

把 SableOS 的任务管理从「仅存在于内存的会话待办桶（`InMemoryTodoStore`）」升级为**双层隔离、可持久恢复、可并发协作的运行时任务底座**：

1. **会话任务清单持久化（US-1，P1）**：将原 `sableos-tool` 内的清单存储抽象上提至 `sableos-core`（`com.sableos.core.task.SessionTodoStore`），在 `sableos-storage` 通过 Flyway `V13`（`session_todos` 表）实现 JPA 持久化，并在 `sableos-cli`（`SableOsRuntime`）与 `sableos-boot`（`ToolConfiguration`）完成装配替换。`todo_write` 完整保留原有参数契约、整表覆盖、空列表清空、最多 1 个 `in_progress` 校验与文本渲染格式，同时保留归档会话（017）的按权只读回看能力（`GET /api/v1/sessions/{sessionId}/todos`）。
2. **共享团队任务与对账视图（US-2，P2）**：在 `com.sableos.core.task` 建立独立于会话清单的共享任务领域模型与编排服务（`TeamTask`、`TeamTaskStatus`、`TeamTaskDependency`、`TeamTaskAuditEntry`、`TeamTaskStore`、`TeamTaskService`、`TaskScopeAuthorizer`），在 `sableos-storage` 通过 Flyway `V13` 新增 `team_tasks`、`team_task_dependencies`、`team_task_audit` 三张表。支持有向无环图（DAG）前置依赖校验（DFS 判环与未满足前置阻断）、任务级 `version` 乐观并发 CAS、基于 `team_task_audit.idempotency_key` 的幂等重试、复用 018 可信身份的对象级范围授权（`401/403`），以及关联 023 工单与 018 子运行的对账视图（`GET /api/v1/scopes/{scopeId}/tasks/reconcile`）。面向 Agent 的共享任务工具通过 `TeamTaskTools` 以独立工具名暴露，与 `todo_write` 严格隔离，绝不互相覆盖。

技术路径：全部落地在既有 9 个 Maven 模块内（零新增模块、零新增第三方依赖）；`sableos-core` 仅定义契约、领域值对象、状态机、DFS 判环与编排逻辑（严守 `ArchitectureTest` 单向依赖）；`sableos-storage` 提供 SQLite/PostgreSQL 双轨 `V13` 迁移与 JPA 实现（条件更新 CAS）；`sableos-tool` 保留 `TodoTools` 兼容层并新增独立 `TeamTaskTools`（在 `ToolSandboxWiringTest` 显式登记内部库操作豁免理由）；`sableos-web` 新增薄门面 Controller 与 409 冲突/依赖异常映射；`sableos-cli` 装配 JPA Store Bean，`sableos-boot` 装配 `TeamTaskService` 与 `ToolRegistry`。定时任务 cron 定义、执行统计与通知渠道保持原样不触碰。

## Technical Context

**Language/Version**: JDK 21（`maven.compiler.release=21`）。受阿里 P3C 挂载的 PMD 6.55（`targetJdk=17`）语法解析限制，代码禁用 Java 18–21 语法糖（如 record patterns、pattern matching `switch`）；Java 17 的 `record`、`sealed` 与经典 `switch` 表达式允许使用。

**Primary Dependencies**:
- Spring Boot `3.5.16`（EOL 过渡线，本规格不升 Boot 4）
- Spring AI `1.1.8` / Spring AI Alibaba `1.1.2.4-security-fix`（仅用于 `@Tool` / `@ToolParam` schema 生成，继续禁用自动 tool 执行）
- Spring Data JPA + Flyway（SQLite JDBC `3.53.4.0` 默认档 / PostgreSQL `42.7.12` 部署档）
- springdoc `2.8.17` / swagger-ui `5.32.13`
- 复用前序核心包：`com.sableos.core.security`（018 可信身份与对象授权）、`com.sableos.core.run`（018 运行记录只读关联）、`com.sableos.core.delegation`（023 工单只读关联）、`com.sableos.core.session`（017 会话归档与读取）
- **零新增第三方依赖**

**Storage**: Flyway 双轨迁移 **`V13__todos_and_team_tasks.sql`**（`sableos-storage/src/main/resources/db/migration/{sqlite,postgresql}/`），`ddl-auto=none`：
- `session_todos`：按 `session_id` 单行持久化会话清单 JSON 快照与条目数（原子整表覆盖、空列表清理、软归档不删除）
- `team_tasks`：共享任务主表，含稳定 `task_id`、`scope_id`、`scope_type`（`WORK_ORDER`/`TEAM`）、`work_order_id`、`child_run_id`、`session_id`、`status`、`assignee_principal_id`、`blocked_reason`、`version`（乐观锁版本号）与时间戳
- `team_task_dependencies`：有向依赖边表（`(task_id, depends_on_task_id)` 联合主键 + 同范围校验）
- `team_task_audit`：重要变更审计表（操作主体 `actor_principal_id`、动作、状态与版本前后值、`idempotency_key`、`request_fingerprint`、`trace_id`、`created_at`），含 `(scope_id, idempotency_key)` 唯一约束支撑安全重试

**Testing**: JUnit 5 + AssertJ + Mockito + `@TempDir` 真实临时 SQLite 跨重启动测试（验证重建 Spring Context / `EntityManagerFactory` 后清单恢复）+ 多线程虚拟线程并发压测（`CountDownLatch` 对齐并发不同任务更新与同任务同版本竞争）+ `MockMvc`（验证 `401/403/404/409` 与 5 字段 `ApiResponse`）+ 既有 `TodoToolsTest`、`ToolSandboxWiringTest`、`ArchitectureTest`、017/018/023 回归集。集成测试按 `@Tag("integration")` 标注并在 H5 阶段用 `-DexcludedGroups= -Dgroups=integration` 显式实跑。

**Target Platform**: Linux / Windows / macOS 单实例单二进制 fat JAR（JDK 21 虚拟线程并发）。

**Project Type**: Maven 9 模块单体应用。

**Performance Goals**:
- 单次 `todo_write` 持久化写库 P95 < 20ms（SQLite WAL 模式下单行 upsert/delete）
- 单任务乐观并发更新 / 领取 P95 < 30ms；不同任务并发更新互不阻塞、零丢写（SC-002）
- 单个协作范围（≤ 500 项任务）DFS 判环与对账视图组装 P95 < 50ms

**Constraints**:
- **`ArchitectureTest` 红线**：`com.sableos.core..` 不得依赖任何其他 `com.sableos.*` 模块；模块切片无环；禁 `java.util.logging`
- **JPA 扫描唯一归属**：`SableOsRuntime`（`sableos-cli`）仍是 `@EnableJpaRepositories("com.sableos.storage")` 与 `@EntityScan("com.sableos.storage")` 的唯一持有者，新增 JPA Store Bean 在此显式声明
- **单 `TaskDecorator` 约束**：不新增任何 `TaskDecorator` bean，继续复用 `ObservabilityConfig` 的唯一 `TraceTaskDecorator`
- **JDK 21 虚拟线程锁纪律**：绝不在 `synchronized` 块内执行 JDBC、文件或锁等待；依赖图变更串行化（防并发成环）与并发控制一律使用分条 `ReentrantLock` + 数据库条件更新 CAS
- **上下文传播纪律**：严禁 `InheritableThreadLocal`；操作主体唯一取自 018 `PrincipalContext`（可信服务端解析结果），绝不信任请求体中的裸 `userId` 或内网 IP
- **Tool 沙箱与单模块纪律**：`TodoTools` 与新增 `TeamTaskTools` 均留在唯一 `sableos-tool` 模块；`@Tool` 方法因仅访问内部数据库且由 018 身份/范围授权把关、无涉外文件/Shell/HTTP 动作，须在 `ToolSandboxWiringTest.EXEMPTIONS` 显式登记并附充分理由；继续保持 `internalToolExecutionEnabled(false)`，工具调用审计仍由 `ToolExecutor` 落 `tool_invocations`
- **信封与日志卫生**：所有 REST 端点恒返回 5 字段 `ApiResponse`（禁 `@JsonInclude(NON_NULL)`）；异常消息经 `GlobalExceptionHandler` 记录日志时保持 `String.replaceAll("[\r\n]", "_")`（通过 findsecbugs）且不泄露未授权任务内容或凭据
- **向后兼容与边界收敛**：不改 `todo_write` 参数与输出格式；不做成员间点对点聊天消息；不修改定时任务 cron 定义/执行统计及通知渠道

**Scale/Scope**: 1 个核心任务包（`com.sableos.core.task`）+ 1 个 Flyway 双轨迁移（`V13`，4 张表）+ 1 个持久化适配器包（`com.sableos.storage.task`）+ 1 组共享任务工具（`TeamTaskTools`）+ 7 个 REST 端点（`SessionTodoApiController` / `TeamTaskApiController`）；覆盖全部 4 项验收用例（`TC-024-01` ~ `TC-024-04`）及前序 H2 回归。

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-check after Phase 1 design.*

### Phase 0 前置核查（Pre-Design）

| 原则 | 判定 | 依据 |
| --- | --- | --- |
| I. JDK 21 + Boot 3.x 单体 | ✅ | 锁定 JDK 21 + Spring Boot 3.5.16，沿用既有 9 模块，不引入非 JDK 21 或超越 PMD `targetJdk=17` 的语法；虚拟线程下仅使用 `ReentrantLock` 与 SQL CAS |
| II. 自实现 ReAct | ✅ | 不触碰 `ReActLoop` 循环引擎；`todo_write` 与共享任务工具均走既有 `ReActLoop` + `ToolExecutor` 调度链 |
| III. Spring AI 只用一半 | ✅ | 仅用 `@Tool` / `@ToolParam` 生成 schema，继续强制 `internalToolExecutionEnabled(false)`，无自动 tool 执行 |
| IV. Provider 显式映射 | ✅ | 本规格不涉及 Provider 映射或模型发现 |
| V. Tool 单模块 + Agent 目录归 core | ✅ | `TodoTools` 改造与新增 `TeamTaskTools` 全部留在唯一 `sableos-tool` 模块；核心契约 `com.sableos.core.task` 落 `sableos-core`；不混淆 `AGENT.md` |
| VI. 审计 day one 落库 | ✅ | `todo_write` 与共享任务工具调用继续由 `ToolExecutor` 落 `tool_invocations`；共享任务自身所有重要变更（创建、分配、领取、状态流转、依赖调整）同步落 `team_task_audit`（含 `actor_principal_id`、`trace_id`、`created_at`），不依赖日志 |
| VII. Sandbox 接口先行 | ⚠️ 需说明 | `TodoTools`（已有豁免）与新增 `TeamTaskTools` 仅读写内部 SQLite/PostgreSQL 数据库，不触发文件、进程或外部 HTTP 动作，且受 018 身份与范围授权约束，在 `ToolSandboxWiringTest` 显式登记豁免理由。详见 Complexity Tracking |
| VIII. 范围收敛 | ⚠️ 需说明 | FR-004 要求基于 018 可信身份按工单/团队范围做对象级权限校验（查看/分配/领取/更新），但严格收敛为单实例范围授权接口与最小配置/工单归属策略，不做多租户、不做 SSO、不做成员聊天。详见 Complexity Tracking |
| IX. 每个 US 可演示 | ✅ | US-1（跨重启 SQLite 持久化、会话隔离、清空与归档查看）与 US-2（依赖阻断/判环、权限拦截、并发 CAS、幂等重试与工单对账）各具独立自动化验收（`TC-024-01` ~ `TC-024-04`） |

### Phase 1 详细设计复核（Post-Design）

| 核查项 | 复核结论 | 依据 |
| --- | --- | --- |
| Memory 是否与 Session 合并？ | ✅ 未合并 | `session_todos` 独立成表，既不混入 `sessions.messages_json` 也不混入 `memory_entries` / `MEMORY.md` |
| Tool 是否被拆成多模块？ | ✅ 未拆分 | `TodoTools` 与 `TeamTaskTools` 均位于 `sableos-tool/src/main/java/com/sableos/tool/builtin/` |
| Agent 目录是否被当成 Tool？ | ✅ 未混淆 | `ContextLoader` / `AgentLoader` 零改动 |
| 是否启用了 Spring AI 自动 tool 执行？ | ✅ 已禁用 | 未修改 `ProviderChatModelFactory` / `ToolSchemaAdapter`，保持禁用 |
| `core` 是否存在反向依赖？ | ✅ 零反向依赖 | `SessionTodoStore`、`TeamTaskStore`、`TaskScopeAuthorizer` 等全部定义在 `com.sableos.core.task`；仅依赖同级 `com.sableos.core.{security,run,delegation,session,trace}` |
| `todo_write` 与共享任务是否严格隔离？ | ✅ 严格隔离 | 分表（`session_todos` vs `team_tasks`）、分接口（`SessionTodoStore` vs `TeamTaskStore`）、分工具名（`todo_write` vs `team_task_*`），全量替换绝不影响共享任务 |
| 既有 `TodoToolsTest` 是否零回归？ | ✅ 完全兼容 | 保留 `TodoItem`、`TodoStore`、`InMemoryTodoStore` 及 `TodoTools(TodoStore)` 构造重载，原测试无需改写即可全绿 |

**Verdict**: PASS（两项受控边界说明均已落入 Complexity Tracking，符合宪章 I–IX 与 `AGENTS.md` 硬约束）。

## Project Structure

### Documentation (this feature)

```text
specs/024-persistent-team-tasks/
├── spec.md                              # 已存在（本阶段只读）
├── plan.md                              # 本文件
├── research.md                          # Phase 0 技术决策（D-01 ~ D-07）
├── data-model.md                        # Flyway V13 双轨 DDL、实体关系、状态机与校验规则
├── quickstart.md                        # TC-024-01 ~ TC-024-04 与 H2 回归验证手册
└── contracts/
    ├── task-core.md                     # com.sableos.core.task.* 领域契约与共享任务工具契约
    └── team-task-api.md                 # REST API 契约（5 字段信封、401/403/404/409、If-Match、Idempotency-Key）
```

### Source Code (repository root)

```text
sableos-core/src/main/java/com/sableos/core/task/
├── SessionTodoItem.java                 # 新增：会话待办不可变 record（content / status / activeForm + 三值校验）
├── SessionTodoStore.java                # 新增：会话清单持久化契约（replace / get，按 sessionId 隔离）
├── TaskScopeType.java                   # 新增：枚举 WORK_ORDER / TEAM
├── TeamTaskStatus.java                  # 新增：枚举 PENDING / CLAIMED / IN_PROGRESS / BLOCKED / COMPLETED / CANCELLED + 流转合法性判定
├── TaskAction.java                      # 新增：对象授权动作枚举 VIEW / CREATE / ASSIGN / CLAIM / UPDATE / ADJUST_DEPENDENCIES / RECONCILE
├── TaskScopeRole.java                   # 新增：范围角色枚举 VIEWER / MEMBER / LEAD
├── TeamTask.java                        # 新增：共享任务不可变领域视图 record（含 version / workOrderId / childRunId / blockedReason）
├── TeamTaskDependency.java              # 新增：任务有向依赖边 record（taskId -> dependsOnTaskId）
├── TeamTaskAuditEntry.java              # 新增：重要变更审计 record（actorPrincipalId / action / fromStatus / toStatus / versions / idempotencyKey / traceId / createdAt）
├── TaskMutationResult.java              # 新增：变更结果封装 record（task / idempotentReplay）
├── TeamTaskReconcileView.java           # 新增：对账视图聚合 record（任务、未满足依赖、有效阻塞原因、审计列表、023 工单与 018 子运行摘要）
├── TeamTaskStore.java                   # 新增：core 持久化契约（CRUD、条件版本 CAS、依赖边读写、审计与幂等键查存）
├── TaskScopeAuthorizer.java             # 新增：基于 018 Principal 的范围级对象授权契约（401/403 边界）
├── TaskScopeMembershipResolver.java     # 新增：范围成员角色解析契约（支持配置绑定 + 023 工单归属继承）
├── DefaultTaskScopeAuthorizer.java      # 新增：TaskScopeAuthorizer 默认实现（复用 AccessAuthorizer.requireAuthenticated）
├── TaskConflictException.java           # 新增：版本冲突 / 幂等键指纹不匹配异常（→ HTTP 409）
├── TaskDependencyException.java         # 新增：循环依赖 / 未满足前置依赖 / 非法状态流转 / 跨范围依赖异常（→ HTTP 409）
├── TaskNotFoundException.java           # 新增：共享任务不存在异常（→ HTTP 404）
├── TeamTaskDagValidator.java            # 新增：基于三色 DFS 的依赖图判环与前置满足度校验器
└── TeamTaskService.java                 # 新增：共享任务核心编排（权限检查、幂等重试、分条锁防并发成环、CAS 更新、审计落库、对账聚合）

sableos-storage/src/main/
├── resources/db/migration/
│   ├── sqlite/V13__todos_and_team_tasks.sql       # 新增：SQLite 4 张表与索引（session_todos / team_tasks / team_task_dependencies / team_task_audit）
│   └── postgresql/V13__todos_and_team_tasks.sql   # 新增：PostgreSQL 等价 DDL
└── java/com/sableos/storage/task/
    ├── SessionTodoEntity.java           # 新增：session_todos JPA 实体（Persistable<String>）
    ├── SessionTodoRepository.java       # 新增：Spring Data JPA Repository
    ├── JpaSessionTodoStore.java         # 新增：SessionTodoStore 的 JPA 实现（整表 upsert / 空列表删除）
    ├── TeamTaskEntity.java              # 新增：team_tasks JPA 实体（Persistable<String>）
    ├── TeamTaskRepository.java          # 新增：含条件 version CAS @Modifying UPDATE SQL 与按 scopeId 查询
    ├── TeamTaskDependencyId.java        # 新增：复合主键类 (taskId, dependsOnTaskId)
    ├── TeamTaskDependencyEntity.java    # 新增：team_task_dependencies JPA 实体
    ├── TeamTaskDependencyRepository.java # 新增：按 taskId / scopeId 批量读写依赖边
    ├── TeamTaskAuditEntity.java         # 新增：team_task_audit JPA 实体
    ├── TeamTaskAuditRepository.java     # 新增：按 taskId / scopeId / (scopeId, idempotencyKey) 查询
    └── JpaTeamTaskStore.java            # 新增：TeamTaskStore 的 JPA 事务实现

sableos-tool/src/main/java/com/sableos/tool/builtin/
├── TodoItem.java                        # 保持兼容：保留公开 record 与常量，提供与 SessionTodoItem 的互转方法
├── TodoStore.java                       # 保持兼容：保留接口，供 TodoToolsTest 与既有调用方无缝复用
├── InMemoryTodoStore.java               # 保持兼容：保留内存实现，供单测与无库场景复用
├── TodoTools.java                       # 修改：新增接收 core SessionTodoStore 的构造重载（保留 TodoStore 构造兼容），参数/校验/渲染 100% 不变
└── TeamTaskTools.java                   # 新增：独立于 todo_write 的共享任务 @Tool 集合（team_task_list / team_task_create / team_task_claim / team_task_update）

sableos-tool/src/test/java/com/sableos/tool/sandbox/
└── ToolSandboxWiringTest.java           # 修改：更新 TodoTools.todoWrite 豁免说明，并登记 TeamTaskTools 各 @Tool 方法的内部库操作豁免理由

sableos-web/src/main/java/com/sableos/web/
├── GlobalExceptionHandler.java          # 修改：映射 TaskConflictException(409)、TaskDependencyException(409)、TaskNotFoundException(404)（复用 018 的 401/403）
└── api/
    ├── SessionTodoApiController.java    # 新增：GET /api/v1/sessions/{sessionId}/todos（含归档会话按权查看）
    ├── TeamTaskApiController.java       # 新增：POST/GET /api/v1/scopes/{scopeId}/tasks、GET/PATCH /api/v1/tasks/{taskId}、POST /api/v1/tasks/{taskId}/claim、GET /api/v1/scopes/{scopeId}/tasks/reconcile
    └── dto/
        ├── SessionTodoView.java         # 新增：会话清单响应 DTO
        ├── CreateTeamTaskRequest.java   # 新增：创建共享任务请求 DTO
        ├── UpdateTeamTaskRequest.java   # 新增：更新共享任务请求 DTO（含 expectedVersion / dependsOnTaskIds / blockedReason 等）
        ├── ClaimTeamTaskRequest.java    # 新增：领取共享任务请求 DTO（含 expectedVersion / startImmediately）
        ├── TeamTaskView.java            # 新增：共享任务详情 DTO（含 version / unmetDependencies / effectiveBlocked）
        ├── TeamTaskAuditView.java       # 新增：任务审计记录 DTO
        └── TeamTaskReconcileResponse.java # 新增：对账视图响应 DTO（含任务、依赖、阻塞、审计、关联工单与子运行）

sableos-cli/src/main/java/com/sableos/cli/
└── SableOsRuntime.java                  # 修改：显式声明 SessionTodoStore（JpaSessionTodoStore）与 TeamTaskStore（JpaTeamTaskStore）Bean（保持 JPA 扫描唯一归属）

sableos-boot/src/main/java/com/sableos/boot/
├── task/
│   ├── TaskScopeProperties.java         # 新增：sableos.tasks.scopes.*（范围成员与角色配置）
│   └── TaskConfiguration.java           # 新增：装配 TaskScopeMembershipResolver、TaskScopeAuthorizer、TeamTaskService（含可注入 Clock、可选 WorkOrderStore/RunStore）
└── tool/
    └── ToolConfiguration.java           # 修改：TodoTools 注入 SessionTodoStore（默认回退 InMemoryTodoStore 仅限无 storage 测试上下文），并按需注册 TeamTaskTools

# 测试文件落点
sableos-core/src/test/java/com/sableos/core/task/
├── TeamTaskDagValidatorTest.java        # 新增：自环、二元环、多元环、合法 DAG、前置满足度与失败原因提取单测
└── TeamTaskServiceTest.java             # 新增：权限矩阵、状态流转、依赖阻断、CAS 冲突、幂等重试与对账单测
sableos-storage/src/test/java/com/sableos/storage/task/
├── JpaSessionTodoStoreTest.java         # 新增：TC-024-01 SQLite 跨重启持久化、隔离、空列表清空、归档会话保留
└── JpaTeamTaskStoreTest.java            # 新增：Flyway V13 校验、条件 CAS 并发测试、幂等键唯一约束、依赖与审计读写
sableos-tool/src/test/java/com/sableos/tool/builtin/
├── TodoToolsTest.java                   # 回归：既有测试零修改全绿
└── TeamTaskToolsTest.java               # 新增：共享任务工具与 todo_write 严格隔离测试
sableos-web/src/test/java/com/sableos/web/api/
├── SessionTodoApiControllerTest.java    # 新增：归档会话读取、401/403/404 校验
└── TeamTaskApiControllerTest.java       # 新增：TC-024-02/03/04 API 端到端行为、If-Match/ETag、Idempotency-Key、对账响应
sableos-boot/src/test/java/com/sableos/boot/task/
└── PersistentTeamTasksIntegrationTest.java # 新增（@Tag("integration")）：临时 SQLite 真库 + 全量 4 条验收用例 TC-024-01 ~ TC-024-04
```

## Complexity Tracking

| 偏离/边界点 | 为什么需要 | 拒绝的更简方案及原因 |
| --- | --- | --- |
| 原则 VII：`TeamTaskTools` 与 `TodoTools` 在 `ToolSandboxWiringTest` 登记豁免（不调用 `Sandbox.enforce`） | `Sandbox` 的三个动作域为 `FILE_ACCESS` / `SHELL_EXEC` / `HTTP_REQUEST`（涉外白名单）。任务工具仅读写内部关系库，没有路径、命令或 URL 可交由白名单校验；其安全边界由 018 `PrincipalContext` + `TaskScopeAuthorizer` 强制把关，执行审计仍经 `ToolExecutor` 落 `tool_invocations` | 为内部表访问强行扩展 `SandboxAction` 类型会污染沙箱语义、破坏既有白名单模型并扩大无关测试面 |
| 原则 VIII：引入 `TaskScopeAuthorizer` 与范围角色配置（`VIEWER`/`MEMBER`/`LEAD`） | `spec.md` FR-004 明确要求服务端按任务所属工单或团队验证查看、分配、领取及更新权限，并在 `TC-024-02` 必验「无写权限成员 B」「非团队成员 C」「未认证调用方」三种拒绝场景 | 仅靠「是否认证」无法区分 B（只读成员）、C（非成员）与 A（有分派权负责人）；同时坚决不引入多租户组织树或 SSO，收敛在单实例范围映射接口 |
| `GlobalExceptionHandler` 新增 3 个领域异常映射（`404`/`409`） | 共享任务的并发版本冲突、成环/未满足前置依赖与任务不存在需向调用方返回机器可判的 `409`/`404` 状态码及可读原因，且严格沿用 5 字段 `ApiResponse`（不新增 HTTP 状态码种类，404/409 均在核心既有状态码集合内） | 全部抛出 `IllegalArgumentException`（400）会混淆参数错误与乐观锁版本冲突（409），导致客户端无法自动识别可重试冲突 |
