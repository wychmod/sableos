# 功能规格 — 让只读子会话接着工作（续派工单）

**Feature**: `054-delegation-continuation`

**Created**: 2026-12-13

**Status**: Implemented

**Input**: [阶段一待办 §6.5](../../docs/reports/SableOS-阶段一待办与-PRD-核查.md)：

> **让只读子会话接着工作。** 主 Agent 用上一张工单的编号提交追问。沿用原子会话的历史，为追问新建工单和子运行，
> 单独记录状态、摘要和审计。复用现有 `AgentService`，让同一子会话按顺序完成任务。
>
> 实现边界：首版从同一主会话对已完成只读工单的追问做起。续派时校验会话归属，重新计算本轮工具授权，
> 并检查旧历史是否仍可使用。当前 `work_orders.child_session_id` 有**唯一约束**，迁移时将关联改为同一子会话
> 可对应多张工单，同时保持每张工单的子运行标识唯一。
>
> 验收：首次调查启动入口，随后追问同一环境变量在哪里读取。两次返回同一 `childSessionId`，
> 各有独立的 `workOrderId` 和 `childRunId`，第二次能沿前一次的材料继续查。并发追问串行落历史，
> 其他主会话不能通过工单编号续派，撤权后不能继续使用失去授权的工具或历史材料。

## 背景与目标

023 交付的受控子 Agent 委派是**一次性**的：每张工单新建一个子会话（`SessionManager.childSessionId(channel, user, target, workOrderId)`），
子运行结束后工单置终态、子会话留在库里等人回查，**主 Agent 无法在其上继续追问**。
要做「调查 → 追问 → 再追问」就需要：

1. **同一子会话可对应多张工单**。原表 `work_orders.child_session_id` 有 `UNIQUE` 约束，
   第二张工单写不进去；这是本规格唯一的结构性阻碍。
2. **续派入口**。主 Agent 用上一张工单编号提交追问，系统复用原子会话、新建工单与子运行，
   并重新计算本轮工具授权（不复用上次授权）。
3. **子会话查询**。主 Agent 不知道上一张工单编号时，要能按主会话列出可续派的子会话
   （已完成的只读工单），索引缺失或进程重启后从数据库补查。

本规格交付四件事：

- **A. 迁移 V21（双轨）**：去掉 `child_session_id` 唯一约束（保留 NOT NULL 与非唯一索引），
  保留 `child_run_id UNIQUE`，新增 `source_work_order_id`（可空）与两条索引。不回填历史行。
- **B. 续派入口**：`WorkOrderRequest.sourceWorkOrderId` / `delegate_task.sourceWorkOrderId` /
  `DefaultDelegationServiceImpl.resolveContinuation`。有来源工单时校验归属、状态、只读性、
  主体一致与本轮授权；通过即复用来源工单的子会话，新 `workOrderId` / `childRunId`，
  经 `agentService.process(现存子会话, 追问)` 在该会话上追加。
- **C. 子会话查询**：`DelegationContinuationIndex.listContinuationCandidates(Principal, parentSessionId)`，
  运行期内存索引（有界、启动不预热、缺失即回查数据库）；Web 只读端点
  `GET /api/v1/sessions/{sessionId}/delegations/continuations`。
- **D. 续派拒绝矩阵 + 并发串行 + 迁移可跑**的自动化用例。

**零新增依赖、零新增内置工具**（`delegate_task` 只多一个可选参数，工具数量不变）。

## User Scenarios & Testing *(mandatory)*

### 用户故事 1 — 同一子会话上追问，第二次能沿第一次的材料继续查（P1）

作为主 Agent，我先派一张只读调查工单，拿到结论与依据；随后在同一批材料上追问，
希望第二次不用重新查，直接沿用第一次的历史。

**优先级依据** 这是待办的核心诉求：没有续派，「工单」就只是一次性问答，调查无法递进。

