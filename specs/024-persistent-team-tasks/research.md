# Phase 0 Research & Design Decisions: 任务清单与团队协作（024-persistent-team-tasks）

> 本文件固化 Phase 0 调研形成的 7 项核心技术决策（`D-01` ~ `D-07`），用于指导 `data-model.md`、`contracts/` 与后续 `tasks.md` 拆解。所有决策均以 `spec.md`、宪章 v1.0.1、`AGENTS.md` 硬约束、018 最终契约与仓库现有代码为依据。

---

## D-01: 将 `SessionTodoStore` 上提至 `com.sableos.core.task` 并落地 JPA 持久化（保留 `todo_write` 100% 兼容）

### Decision

- 在 `com.sableos.core.task` 定义 `SessionTodoItem` 与 `SessionTodoStore` 持久化契约；在 `sableos-storage` 的 `com.sableos.storage.task` 实现 `JpaSessionTodoStore`，落库于 Flyway `V13` 新增的 `session_todos` 表（每条会话最多一行：`session_id` 主键、`items_json`、`item_count`、`updated_at`）。
- 写语义：`replace(sessionId, items)` 在单个数据库事务内执行；非空列表按 `session_id` 执行单行 upsert（`items_json` 完整替换旧清单）；空列表删除该 `session_id` 的行（保证仅清空当前会话，不留冗余空行）。
- 工具层兼容：保留 `com.sableos.tool.builtin.TodoItem`、`TodoStore`、`InMemoryTodoStore` 原有签名与行为（确保 `TodoToolsTest` 零修改全绿）；`TodoTools` 新增接收 `SessionTodoStore` 的构造函数并委托转换，`@Tool(name = "todo_write", ...)` 的入参结构、null/空内容/非法状态/最多 1 个 `in_progress` 校验、`ProfileContext` + `TraceContext` 上下文守卫及文本渲染格式 100% 保持不变。
- 装配切换：`SableOsRuntime`（`sableos-cli`）注册 `JpaSessionTodoStore` Bean；`ToolConfiguration`（`sableos-boot`）改为注入 `SessionTodoStore`（仅当脱离 JPA 运行时的精简单测上下文无该 Bean 时由测试侧显式构造 `InMemoryTodoStore`）。
- 归档会话只读查看（017 衔接）：`SessionManager.archive(sessionId)` 软归档仅更新 `sessions.status = 'archived'`，**绝不**删除 `session_todos` 对应行；新增 `GET /api/v1/sessions/{sessionId}/todos`，经 `SessionManager.get(sessionId)`（支持查归档会话）+ 018 `AccessAuthorizer.requireSessionAccess(principal, session, SessionAction.READ)` 后返回持久化清单。

### Rationale

- **满足 `ArchitectureTest` 单向依赖**：`TodoStore` 此前位于 `sableos-tool`，若由 `sableos-storage` 实现会造成 `storage -> tool` 违规依赖。按依赖倒置上提至 `com.sableos.core.task` 后，`tool`、`storage`、`web` 均单向依赖 `core`，模块切片保持无环。
- **单行 JSON 快照贴合语义且对 SQLite 友好**：会话清单的领域语义是「按会话整体替换的有序列表」（FR-001/FR-005），不存在单项并发编辑。单行 `items_json`（与 `sessions.messages_json` 同风格）在 SQLite 下只需单条写语句即可原子完成整表替换，彻底消除拆行方案中先 `DELETE` 再批量 `INSERT` 的锁放大与序位碎片问题。
- **零回归保障**：保留 `TodoStore` / `InMemoryTodoStore` 并桥接 `SessionTodoStore`，使既有 `TodoToolsTest`（含 `CountingTodoStore` 和 `InMemoryTodoStore.MAX_BUCKETS` 淘汰测试）无需修改即可继续作为回归门禁。

### Alternatives Considered

