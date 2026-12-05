# 验收报告 — 任务清单与团队协作（024-persistent-team-tasks）

**Feature**: `024-persistent-team-tasks` · **验收日期**: 2026-12-05 · **分支**: `024-persistent-team-tasks`

**结论**：**全部必验用例实跑通过，H0–H6 有据可查。** `mvn -B clean verify` 全绿（**1052 项测试，0 失败 0 错误 0 跳过**，10 个模块 SpotBugs `BugInstance size is 0`）。

## H0 开工与依赖

| 核对项 | 结论 |
| --- | --- |
| PRD / 技术方案 / 宪章 | 已读 `docs/DemandAnalysis.md`（阶段一待办第 7 项）、`docs/TechnicalSolution.md`、`AGENTS.md` 第 5 章、`.specify/memory/constitution.md` v1.0.1 |
| 前序规格 | 017 会话归档与隔离（基线）、018 运行记录与可信身份、021 工具授权、022 交互、023 工单 —— 均已验收 |
| 实际依赖 | core `security`（`Principal` / `PrincipalContext` / `AccessAuthorizer` / `SessionAction`）、core `run`（`RunStore` 只读）、core `delegation`（`WorkOrderStore` 只读）、core `session`（`SessionManager`）、core `trace`（`TraceContext`）、`ToolRegistry` / `ToolAttributes` |
| 交付范围 | US-1 会话清单持久化（P1）+ US-2 共享团队任务与对账（P2）；Flyway **V13**；零新增模块、零新增第三方依赖 |
| 明确不做 | 成员间点对点消息（按 FR-006「成员消息可独立扩展」留待独立规格）、定时任务 cron 与通知渠道（零改动）、多租户与 SSO |

## H1 设计保真

对照 `spec.md` / `plan.md` / `data-model.md` / `contracts/` 逐项核对交付入口、配置与契约：

| 契约 | 落地 |
| --- | --- |
| `SessionTodoItem` / `SessionTodoStore` | `sableos-core/.../task/SessionTodoItem.java`、`SessionTodoStore.java` |
| 共享任务值对象与枚举 | `TaskScopeType` / `TeamTaskStatus` / `TaskAction` / `TaskScopeRole` / `TeamTask` / `TeamTaskDependency` / `TeamTaskAuditEntry` / `TaskMutationResult` / `TeamTaskReconcileView` |
| 端口与授权 | `TeamTaskStore` / `TaskScopeMembershipResolver` / `TaskScopeAuthorizer` / `DefaultTaskScopeAuthorizer` |
| 编排 | `TeamTaskService` + `DefaultTeamTaskServiceImpl`；`TeamTaskDagValidator`（三色 DFS）；`TeamTaskIds`；`TaskFingerprint` |
| 异常 | `TaskNotFoundException`(404) / `TaskConflictException`(409) / `TaskDependencyException`(409) |
| Flyway V13 双轨 | `db/migration/{sqlite,postgresql}/V13__todos_and_team_tasks.sql`（4 张表） |
| 存储适配 | `com.sableos.storage.task`：`SessionTodoEntity` / `TeamTaskEntity` / `TeamTaskDependencyEntity`(+`TeamTaskDependencyId`) / `TeamTaskAuditEntity` + 三仓储 + `JpaSessionTodoStore` / `JpaTeamTaskStore` |
| 工具 | `TodoTools`（新增 `SessionTodoStore` 构造，`@Tool` 名 / 参数 / 校验 / 渲染零变化）+ `TeamTaskTools`（4 个工具） |
| REST | `SessionTodoApiController`（1 端点）+ `TeamTaskApiController`（6 端点）+ 7 个 DTO；`GlobalExceptionHandler` 新增 3 个映射 |
| 装配 | `SableOsRuntime` 显式声明 `SessionTodoStore` / `TeamTaskStore`；boot 新增 `TaskScopeProperties`（`sableos.tasks.scopes.*`）+ `TaskConfiguration`；`ToolConfiguration` 改注入持久化清单存储并注册 `TeamTaskTools` |

**规格同步（两处，均已回写契约文档）**：

1. `TaskAction` 增加 `CANCEL`（7 → 8 项）：`data-model.md` 要求「取消仅 `LEAD`」，但原契约枚举没有能表达「必须 LEAD」的动作，因此新增该值并在 `DefaultTaskScopeAuthorizer` 里映射到 `LEAD`。
2. `TeamTaskStore.create` / `compareAndUpdate` 返回类型从 `TeamTask` / `Optional<TeamTask>` 改为 `CreateResult` / `UpdateResult`（各带 `conflictingAudit`）：`research.md` D-05 要求「并发同键落败方捕获唯一约束冲突后回查已落库审计行，再按指纹判定重放或冲突」，但 core 不能依赖 Spring 异常类型，必须由存储层把既有审计行回传给服务层。