**独立验收** `DelegationContinuationTest#continuationReusesChildSessionAndCarriesHistory`：
真实 `AgentService` + 真实 `ReActLoop` + 真实 `PromptBuilder`，只有模型是假的（记录每次收到的 messages），
断言两次派发返回**同一 `childSessionId`**、**不同 `workOrderId` / `childRunId`**，
且第二次子运行的 messages 含第一次的问答。

**验收场景**

1. 给定一张已完成的只读工单，当主 Agent 用它的编号续派时，
   新工单 `child_session_id` 等于来源工单、`source_work_order_id` 等于来源工单编号，
   `child_run_id` 与 `work_order_id` 都是新值。（FR-001、FR-002、FR-003）
2. 给定首次调查 `启动入口在哪个类？`，当追问 `这个环境变量在哪里读取？` 时，
   第二次子运行收到的 messages 含第一次的问题与答复，且第一次的 messages 不含第二次追问。（FR-004）
3. 连续两次续派（来源 = 第二张）时，同一子会话上累计 3 张工单，会话历史按派发顺序一问一答。（FR-005）

### 用户故事 2 — 续派是 fail-closed 的：不合规的来源工单一律拒绝（P1）

作为平台方，我要保证续派不会把别人的历史、已失效的授权、写工单的目录带进新的一次执行。

**优先级依据** 续派复用的是**别人的历史与授权快照**；任一校验缺口都是越权或越界风险。

**独立验收** `DelegationContinuationTest#continuationRejectionMatrix` / `#revocationMakesSourceIneligible` /
`#continuationTargetMustMatchSource`：每条拒绝都断言零子运行、零新工单、零额外模型调用。

**验收场景**

1. 来源工单属于其他主会话 → `SOURCE_SESSION_MISMATCH`，其他主会话不能通过工单编号续派。（FR-006）
2. 来源工单属主是别人 → `SOURCE_OWNER_MISMATCH`。（FR-007）
3. 来源工单状态不是 `COMPLETED`（`WAITING_INPUT` / `FAILED` / `CANCELLED` / `TIMED_OUT` / 仍在飞）
   → `SOURCE_NOT_COMPLETED`。（FR-008）
4. 来源工单含写工具 → `SOURCE_NOT_READ_ONLY`。（FR-009）
5. 来源工单的子会话不存在或已归档 → `CHILD_SESSION_UNUSABLE`。（FR-010）
6. 目标 Agent 与来源工单不一致 → `TARGET_PROFILE_MISMATCH`。（FR-011）
7. **撤权**：来源工单快照里的任一工具已不在本轮三方交集内 → `SOURCE_GRANT_REVOKED`，
   不复用旧授权、也不「用剩下的工具接着跑」。（FR-012）
8. 来源工单不存在 → `SOURCE_NOT_FOUND`。（FR-013）

### 用户故事 3 — 主 Agent 能查询可续派的子会话（P2）

作为主 Agent，我不知道上一张工单编号时，要能按当前主会话列出可续派的子会话；
进程重启或索引为空时也必须查得到。

**优先级依据** 没有查询入口，主 Agent 只能靠上下文里残留的编号，重启即断路。

**独立验收** `DelegationContinuationTest#continuationCandidatesComeFromDatabaseWhenIndexMissing`：
新装配实例（索引为空）仍能从库补查；`#continuationCandidatesEnforceSessionAccess` 覆盖 403 与「不存在按空列表」。

**验收场景**

1. 给定父会话下若干工单，当查询候选时，只返回**已完成的只读工单**，
   同一子会话只出现一次并指向最近一张，附 `continuationCount`。（FR-014、FR-015）
2. 失败工单与含写工具工单不进候选。（FR-016）
3. 其他主体查询本会话 → 403；父会话不存在 → 空列表（不泄露存在性）。（FR-017）
4. 进程重启（新实例、索引空）后查询仍返回同一份候选。（FR-018）

