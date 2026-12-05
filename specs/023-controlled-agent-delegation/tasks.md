# Tasks: 受控子 Agent 委派（023-controlled-agent-delegation）

**Input**: [spec.md](./spec.md) · [plan.md](./plan.md) · [research.md](./research.md) · [data-model.md](./data-model.md) · [contracts/](./contracts/) · [quickstart.md](./quickstart.md)

**v1 交付范围**：同一业务 Agent 的只读同步委派，`depth = 1`。跨 Agent / 异步 / 并行写入三项条件门禁默认关闭（数据结构与配置键已预留）。

## Phase 1 · 契约与领域模型（US1）

- [x] T001 [US1] 新增 `com.sableos.core.delegation` 值对象与枚举：`DelegationMode`、`WorkOrderStatus`（含 `isTerminal`）、`DelegationRejectionReason`、`DelegationConflictException`、`DelegationGrant`、`WorkOrder`、`WorkOrderRequest`、`WorkOrderOutcome`、`WorkOrderAuditView`、`WorkOrderIds`（`ThreadLocalRandom`，禁 `UUID.randomUUID()`）
- [x] T002 [US1] 新增端口与策略：`WorkOrderStore`（含 `createOrGetExisting` 与单终态条件 CAS）、`DelegationSettings`、`DelegationPolicy`（深度 / 防环 / 跨 Agent / 只读硬过滤 / 三方交集）、`DelegationQuotaManager`（`Semaphore` + `ReentrantLock`，锁内零阻塞 IO）
- [x] T003 [US1] `Profile` 尾部追加 `DelegationConfig delegation` 与 `DelegationTargetRule`（保留 10 参与 11 参构造重载）；`AgentLoader` 解析 frontmatter `delegation` 段（缺失 → `DISABLED`；`max_work_orders` 必须为正；`delegatable_tools` / `allowed_targets[*].allowed_tools` 禁含 `delegate_task`；目标名不可重复）
- [x] T004 [US1] `SessionManager` 新增静态 `childSessionId(...)`（内部唯一调 4 参 `sessionId`）与 `default createChildSession(...)`；`JpaSessionManager` 实现（继承父 `ownerPrincipalId` / `visibility`，绝不改既有会话行）
- [x] T005 [US1] `AgentService` 按运行深度分层锁池：顶层用既有 `sessionLocks[64]`，`RunContext.parentRunId() != null` 的子运行用独立 `childSessionLocks[64]`，消除 1/64 条纹碰撞死锁
- [x] T006 [US1] `RunCoordinator` 增加父子预算共享原语：`pauseForChild` / `resumeFromChild(childActiveMs)` / `remainingActiveBudgetMs`，`sweepExpiredRuns` 跳过子暂停运行，`resumeFromWaiting` 在子暂停期间不重启活动段（预算不重置、不双计）

## Phase 2 · 编排、持久化与门面（US1）

- [x] T007 [US1] 新增 `DelegationService`、`ChildInteractionRouter` 接口与 `DefaultDelegationService` 实现：校验 → 幂等落单 → 并发槽位 → 建子会话 / 子运行 → 同步共享预算执行 → 父取消级联 → 单终态收敛；子运行上下文经 `RuntimeContextSnapshot` 显式安装（禁 `InheritableThreadLocal`、禁第二个 `TaskDecorator`）
- [x] T008 [US1] storage：Flyway **V12** 双轨 `V12__work_orders.sql`（`UNIQUE(parent_run_id, idempotency_key)`、`child_run_id` / `child_session_id` 各自 UNIQUE）+ `WorkOrderEntity`（`Persistable<String>`）+ `WorkOrderRepository`（CAS `@Modifying @Query`）+ `JpaWorkOrderStore`（唯一键冲突回查，不包外层 `@Transactional`）
- [x] T009 [US1] tool：新增 `DelegationTools`（`delegate_task` 标 `readOnly=false, parallelizable=false, WRITE`；`query_work_order` 标 `readOnly=true, parallelizable=true, READ_ONLY`），并在 `ToolSandboxWiringTest.EXEMPTIONS` 登记精确两条 + 上调方法数下限
- [x] T010 [US1] web：新增 `WorkOrderApiController` 4 端点（`GET /api/v1/runs/{runId}/work-orders`、`GET /api/v1/work-orders/{id}`、`GET /api/v1/work-orders/{id}/audit`、`POST /api/v1/work-orders/{id}/cancel`）+ 4 个 DTO（固定 5 字段 `ApiResponse`，复用 018 鉴权）；`GlobalExceptionHandler` 映射 `DelegationConflictException`（幂等冲突 409、配额 / 并发 429）
- [x] T011 [US1] boot：新增 `DelegationProperties`（`sableos.delegation.*`）与 `DelegationConfiguration`；`ToolConfiguration` 注册 `DelegationTools`（`@Lazy` 破装配环）

## Phase 3 · 验收证据（US1 / US2）

- [x] T012 [US1] TC-023-01 自动化证据：两张只读工单 + 重放 → 仅两个子会话 / 子运行，父会话只留引用与摘要，父子审计按各自 `runId` 零串账
- [x] T013 [US2] TC-023-02 自动化证据：三方交集 + 只读硬过滤（写工具执行数 0 且落 `DENIED` 审计）；跨 Agent 门禁关闭时目标 Agent 委派被拒
- [x] T014 [US2] TC-023-03 自动化证据：并发槽位、超配额拒绝、同步共享预算不放大、父取消级联与单工单取消幂等、深度 1 硬防线
- [x] T015 [US2] TC-023-04 自动化证据：有人值守同步工单提问 → 决定只落子 `runId` 一次、等人期不计活跃预算、恢复后预算不重置；无人值守工单快速失败且零等待行

## Phase 4 · 门禁与留证

- [x] T016 `mvn spotless:apply` + `mvn -B clean verify` 全绿；写 `acceptance-report.md`（H0–H6 + 每 TC 测试类/方法证据 + 三项条件门禁启用状态）；更新 `spec.md` 状态、勾选 `ROADMAP-018-034.md` 第 07 项与顶部计数、同步 `AGENTS.md` 第 2 / 10 章

## 顺延项

- 无。跨 Agent / 异步 / 并行写入按 `plan.md` 的条件门禁留待对应前置（025 `TaskWorkspace` 等）落地后启用。