## H2 跨功能回归

| 回归面 | 证据 |
| --- | --- |
| 既有 `TodoToolsTest` | 6 项全绿，**未改一行**（`TodoStore` 构造保留，`TodoStoreSessionAdapter` 适配） |
| 017 归档与会话隔离 | `JpaSessionManagerTest` / `SessionApiControllerTest` / `SessionConcurrencyTest` 全绿；新增「归档会话清单仍可按权回看」用例 |
| 023 工单 | `JpaWorkOrderStoreTest` / `WorkOrderApiControllerTest` / `DefaultDelegationServiceTest` / `DelegationToolsTest` 等全绿 |
| 021 工具治理 | `ToolSandboxWiringTest`（豁免表新增 4 条并把 `MIN_EXPECTED_TOOL_METHODS` 15 → 19）、`ToolAttributesClassificationTest` 全绿 |
| 018 运行与身份 | `RunCoordinatorTest` / `AccessAuthorizerTest` 等全绿；本规格只用 `RunStore` 只读接口 |
| 定时任务 | `AgentSchedulerTest` / `AgentSchedulerRegisterTest` 全绿；cron 定义与执行统计零改动 |
| 架构红线 | `ArchitectureTest` 全绿（`com.sableos.core..` 零反向依赖） |

## H3 依赖核实

**无新增第三方依赖**（`git diff pom.xml` 为空）。锁版本下核对过的现有 API：

- Spring Data JPA `@Modifying(clearAutomatically = true, flushAutomatically = true) @Query` 条件 UPDATE：返回受影响行数，用于版本 CAS（与 023 `WorkOrderRepository` 同范式）。
- `TransactionTemplate.execute(...)` 显式事务：幂等键唯一索引冲突时必须先整体回滚再回查，与 `JpaWorkOrderStore.createOrGetExisting`（不包外层 `@Transactional`）同范式。
- Spring Boot `Binder` 对 `sableos.tasks.scopes.<scopeId>.members.<principalId>` 的 JavaBean 绑定：由 `PersistentTeamTasksIntegrationTest` 实跑证明生效。
- SQLite `UNIQUE (scope_id, idempotency_key)` 允许多个 NULL（幂等键可空）：`JpaTeamTaskStoreTest.duplicateIdempotencyKeyReturnsConflictingAudit` 实跑证明。

## H4 全局不变量

| 不变量（`AGENTS.md` §5） | 本规格落实 |
| --- | --- |
| 自实现 ReAct、Spring AI 只用一半 | 不触碰 `ReActLoop`；`internalToolExecutionEnabled(false)` 不变；工具仍由 `ToolExecutor` 调度 |
| Provider 显式映射 | 不涉及 |
| Tool 单模块 | `TodoTools` 与 `TeamTaskTools` 都在唯一 `sableos-tool` 模块 |
| 审计 day one 落库 | 工具调用仍由 `ToolExecutor` 落 `tool_invocations`；共享任务所有重要变更（`CREATED` / `ASSIGNED` / `CLAIMED` / `UPDATED` / `STATUS_CHANGED` / `DEPENDENCIES_UPDATED` / `CANCELLED`）落 `team_task_audit`，含 `actor_principal_id` / `trace_id` / `created_at` / `from_version`→`to_version` |
| `synchronized` 内禁阻塞 | 依赖图变更串行化一律用按 `scopeId` 分条的 `ReentrantLock`（64 条）；不涉及依赖的更新完全不取范围锁 |
| 禁 `InheritableThreadLocal` / 唯一 `TaskDecorator` | 未新增任何 `TaskDecorator`；主体唯一取自 `PrincipalContext` |
| 禁 `UUID.randomUUID()` | `TeamTaskIds` 用 `ThreadLocalRandom` 生成 `tsk_` + 24 位 hex，并带方法级 `PREDICTABLE_RANDOM` 定点抑制与理由 |
| 表结构唯一权威是 Flyway 双轨 | V13 双轨脚本 + `ddl-auto=none` |
| 5 字段信封 | 全部端点恒返回 `code`/`message`/`data`/`timestamp`/`traceId`；`traceId` 为 null 时也输出 |
| CRLF 净化 | 日志只打服务端生成的 `taskId` / 原因码 / 版本号；异常消息不含调用方输入（前置任务的标题与阻塞原因不进异常，只进结构化对账视图） |
| 会话清单与共享任务分别保存 | `session_todos` 与 `team_tasks`/`team_task_dependencies`/`team_task_audit` 物理隔离；`todo_write` 只读写 `session_todos`，`team_task_*` 只按单项 `taskId` 读写共享任务，绝不整表覆盖 |
| 成员授权与并发变更可对账 | 018 身份 + 范围角色矩阵（`VIEWER`/`MEMBER`/`LEAD`）+ 归属人边界；任务级 `version` 条件 CAS；`(scope_id, idempotency_key)` 唯一索引 |