### 用户故事 4 — 并发追问串行落历史（P2）

作为主 Agent，我可能在同一子会话上同时发出两条追问；后一条必须看到前一条已写入的历史，
两条都不能丢。

**优先级依据** 同一个会话的「读快照 → 追加 → 整列保存」若并发，后写会覆盖前写。

**独立验收** `DelegationContinuationTest#concurrentContinuationsSerializeHistory`：
两个虚拟线程同时追问，断言历史恰为「基线 + 两轮一问一答」，且每条追问后紧跟对应答复。

**验收场景**

1. 两条并发续派 → 子会话历史不丢、不重，每条追问与其答复相邻。（FR-019）
2. 两张续派工单都落库，各带独立 `childRunId`，都指向同一子会话。（FR-020）

### 边界情况

- 子会话在首次派工后归档：续派拒绝（`CHILD_SESSION_UNUSABLE`），不静默新建会话。
  「旧历史的可用权限无法确认时改走新开工单」由 `SOURCE_GRANT_REVOKED` 与归档拒绝共同兜住。
- 幂等：续派请求仍受 `(parent_run_id, idempotency_key)` 唯一约束；同键同参重放不产生第二张工单。
- 来源工单是首次派工（`source_work_order_id` 为 NULL）：可以续派，续派出的工单填它的编号。
- 历史行的 `source_work_order_id` 保持 NULL（迁移不回填）。

## Requirements *(mandatory)*

### 功能需求

- **FR-001** `work_orders.child_session_id` 去掉唯一约束，保留 `NOT NULL`；`child_run_id` 的 `UNIQUE` 保留；
  新增 `source_work_order_id`（可空）与索引 `(parent_session_id, child_session_id)`、`(source_work_order_id)`；
  `(parent_run_id, idempotency_key)` 唯一约束不变。SQLite 用表重建，PostgreSQL 用 `DROP CONSTRAINT`。
- **FR-002** `WorkOrder` / `WorkOrderEntity` / `WorkOrderStore` / `JpaWorkOrderStore` 新增 `sourceWorkOrderId`；
  `WorkOrder` 保留 29 参兼容构造器，`WorkOrderRequest` 保留 8 参兼容构造器。
- **FR-003** 有 `sourceWorkOrderId` 时复用来源工单的子会话（不调 `createChildSession`、不新派生 id），
  新 `workOrderId` / `childRunId`，`source_work_order_id` 落库。
- **FR-004** 续派子运行的输入 = 从存储读回的该子会话历史 + 本次追问；首次派工的 prompt 不含后续追问。
- **FR-005** 同一子会话可连续续派，历史按派发顺序追加，工单链按 `findByChildSessionId` 正序可查。
- **FR-006** 来源工单 `parentSessionId` 必须等于当前父会话，否则 `SOURCE_SESSION_MISMATCH`。
- **FR-007** 来源工单与当前父会话都有属主时必须一致，否则 `SOURCE_OWNER_MISMATCH`。
- **FR-008** 来源工单状态必须是 `COMPLETED`，否则 `SOURCE_NOT_COMPLETED`。
- **FR-009** 来源工单的授权快照必须全为只读工具（`readOnly && sideEffectClass == READ_ONLY`；
  目录里已不存在的工具按不可续派处理），否则 `SOURCE_NOT_READ_ONLY`。
- **FR-010** 来源工单的子会话必须存在且未归档，否则 `CHILD_SESSION_UNUSABLE`。
- **FR-011** 续派目标 Agent 必须与来源工单一致，否则 `TARGET_PROFILE_MISMATCH`。
- **FR-012** 本轮重新计算的三方交集必须**覆盖**来源工单快照里的全部工具，否则 `SOURCE_GRANT_REVOKED`；
  不复用上次 `ToolGrant`。