1. **按条拆行存储 `session_todos(session_id, position, content, status, active_form)`**：每次 `todo_write` 需先全删再逐行插入，SQLite 写事务放大且无任何按条更新需求（单项更新归 `team_tasks`），故舍弃。
2. **把会话清单塞进 `sessions` 表新增列 `todos_json`**：会导致 `AgentService.save(session)`（写 `messages_json`）与工具执行期间的 `todo_write` 竞争同一张 `sessions` 表的同一行，甚至在运行失败/回滚或重放历史时误覆清单；违背关注点分离，故舍弃。

---

## D-02: `session_todos`（`todo_write`）与 `team_tasks`（共享任务）严格物理与契约隔离

### Decision

- **存储隔离**：会话清单存 `session_todos` 表，共享任务存 `team_tasks` / `team_task_dependencies` / `team_task_audit` 三张表，表间无外键级联删除，写入路径完全独立。
- **接口与服务隔离**：`SessionTodoStore` 仅负责会话整表覆盖；`TeamTaskStore` / `TeamTaskService` 仅负责共享任务单项 CRUD、依赖、领取与对账。
- **工具名与语义隔离**：`todo_write` 永远只写 `session_todos`；面向 Agent 操作共享任务的工具以独立类 `TeamTaskTools` 和独立工具名（`team_task_list`、`team_task_create`、`team_task_claim`、`team_task_update`）暴露，走 `ToolRegistry.registerAnnotated(...)` 并在 `ToolSandboxWiringTest.EXEMPTIONS` 中显式记录豁免理由。
- **不变量**：无论调用方对 `todo_write` 传入新清单还是空列表 `[]`，均对 `team_tasks` 产生零读写副作用（对应 `TC-024-03`）。

### Rationale

- `spec.md` 背景明确指出：`todo_write` 的全量覆盖语义是多人协作丢进度的根源（FR-005："会话清单全量替换仅作用于本会话清单"）。若把共享任务与会话清单混存于同一表或复用同一工具名，模型一次全量 `todo_write` 就可能清空团队进度。物理分表 + 契约分离使该不变量在架构层面不可被破坏。

### Alternatives Considered

1. **在 `todo_write` 增加可选参数 `mode=team` / `scopeId`**：会破坏 FR-001「保留原有 `todo_write` 参数语义」且容易让 LLM 误传参数覆盖共享任务，故舍弃。
2. **用 `team_tasks` 统一承载个人清单（用 `scope_type=SESSION`）**：虽减少一张表，但全量替换与单项版本乐观锁语义冲突，且容易在一次清空 SQL 写错 `WHERE` 条件时误删团队任务，隔离性不如物理分表，故舍弃。

---

## D-03: DAG 依赖校验（三色 DFS 判环 + 未满足前置阻断 + 前置失败阻塞保留与获准调整）

### Decision

- **范围封闭性**：任务依赖边 `(task_id, depends_on_task_id)` 必须属于同一个 `scope_id`；跨范围依赖、指向不存在任务、自依赖（`taskId.equals(dependsOnTaskId)`）均直接拒绝并抛出 `TaskDependencyException`（HTTP `409`）。
- **DFS 判环（`TeamTaskDagValidator`）**：
  - 任意创建任务携带 `dependsOnTaskIds` 或更新任务依赖列表时，读取当前 `scope_id` 下全部有向边，构造候选邻接表并执行迭代/递归三色 DFS（`WHITE`/`GRAY`/`BLACK`）。
  - 一旦检测到回边（指向 `GRAY` 节点），收集完整环路径（如 `T1 -> T2 -> T1`）抛出 `TaskDependencyException`，事务回滚、库内原有边集合完全不变。
  - **并发成环防护**：在 `TeamTaskService` 内部维护按 `scope_id` 哈希的分条 `ReentrantLock`（如 64 条，绝不用 `synchronized`），仅包裹「调整依赖边」操作，防止线程 1 插入 `T1 -> T2` 与线程 2 并发插入 `T2 -> T1` 各自通过快照检查后合流成环。