## H5 实现质量

每个可由机器判定的必验断言都有纳入门禁的自动化测试（无人工复验项）。门禁命令：

```bash
mvn -B spotless:apply
mvn -B clean verify -Dowasp.skip=true
```

实跑结果：**BUILD SUCCESS，10 个模块全绿，1052 项测试**（0 失败 / 0 错误 / 0 跳过），Spotless / Checkstyle / PMD（8 个 `ali-*` ruleset）/ SpotBugs+findsecbugs 全部 `BugInstance size is 0`。本规格没有新增 `@Tag("integration")` 用例，默认构建即覆盖全部必验断言。独立 OWASP Dependency-Check job 由 CI 强制执行（本地按 `AGENTS.md` §5.3 结论默认 `-Dowasp.skip=true`）。

## H6 验收与留证

### 必验用例证据

| 用例 | 断言 | 测试类 / 方法 |
| --- | --- | --- |
| TC-024-01 | 写入 A、B 两会话后**重启**（两个独立 Spring 上下文指向同一临时 SQLite），各自清单完整恢复且隔离 | `JpaSessionTodoStoreTest.restartRestoresBothSessionsIsolated` |
| TC-024-01 | 空列表只清空当前会话，另一会话不受影响 | `JpaSessionTodoStoreTest.emptyListClearsOnlyCurrentSession` |
| TC-024-01 | 整表覆盖语义 + `item_count` / `items_json` 同步刷新 | `JpaSessionTodoStoreTest.replaceOverwritesWholeList` |
| TC-024-01 | 从未写入的会话返回不可变空列表，不新建行 | `JpaSessionTodoStoreTest.unknownSessionReturnsEmpty` |
| TC-024-01 | 旧 `todo_write` 调用零改动继续工作 | `TodoToolsTest`（6 项，未改一行） |
| TC-024-01 | HTTP：200 + 5 字段信封 + 条目结构一致；空清单 200 空数组；归档会话仍可按权回看；401 优先于 404；非属主 403 且响应体零任务内容；会话不存在 404 | `SessionTodoApiControllerTest`（6 项） |
| TC-024-01 | 整机：会话清单经 HTTP 往返；未认证 401 | `PersistentTeamTasksIntegrationTest.sessionTodosRoundTripThroughHttp` / `sessionTodosRequireAuthentication` |
| TC-024-02 | 未满足前置禁止进入执行，异常点名每个未完成前置与状态 | `DefaultTeamTaskServiceImplTest.startBeforePrerequisiteCompletedIsRejected` |
| TC-024-02 | 成环被拒且原依赖边完全不变、版本不前进 | `DefaultTeamTaskServiceImplTest.cycleIsRejectedAndDependenciesUnchanged` |
| TC-024-02 | 权限矩阵：非成员 403、未认证 401、只读成员不能写、成员不能创建 / 取消 | `DefaultTeamTaskServiceImplTest.permissionMatrixIsEnforced` |
| TC-024-02 | 前置完成后获准成员可领取并启动，`taskId` 稳定、版本递增 | `DefaultTeamTaskServiceImplTest.afterPrerequisiteCompletedClaimAndStartSucceed` |
| TC-024-02 | 已指定负责人的任务只能由该负责人或 `LEAD` 领取 | `DefaultTeamTaskServiceImplTest.assignedTaskCanOnlyBeClaimedByAssigneeOrLead` |
| TC-024-02 | 终态不可逆 | `DefaultTeamTaskServiceImplTest.terminalStatesAreIrreversible` |
| TC-024-02 | 进入 `BLOCKED` 必须带阻塞原因；自依赖 / 跨范围 / 不存在前置被拒 | `blockedRequiresReason` / `invalidDependencyEdgesAreRejected` |
| TC-024-02 | 判环器本身：两节点环、三节点环、精确环路径、null / 空边集安全、未满足前置提取、描述不反射调用方内容 | `TeamTaskDagValidatorTest`（6 项） |
| TC-024-02 | HTTP：409 依赖阻断消息点名前置、403 零内容、409 + 最新 `ETag` | `TeamTaskApiControllerTest.dependencyViolationsReturn409` / `authAndNotFoundMapping` / `versionConflictReturns409WithLatestEtag` |
| TC-024-02 | 整机：创建 → 领取 → 依赖阻断 → 越权 → 过期版本 → 前置完成后启动 → 对账 全链路 | `PersistentTeamTasksIntegrationTest.teamTaskHttpFlowCoversDependenciesPermissionsAndReconcile` |
| TC-024-03 | 不同任务并发更新零丢写（真 SQLite WAL + `busy_timeout`，两虚拟线程同时写不同行） | `JpaTeamTaskStoreTest.concurrentUpdatesOnDifferentTasksBothSurvive` |
| TC-024-03 | 同一任务同版本并发，恰好一方成功、另一方 CAS 未命中 | `JpaTeamTaskStoreTest.concurrentUpdatesOnSameVersionExactlyOneWins` |
| TC-024-03 | 不同任务并发更新零丢写（服务层 + 授权） | `DefaultTeamTaskServiceImplTest.concurrentUpdatesOnDifferentTasksBothSurvive` |
| TC-024-03 | 同一任务同版本并发：恰好 1 成功 + 1 个 `TaskConflictException` | `DefaultTeamTaskServiceImplTest.concurrentUpdatesOnSameVersionExactlyOneWins` |
| TC-024-03 | 过期期望版本立即 409，异常带期望版本与当前最新版本 | `DefaultTeamTaskServiceImplTest.staleExpectedVersionIsRejectedWithCurrentVersion` |
| TC-024-03 | 依赖替换与任务更新同事务：CAS 未命中时不脏写依赖边 | `JpaTeamTaskStoreTest.compareAndUpdateReplacesDependenciesAtomically` |
| TC-024-03 | `todo_write` 全量覆盖与清空对共享任务零副作用，反之亦然 | `TeamTaskToolsTest.sessionTodoAndTeamTasksAreStrictlyIsolated` |
| TC-024-04 | 同 `Idempotency-Key` 重试：零重复任务、零重复审计、`idempotentReplay=true` | `DefaultTeamTaskServiceImplTest.idempotentRetryProducesNoDuplicateStateOrAudit` |
| TC-024-04 | 同键异参 → 409 `IDEMPOTENCY_KEY_CONFLICT` | `DefaultTeamTaskServiceImplTest.idempotencyKeyReusedForDifferentPayloadConflicts` |
| TC-024-04 | 唯一索引并发落败方回查既有审计行（存储层） | `JpaTeamTaskStoreTest.duplicateIdempotencyKeyReturnsConflictingAudit` |
| TC-024-04 | 对账视图给出负责人、进度、阻塞原因、未满足前置、真实操作者与时间 | `DefaultTeamTaskServiceImplTest.reconcileViewExposesProgressBlockersAndAudit` |
| TC-024-04 | 审计按时间与流水号严格升序，动作集合完整 | `DefaultTeamTaskServiceImplTest.auditStreamIsOrderedAndComplete` |
| TC-024-04 | 失权后历史审计仍可由范围内成员追溯 | `DefaultTeamTaskServiceImplTest.auditRemainsTraceableAfterPermissionChange` |
| TC-024-04 | 整机：同幂等键经 HTTP 重试零重复任务 | `PersistentTeamTasksIntegrationTest.idempotentCreateOverHttpProducesNoDuplicate` |
| TC-024-04 | 工具层缺可信主体一律拒绝，绝不回退匿名 | `TeamTaskToolsTest.missingPrincipalIsRejected` / `anonymousPrincipalIsRejected` |
| TC-024-02 | 取消 / 指派 / 调整依赖仅 `LEAD`——负责人本人（`MEMBER`）三项全部 403，同批动作 `LEAD` 放行 | `DefaultTeamTaskServiceImplTest.cancelAssignAndDependencyAdjustAreLeadOnly` |
| TC-024-02 | 范围类型一致性：`WORK_ORDER` 必须指向真实工单、`TEAM` 不得带 `workOrderId`、同范围不得混类型 | `DefaultTeamTaskServiceImplTest.scopeTypeMustMatchTheRealScope` / `PersistentTeamTasksIntegrationTest.workOrderScopeWithoutRealWorkOrderIsRejected` |
| TC-024-02 | 关联子运行必须归属本人或范围 `LEAD`；`MEMBER` 挂他人 / 不存在的运行 403，任务状态与版本不变 | `DefaultTeamTaskServiceImplTest.childRunMustBelongToActorOrLead` |
| TC-024-02 | 离开 `BLOCKED` 后阻塞原因不残留，任务视图与对账视图口径一致 | `DefaultTeamTaskServiceImplTest.blockedReasonIsClearedWhenLeavingBlocked` |
| TC-024-01 | 首次并发写同一会话：主键冲突 / `SQLITE_BUSY_SNAPSHOT` 后换新事务重读改走 `UPDATE`，收敛为单行 | `JpaSessionTodoStoreTest.concurrentFirstWriteConvergesToSingleRow` |