- **FR-013** 来源工单不存在 → `SOURCE_NOT_FOUND`。以上续派拒绝统一以
  `DelegationRejectionReason.CONTINUATION_NOT_ELIGIBLE` + `ContinuationRejectionReason` 承载。
- **FR-014** `DelegationContinuationIndex.listContinuationCandidates` 按父会话返回已完成的只读工单视图；
  未认证 401、越权 403、父会话不存在按空列表。
- **FR-015** 每个子会话只出现一次，指向最近一张可续派工单，附 `continuationCount`（含首次）。
- **FR-016** 失败 / 含写工具 / 非终态工单不进候选。
- **FR-017** 候选查询复用 018 `AccessAuthorizer` 语义（`requireAuthenticated` + `requireSessionAccess(READ)`）。
- **FR-018** 候选查询以数据库为事实源：每次查询都摘取存储视图，运行期索引只做缓存（有界、启动不预热）。
- **FR-019** 同一子会话的并发追问经 `AgentService` 的会话条纹锁串行；不另造第二把会话锁。
- **FR-020** 每张续派工单独立落库，`child_run_id` 唯一，审计按子 `runId` 归档。
- **FR-021** `delegate_task` 新增可选参数 `sourceWorkOrderId`，模型可见描述写清「仅同一主会话的已完成只读工单」；
  工具数量不变。
- **FR-022** Web 只读端点 `GET /api/v1/sessions/{sessionId}/delegations/continuations`，固定 5 字段信封。
- **FR-023** 不新增 Flyway 以外的依赖；不新增内置工具；不改 023 的授权三方交集公式与只读硬过滤。

### 关键实体

- **`WorkOrder`**（扩展）：新增 `sourceWorkOrderId`；其余字段语义不变。
- **`WorkOrderRequest`**（扩展）：新增 `sourceWorkOrderId` 与 `isContinuation()`。
- **`ContinuationRejectionReason`**（新增，core/delegation）：续派专用拒绝原因枚举。
- **`DelegationContinuationIndex`**（新增，core/delegation）：续派候选查询端口与 `ContinuationView`。
- **`DefaultDelegationServiceImpl`**（扩展）：实现上述端口；`resolveContinuation` /
  `requireSourceToolsStillGranted` / `reopenContinuationSession` / `toCandidates`。
- **`work_orders`**（V21）：`child_session_id` 去唯一、`source_work_order_id` 新增、两条新索引。

## Success Criteria *(mandatory)*

- **SC-001** 两次派发同一 `childSessionId`、不同 `workOrderId` / `childRunId`，第二次 messages 含第一次材料
  （`DelegationContinuationTest` 1 条）。
- **SC-002** 拒绝矩阵 8 类各自拒绝且零子运行、零新工单（2 条用例 + 目标不一致 1 条）。
- **SC-003** 撤权后来源工单不再可续派（1 条）。
- **SC-004** 候选查询：数据库补查、403、存在性不泄露、失败 / 写工单排除（4 条）。
- **SC-005** 并发两条追问串行落历史（1 条）。
- **SC-006** V21 在 V20 之上跑通、去掉唯一约束、保留两处唯一性、可重跑、PG 脚本静态核对
  （`WorkOrderContinuationMigrationTest` 7 条）。
- **SC-007** Web 端点 200 / 403 与 5 字段信封（`WorkOrderApiControllerTest` 2 条）。
- **SC-008** `delegate_task` 续派参数与描述（`DelegationToolsTest` 2 条）。
- **SC-009** `mvn -q -B verify -Dowasp.skip=true` 全绿，测试数 ≥ 1901。
- **SC-010** 仅新增 V21 双轨迁移；零新增第三方依赖；工具数量不变。

## Clarifications

> 按 `/speckit-clarify` 的思路就地澄清，不阻塞实施。