- **未满足前置阻断进入执行**：
  - 仅当某任务的**全部**前置依赖任务均处于 `COMPLETED` 状态时，才允许将其状态流转到 `IN_PROGRESS`（或 `claim(..., startImmediately=true)`）。
  - 若存在任一前置任务处于 `PENDING` / `CLAIMED` / `IN_PROGRESS` / `BLOCKED` / `CANCELLED`，拒绝进入 `IN_PROGRESS` 并抛出 `TaskDependencyException`，错误消息逐项点名未满足前置的 `taskId` 与当前状态（及阻塞/取消原因）。
- **前置任务失败/取消时的阻塞保留与依赖调整（Edge Case）**：
  - 当某前置任务处于 `BLOCKED` 或 `CANCELLED`（或关联 023 子运行终态为 `FAILED` / `TIMED_OUT` / `CANCELLED`）时，下游任务在查询与对账视图中自动呈现派生阻塞原因（`effectiveBlocked = true`，`blockingReasons` 保留前置任务标识与原因说明），同时不强制破坏任务自身已记录的 `blockedReason`。
  - 具备 `ADJUST_DEPENDENCIES` 权限的负责人（`LEAD` / `ADMIN`）可通过 `PATCH /api/v1/tasks/{taskId}` 携带 `expectedVersion` 与新的 `dependsOnTaskIds` 调整/移除失败前置（仍须通过 DFS 判环与版本 CAS，并记入 `team_task_audit`）。

### Rationale

- 单个工单/团队范围内的任务规模通常在数个到数百个，三色 DFS 时间复杂度为 $O(V + E)$，亚毫秒级即可完成且能输出精确环路径供用户排障。
- 分条 `ReentrantLock`（按 `scope_id`）既避免了 JDK 21 虚拟线程 pinning，又只锁同范围的依赖结构修改，不影响不同范围及非依赖类任务更新的并发吞吐。

### Alternatives Considered

1. **仅靠数据库触发器或递归 CTE 判环**：SQLite 与 PostgreSQL 触发器语法差异大、难以返回可读环路径，且违反业务逻辑放 `core` 的分层原则，故舍弃。
2. **仅允许创建时声明依赖、禁止事后调整**：无法满足 `spec.md` Edge Case「前置任务失败时保留阻塞原因，获准负责人可以调整依赖」，故舍弃。

---

## D-04: 任务级乐观并发控制（`version` CAS）与无冲突并发编辑

### Decision

- 每条 `team_tasks` 记录维护单调递增版本号 `version`（初始 `1`，每次状态/负责人/内容/阻塞原因/依赖集合实际变更递增 `+1`）。
- 所有变更接口（`PATCH /api/v1/tasks/{taskId}`、`POST /api/v1/tasks/{taskId}/claim` 及 `TeamTaskTools` 写方法）**强制要求**调用方传入期望版本号（HTTP 层支持 `If-Match: "<version>"` 请求头或请求体 `expectedVersion` 字段，两者同传且不一致时返回 `400`；均缺失返回 `400`）。
- 存储层执行行级条件更新 SQL：
  ```sql
  UPDATE team_tasks
     SET status = :status,
         assignee_principal_id = :assigneePrincipalId,
         title = :title,
         description = :description,
         blocked_reason = :blockedReason,
         child_run_id = :childRunId,
         version = version + 1,
         updated_at = :updatedAt
   WHERE task_id = :taskId
     AND version = :expectedVersion
  ```
- 若更新返回影响行数 `0`：
  - 二次读取该 `task_id`：若不存在抛 `TaskNotFoundException`（`404`）；若存在抛 `TaskConflictException(taskId, expectedVersion, currentVersion)`（HTTP `409 Conflict`，5 字段 `ApiResponse`，同时在响应头附带最新 `ETag: "<currentVersion>"` 便于重试）。