### 额外加固用例

- 入参校验：标题 / 范围 / `scopeType` / 期望版本 / 幂等键（含换行）/ 任务不存在（`inputValidationRejectsBadPayloads`）。
- 协议：`If-Match` 带引号与 `W/` 弱标记都接受；`If-Match` 与请求体 `expectedVersion` 不一致 400；两者都缺 400；`Idempotency-Key` 头与请求体不一致 400；非法枚举 400；空请求体不 500。
- 装配：024 两个端口都是 JPA 实现、`todo_write` 与 4 个 `team_task_*` 同时注册进 `ToolRegistry`（`PersistentTeamTasksIntegrationTest.wiringUsesPersistentImplementationsAndRegistersBothTools`）。

### 各模块测试数

| 模块 | 024 前 | 024 后 | 新增 |
| --- | --- | --- | --- |
| sableos-core | 323 | **350** | +27 |
| sableos-provider | 43 | 43 | 0 |
| sableos-tool | 234 | **240** | +6 |
| sableos-storage | 100 | **112** | +12 |
| sableos-memory | 44 | 44 | 0 |
| sableos-channel-cli | 17 | 17 | 0 |
| sableos-web | 146 | **169** | +23 |
| sableos-cli | 14 | 14 | 0 |
| sableos-boot | 57 | **63** | +6 |
| **合计** | **978** | **1052** | **+74** |