- **Q：续派为什么复用来源工单的子会话，而不是「新开子会话 + 引用旧会话」？**
  A：待办明确要求「沿用原子会话的历史」与「两次返回同一 `childSessionId`」。`AgentService.process` 在会话锁内
  先 `refreshFromStore` 再 `runWithReason`，历史由会话自身承载；换成新会话就只能靠复制历史，
  既违背「正文留在子会话」，也会让审计 `session_id` 断链。
- **Q：为什么不在 `work_orders` 上加 `parent_work_order_id` 做树，而是 `source_work_order_id` + `(parent_session_id, child_session_id)` 索引？**
  A：首版只支持同一子会话线性追问，候选查询的维度是**父会话**（`listContinuationCandidates(principal, parentSessionId)`），
  按 `(parent_session_id, child_session_id)` 分组即可得到每个子会话的链；树结构是为多层嵌套准备的，
  而对多层的支持属于 023 的跨 Agent / 深度门禁范围，不在本规格。
- **Q：为什么续派要校验「本轮交集覆盖来源快照」，而不是只校验「本轮交集非空」？**
  A：主 Agent 的上下文是第一次的全集；若只保证非空，第二次会悄悄少掉一半工具与材料，
  结论看似续上了、实际依据不全。按待办「撤权后不能继续使用失去授权的工具或历史材料」，
  少一个就拒绝、改走新开工单重新协商授权。
- **Q：并发追问为什么不在续派入口直接拒绝？**
  A：`AgentService` 已有会话条纹锁，`process` 在锁内 `refreshFromStore` 后再追加，两条追问天然串行；
  在入口另做「有一张在飞就拒」既会误伤合法的顺序调用，也需要第二套状态判断。测试用慢模型
  （每次调用 120ms）放大覆盖窗口，证明串行来自锁而非碰巧。
- **Q：索引真的需要吗？每次查库不是更简单？**
  A：需要，但只做缓存。实现里 `listContinuationCandidates` **总是**以落库视图为准
  （这样重启与索引缺失都正确），索引由终态路径维护、有界（512 条）、启动不预热。
  与待办「运行时内存索引 + 索引缺失或进程重启后从数据库补查」一致。
- **Q：为什么不新增「列可续派子会话」的内置工具？**
  A：050 的内置工具清单有计数断言；同一批次再加工具会与本规格互相干扰。候选列表走 Web 只读端点，
  `delegate_task` 只加一个可选参数，工具数量不变。
- **Q：PostgreSQL 的约束名如何确定？**
  A：V12 里 `UNIQUE` 是列内联约束，PostgreSQL 按 `<表>_<列>_key` 命名，即
  `work_orders_child_session_id_key`；脚本用 `DROP CONSTRAINT IF EXISTS`，并在验收报告写明
  「若该库约束名被手工改过，需先人工核对」这一部署前提。

## Assumptions

- `AgentService.process(session, message)` 在会话锁内先刷新存储历史再追加，因此「复用同一 `Session` 实例对象」
  与「按 id 取回再 process」等价；续派走后者（`reopenContinuationSession`），避免持有过期快照。
- 续派复用 023 的预算共享、配额、深度、写入门禁与 022 交互路由，不改其语义。
- `source_work_order_id` 是文本引用，不建外键：工单删除属扩展阶段，且 SQLite 外键在表重建时的
  兼容成本高于收益（历史行本就不回填）。
- `WorkOrder.grantedTools` 是「来源工单当时的授权快照」，撤权判定据此与**本轮** `effectiveTools` 比较。

## 范围之外

- 不支持跨 Agent 续派（`TARGET_PROFILE_MISMATCH`）；跨 Agent 本身仍由 023 门禁默认关闭。
- 不支持在 `WAITING_INPUT` 工单上「恢复后继续」；等人工答复的工单必须走完再续派。
- 不做续派链的可视化树 / 父子审计聚合；`readAudit` 仍按单张工单下钻。
- 不改管理台前端渲染与 `static/admin/**` 构建产物。
- 不做历史工单的回填与迁移补偿之外的清理。