- **无冲突并发保证**：CAS 条件精确作用于单行 `task_id`，不加全局锁；并发修改不同任务 `T1`、`T2` 时互不干扰，变更全部保留；并发基于同一旧版本修改同一任务时，先提交者成功（`version` 由 `v` 升至 `v+1`），后提交者立即收到明确 `409` 冲突提示（除非携带同一 `Idempotency-Key` 与相同请求指纹，见 D-05）。
- **SQLite 并发写配置**：延续既有 WAL + `busy_timeout`（建议 `>= 5000ms`），确保两线程同时更新不同任务时 SQLite 短暂写锁等待自动成功、不误报 `SQLITE_BUSY`。

### Rationale

- 显式条件 SQL CAS 不依赖 Hibernate `@Version` 的隐式异常翻译差异，在 SQLite 和 PostgreSQL 上行为 100% 确定，且能精准返回「期望版本 vs 当前最新版本」给前端/Agent 重试。
- 行级条件更新避免使用 JVM 粗粒度锁，彻底规避 JDK 21 虚拟线程 `synchronized` pinning 风险。

### Alternatives Considered

1. **悲观行锁（`SELECT ... FOR UPDATE`）**：SQLite 不支持 `FOR UPDATE` 语法，且跨 HTTP 请求的「读-改-写」间隔无法持数据库锁，故舍弃。
2. **Last-Write-Wins（无版本校验）**：直接违背 FR-005 与 `TC-024-03`，会静默丢失协作者进度，故舍弃。

---

## D-05: 幂等变更重试（`team_task_audit.idempotency_key` + 指纹校验）

### Decision

- 在 `team_task_audit` 表持久化 `idempotency_key`（可空）与 `request_fingerprint`（SHA-256 十六进制摘要，由规范化的动作类型 + 目标任务/范围 + 业务字段计算，不含时间戳与追踪号），并建立唯一索引 `uq_team_task_audit_scope_idem (scope_id, idempotency_key)`（SQLite 与 PostgreSQL 均将多个 `NULL` 视为互不相等，因此未携带幂等键的普通变更不会冲突）。
- **校验顺序（关键）**：收到带 `Idempotency-Key` 的变更请求（创建、领取、更新）时，在权限核验通过后、版本 CAS **之前**查询 `(scope_id, idempotency_key)`：
  1. **命中且指纹一致**（且若是任务级变更则 `task_id` 也一致）：判定为安全重试，直接读取对应 `TeamTask` 返回（`idempotentReplay = true`，HTTP `200 OK`），**不递增 `version`、不新增重复审计行、不触发重复状态变化**。
  2. **命中但指纹不一致**（或目标 `task_id` 不同）：说明调用方复用了旧键发送不同意图，抛出 `TaskConflictException`（HTTP `409 Conflict`），拒绝执行。
  3. **未命中**：继续执行正常业务校验（状态机、DAG、版本 CAS）并在同一数据库事务内写入 `team_task_audit`（含 `idempotency_key` 与 `request_fingerprint`）。若极端并发下两个完全相同的请求同时通过预查，其中之一被唯一约束拦截，捕获唯一约束冲突后回查已落库的审计行：指纹一致则按幂等重放成功返回，指纹不一致则抛 `TaskConflictException`。

### Rationale

- 若先检 `expectedVersion` 再检 `idempotency_key`，客户端首次更新（`expectedVersion=1 -> 2`）成功但网络超时重试时，第二次仍带 `expectedVersion=1`，会被误判为版本冲突 `409` 而非安全重试。将幂等键查重前置，并配合数据库唯一索引与请求指纹校验，既满足「重复原更新不产生重复状态变化」（`TC-024-04`），又防住了错用同一键覆盖不同参数的隐患。

### Alternatives Considered