### 环境与提交

- **环境**：macOS（darwin 25.5.0）、JDK 21.0.12.1、Maven 3.9.9、Spring Boot 3.5.16、SQLite JDBC 3.53.4.0（默认档）。
- **命令**：`mvn -B spotless:apply` → `mvn -B clean verify -Dowasp.skip=true`（约 6 分钟）。
- **提交**：见本 PR 的 commit 链；`spec.md` 状态 `Implemented`，`ROADMAP-018-034.md` 进度 **8 / 17**。

### 评审整改

子代理（上下文干净、只读）评审 PR 后逐条修复，处置表贴在 PR 评论里。修复后的回归证据：

- **范围类型一致性**：`createTask` 在按 `scopeId` 分条的锁内校验「同范围任务类型一致」+「`WORK_ORDER` 范围的 `scopeId` 必须是真实工单」+「`workOrderId` 与 `scopeId` 一致」，避免授权随数据漂移（范围属主反而 403、`listScopeTasks` / `reconcileScope` 授权结果不确定）。
- **子运行归属**：`createTask` / `updateTask` 写 `childRunId` 时校验运行属主（本人 / 范围 `LEAD` / 系统管理员），运行不存在同样 403（不给存在性探针），堵住「范围内 `VIEWER` 经对账视图读他人运行状态与 `sessionId`」的 018 属主隔离绕过。
- **角色矩阵留证**：新增「负责人本人三项全 403 + `LEAD` 同批放行」用例——此前唯一的取消尝试在 `UPDATE` 归属边界就 403，测不到 `CANCEL` / `ASSIGN` / `ADJUST_DEPENDENCIES` 的 `LEAD` 规则。
- **对账审计有界**：`recentAudit` 上限 500 条、单任务审计上限 100 条（保留最近），Javadoc 与 DTO 注释同步。
- **阻塞原因不残留**：离开 `BLOCKED`（含转 `IN_PROGRESS` / 终态）即清空阻塞原因。
- **`session_todos` 首次并发写**：写路径改用 `TransactionTemplate`，主键冲突与 `SQLITE_BUSY_SNAPSHOT` 都换新事务重读后改走 `UPDATE`（上限 5 次）。
- **文档同步**：`AGENTS.md` §2 两处「023–034 尚无 `tasks.md`」改为「025–034」。
