# Tasks: 任务清单与团队协作（024-persistent-team-tasks）

**Input**: [spec.md](./spec.md) · [plan.md](./plan.md) · [research.md](./research.md) · [data-model.md](./data-model.md) · [contracts/](./contracts/) · [quickstart.md](./quickstart.md)

**交付范围**：US-1 会话清单持久化（P1）+ US-2 共享团队任务与对账（P2）。零新增模块、零新增第三方依赖；`todo_write` 参数 / 校验 / 渲染 100% 兼容；定时任务与通知渠道零改动。

## Phase 1 · 契约与领域模型（US1 / US2）

- [x] T001 [US1] core：新增 `com.sableos.core.task.SessionTodoItem`（三值常量 + `isAllowedStatus`）与 `SessionTodoStore`（`replace` / `get`，按 `sessionId` 隔离）
- [x] T002 [US2] core：新增共享任务值对象与枚举 `TaskScopeType`、`TeamTaskStatus`（`isTerminal` + `canTransitionTo`）、`TaskAction`、`TaskScopeRole`、`TeamTask`、`TeamTaskDependency`、`TeamTaskAuditEntry`、`TaskMutationResult`、`TeamTaskReconcileView`（含 `WorkOrderSummary` / `ChildRunSummary` / `UnmetDependency` / `ReconciledTaskItem`）
- [x] T003 [US2] core：新增异常 `TaskNotFoundException`（404）、`TaskConflictException`（409，版本冲突 / 幂等键指纹冲突）、`TaskDependencyException`（409，成环 / 未满足前置 / 非法流转 / 非法依赖）
- [x] T004 [US2] core：新增端口 `TeamTaskStore`（创建、条件版本 CAS、依赖边、审计、幂等键查存）、`TaskScopeMembershipResolver`、`TaskScopeAuthorizer` 与 `DefaultTaskScopeAuthorizer`（复用 018 `AccessAuthorizer.requireAuthenticated`）
- [x] T005 [US2] core：新增 `TeamTaskDagValidator`（三色 DFS 判环 + 未满足前置提取）与 `TeamTaskIds`（`ThreadLocalRandom` hex，禁 `UUID.randomUUID()`）、`TaskFingerprint`（规范化请求 SHA-256）
- [x] T006 [US2] core：新增 `TeamTaskService` 与 `DefaultTeamTaskServiceImpl`：权限矩阵 → 幂等查重（先于版本 CAS）→ 状态机与前置守卫 → 按 `scopeId` 分条 `ReentrantLock` 内 DFS 判环 → 版本 CAS → 审计落库 → 对账聚合（可选注入 023 `WorkOrderStore` / 018 `RunStore`）

## Phase 2 · 持久化与门面（US1 / US2）

- [x] T007 [US1] storage：Flyway **V13** 双轨 `V13__todos_and_team_tasks.sql`（`session_todos` / `team_tasks` / `team_task_dependencies` / `team_task_audit`，含 `(scope_id, idempotency_key)` 唯一索引）+ `SessionTodoEntity` / `SessionTodoRepository` / `JpaSessionTodoStore`（整表 upsert、空列表删行）
- [x] T008 [US2] storage：`TeamTaskEntity`（`Persistable<String>`）+ `TeamTaskRepository`（条件 `version` CAS `@Modifying @Query`）+ `TeamTaskDependencyId` / `TeamTaskDependencyEntity` / `TeamTaskDependencyRepository` + `TeamTaskAuditEntity` / `TeamTaskAuditRepository` + `JpaTeamTaskStore`
- [x] T009 [US1] tool：`TodoTools` 新增接收 `SessionTodoStore` 的构造重载（保留 `TodoStore` 构造，`@Tool` 名 / 参数 / 校验 / 渲染零变化）；新增 `TeamTaskTools`（`team_task_list` / `team_task_create` / `team_task_claim` / `team_task_update`，主体取 `PrincipalContext.current()`，绝不回退匿名）；`ToolSandboxWiringTest.EXEMPTIONS` 登记 4 条并上调方法数下限
- [x] T010 [US1] web：新增 `SessionTodoApiController`（`GET /api/v1/sessions/{sessionId}/todos`，含归档会话按权只读）与 `SessionTodoView`
- [x] T011 [US2] web：新增 `TeamTaskApiController`（`POST|GET /api/v1/scopes/{scopeId}/tasks`、`GET|PATCH /api/v1/tasks/{taskId}`、`POST /api/v1/tasks/{taskId}/claim`、`GET /api/v1/scopes/{scopeId}/tasks/reconcile`）与 6 个 DTO；`ETag` / `If-Match` / `expectedVersion` / `Idempotency-Key` / `X-Idempotent-Replay`；`GlobalExceptionHandler` 映射 404 / 409（冲突响应附最新 `ETag`）
- [x] T012 [US1] cli / boot：`SableOsRuntime` 显式声明 `SessionTodoStore` / `TeamTaskStore` bean（保持 JPA 扫描唯一归属）；boot 新增 `TaskScopeProperties`（`sableos.tasks.scopes.*`）与 `TaskConfiguration`（装配 resolver / authorizer / service + 可注入 `Clock`）；`ToolConfiguration` 改注入 `SessionTodoStore` 并注册 `TeamTaskTools`

## Phase 3 · 验收证据（US1 / US2）

- [x] T013 [US1] TC-024-01 自动化证据：跨重启恢复、会话隔离、空列表只清当前会话、归档会话按权回看（401 / 403）
- [x] T014 [US2] TC-024-02 自动化证据：未满足前置启动 409、成环 409 且原依赖不变、LEAD / VIEWER / 非成员 / 未认证四类权限矩阵、前置完成后合法领取且 `taskId` 稳定
- [x] T015 [US2] TC-024-03 自动化证据：不同任务并发零丢写、同任务同版本恰好一方 409 且附最新 `ETag`、`todo_write` 全量覆盖与清空对共享任务零副作用
- [x] T016 [US2] TC-024-04 自动化证据：对账视图含负责人 / 进度 / 阻塞原因 / 关联子运行 / 真实操作者与时间；同 `Idempotency-Key` 重试零重复状态变化与零重复审计；同键异参 409；失权后历史审计仍可追溯

## Phase 4 · 门禁与留证

- [x] T017 `mvn spotless:apply` + `mvn -B clean verify` 全绿；写 `acceptance-report.md`（H0–H6 + 每 TC 测试类/方法证据 + 各模块测试数与合计）；更新 `spec.md` 状态、勾选 `ROADMAP-018-034.md` 第 08 项与顶部计数、同步 `AGENTS.md` 第 2 / 10 章

## 顺延项

- 无。成员间点对点消息按 `spec.md` FR-006「成员消息可独立扩展」留待后续独立规格。