1. **独立的内存幂等缓存（`ConcurrentHashMap`）**：进程重启后丢失，无法跨重启保证幂等，且多出内存淘汰问题；复用必写的 `team_task_audit` 表零额外表开销且天然持久化，故采用。
2. **仅对创建接口做幂等，更新接口依赖版本冲突**：无法满足 `spec.md` Edge Case（"重复的同一更新应可安全重试"）与 `TC-024-04`（"重试原更新不产生重复状态变化"），故舍弃。

---

## D-06: 复用 018 可信身份与按工单/团队的对象级授权（含权限撤销后的审计可追溯）

### Decision

- **唯一可信身份源**：全部新端点（`/api/v1/scopes/**`、`/api/v1/tasks/**`）及共享任务工具均直接复用 018 的 `PrincipalContext.current()`（由 `AuthenticationFilter` 经 `AuthenticationResolver` 验证 Bearer Token / HMAC 签名网关头 / mTLS 证书装填）与 `AccessAuthorizer.requireAuthenticated(principal)`。未认证请求一律返回 `401 UnauthenticatedException`，绝不信任请求体 `userId`、未签名头或回环/内网 IP。
- **按范围对象授权（`TaskScopeAuthorizer`）**：
  - 定义范围角色 `TaskScopeRole`：`VIEWER`（查看与对账）、`MEMBER`（查看 + 领取未分配或指派给自己的任务 + 更新自己负责/领取的任务状态与进展）、`LEAD`（具备 `MEMBER` 全部权限 + 创建任务、分派/改派负责人、调整依赖、取消或强制阻塞/解除阻塞任务）。系统管理员（`principal.isAdmin()`）默认视同 `LEAD`。
  - 定义动作矩阵 `TaskAction`：
    - `VIEW` / `RECONCILE`：需 `VIEWER` / `MEMBER` / `LEAD`
    - `CLAIM`：需 `MEMBER` / `LEAD`（且若任务已指定 `assigneePrincipalId`，仅允许该被指定人或 `LEAD` 领取）
    - `UPDATE`：需 `MEMBER`（仅限更新自身为当前 `assigneePrincipalId` 的任务，且不得修改 `assigneePrincipalId` 或 `dependsOnTaskIds`）或 `LEAD`
    - `CREATE` / `ASSIGN` / `ADJUST_DEPENDENCIES`：需 `LEAD`
  - **非成员零信息泄露**：非该范围成员（如 `TC-024-02` 的成员 C）发起 `GET` 或写操作一律返回 `403 ForbiddenException`，响应体绝不回显任务标题、描述、依赖或审计内容。
  - **成员来源解析（`TaskScopeMembershipResolver`）**：支持两路组合（非多租户，轻量可控）：
    1. 配置/运行时范围成员表（`sableos.tasks.scopes.<scopeId>.members.<principalId>=VIEWER|MEMBER|LEAD` 及编程注册接口供测试/工单初始化使用）；
    2. 023 工单归属继承：当 `scopeType == WORK_ORDER` 时，自动查询 023 `WorkOrderStore`（经 018 `RunStore` 解析父运行 `ownerPrincipalId`），工单发起人默认获得该工单范围的 `LEAD` 权限。
- **权限撤销后的追溯保留（Edge Case）**：
  - 成员被移出范围或角色降级后，仅立即阻断其后续操作（返回 `403`）；其历史上负责的任务快照与 `team_task_audit` 中的 `actor_principal_id`、变更内容与时间戳永久保留，仍对当前有权查看该范围的成员/负责人完整可追溯。

### Rationale

- 直接复用 018 已冻结的 `com.sableos.core.security` 契约，避免再造第二套认证过滤器或主体系，确保 `401/403` 语义与 `runs` / `sessions` 完全一致。
- 最小三档角色（`VIEWER` / `MEMBER` / `LEAD`）精准覆盖 `TC-024-02` 的四类调用方（有分派权的成员 A=`LEAD`、无写权限的成员 B=`VIEWER`、非团队成员 C=无角色、未认证调用方=`ANONYMOUS`），且不违反宪章 VIII（不膨胀为多租户/SSO）。

### Alternatives Considered

1. **仅靠 `Principal.roles` 全局角色（如全局 `TASK_WRITER`）**：无法按具体工单/团队隔离成员，成员 C 若拥有全局角色就能偷看其他团队任务，违反 FR-004「按任务所属工单或团队验证权限」，故舍弃。
2. **新建数据库表做完整 RBAC + 团队组织架构管理**：属于企业级多租户治理，违背宪章 VIII「核心阶段范围收敛」，故舍弃。

---

## D-07: 关联 023 工单与 018 子运行的对账视图（首版不做成员聊天、不动定时与通知）

### Decision

- 新增对账查询能力 `TeamTaskService.reconcile(Principal, String scopeId)` 及端点 `GET /api/v1/scopes/{scopeId}/tasks/reconcile`，在单次读取中聚合四个维度的事实源：
  1. **`team_tasks`**：范围下全部共享任务（按 `created_at ASC, task_id ASC` 稳定排序），包含稳定 `taskId`、标题、当前状态、负责人 `assigneePrincipalId`、版本号、手工 `blockedReason`、关联 `workOrderId` / `childRunId` / `sessionId`；
  2. **`team_task_dependencies`**：每个任务的全部前置依赖 ID 列表，动态计算 `unmetDependencies`（逐项列出未完成前置的 `taskId`、`status`、`blockedReason`）与 `effectiveBlocked`、`blockingReasons`；
  3. **`team_task_audit`**：每个任务或整范围的重要变更审计流（按 `created_at ASC, id ASC`），暴露实际操作者 `actorPrincipalId`、动作、状态与版本跃迁、变更说明、`traceId` 与时间戳；
  4. **023 `work_orders` & 018 `runs` 只读聚合**：通过 `sableos-core` 内的只读接口（可选注入 023 `WorkOrderStore` / 018 `RunStore`，缺省返回空）关联解析每项任务（及范围本身）绑定的工单状态/摘要与子运行终态（`runId`、`status`、`terminalReason`、`finishedAt`、`sessionId`）。若子运行终态为 `FAILED` / `TIMED_OUT` / `CANCELLED`，对账视图中同步暴露该异常终态供负责人核查。
- **明确边界**：
  - 首版通过共享任务的状态、阻塞原因、依赖与审计流传递协作事实，**不实现**成员间私信/聊天室/收件箱（FR-006："成员消息可独立扩展"）。
  - 现有定时任务（`scheduled_tasks`、`AgentScheduler`、`ScheduleApiController`）的 cron 定义、执行统计，以及通知渠道（`notify_channels`、`NotifyTools`、`NotifyChannelApiController`）**零改动**，保持既有回归全绿。
  - 状态变更若发生在 018 活跃运行上下文内（Agent 调用 `team_task_*` 工具），天然通过 `ToolExecutor` 自动发布 `TOOL_STARTED` / `TOOL_FINISHED` 运行事件，无需修改 018 已冻结的 `RunEventType` 枚举。

### Rationale

- 对账视图通过 `core` 既有只读接口聚合，不引入跨表硬外键（避免 024 强耦合 023 表的删除/归档生命周期，同时支持脱离工单独立存在的 `TEAM` 范围任务），完美覆盖 `TC-024-04` 的「负责人、进度、阻塞原因、关联子 run、实际操作者和时间」全部断言。

### Alternatives Considered

1. **在 `team_tasks` 表直接加外键约束指向 `work_orders(work_order_id)` 与 `runs(run_id)`**：会导致独立 `TEAM` 协作范围（无工单）或单测夹具无法独立创建共享任务，也增加了跨特性迁移耦合度；采用可空逻辑引用 + 服务层只读关联更稳健。
2. **新增 `team_messages` 聊天表**：超出 `spec.md` FR-006 与范围边界，直接违反范围收敛，故不建表。
