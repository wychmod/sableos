# Tasks — 让只读子会话接着工作（续派工单，054-delegation-continuation）

**Status**: 全部实现，全量门禁绿

> 按 [spec.md](./spec.md) 的 FR-001 ~ FR-023 与 [plan.md](./plan.md) 的落点拆分。
> 顺序：T1 基线核对 → T2 US-A 迁移与领域字段（其余一切的地基）→ T3~T5 US1 续派主链路
> → T6~T8 US2 拒绝矩阵与撤权 → T9~T11 US3 候选查询与端点 → T12~T13 US4 并发 → T14 收尾。
> 每步用 `mvn -B -o -pl <module> -am test -Dtest=<Class>` 单点验证，最后跑全量 `verify`。

## 1. 开工与基线（H0）

- [x] T001 核对基线（`9f7d560`）：`work_orders.child_session_id` 在 V12 里是**列内联 UNIQUE**、
      `child_run_id` 也是 `UNIQUE`、`(parent_run_id, idempotency_key)` 有命名唯一约束；
      当前迁移最高版本是 **V20**（`temporary artifacts`），双轨目录 `db/migration/{sqlite,postgresql}/` 均在；
      `SessionManager.childSessionId(channel, user, target, workOrderId)` 由工单号派生；
      `AgentService.process` 在会话条纹锁内 `refreshFromStore` 后追加。
      确认**无新增依赖**、**新增一个工具参数但工具数量不变**。

## 2. 迁移 V21 与领域字段（US-A，FR-001、FR-002；一切的前提）

- [x] T002 [US-A] 新增 `sableos-storage/src/main/resources/db/migration/sqlite/V21__work_order_continuations.sql`：
      `DROP TABLE IF EXISTS work_orders_v21` → 建新表（`child_run_id` 保留 UNIQUE、`child_session_id` 仅 NOT NULL、
      新增可空 `source_work_order_id`、保留 `uq_work_orders_parent_idempotency`）→
      `INSERT ... SELECT` 显式列全量搬数（新列填 NULL）→ `DROP TABLE work_orders` → `RENAME` →
      重建 4 条旧索引 + 新增 `(parent_session_id, child_session_id)`、`(source_work_order_id)`。
      整个过程在 Flyway 事务内，脚本可重复执行。
- [x] T003 [US-A] 新增 `.../postgresql/V21__work_order_continuations.sql`：
      `DROP CONSTRAINT IF EXISTS work_orders_child_session_id_key`、`ADD COLUMN IF NOT EXISTS source_work_order_id VARCHAR(64)`、
      两条 `CREATE INDEX IF NOT EXISTS`；注释写明约束名推导依据与「手工改过名需人工核对」的前提。
- [x] T004 [US-A] `WorkOrder` 新增第 30 个分量 `sourceWorkOrderId`，保留 29 参兼容构造（委托 `null`），
      `withStatus` 透传；`WorkOrderRequest` 改为 9 参规范构造 + 8 参兼容构造，空白归一为 `null`，新增 `isContinuation()`。
- [x] T005 [US-A] `WorkOrderStore` 新增 `findByParentSessionId` / `findByChildSessionId`；
      `WorkOrderEntity` 加列映射、`WorkOrderRepository` 加两个按会话的正/倒序查询、`JpaWorkOrderStore` 实现并双向映射。
- [x] T006 [US-A] `WorkOrderContinuationMigrationTest`（真 SQLite + 真 Flyway，每用例独立库）：
      V20→V21 跑到 `21` 且列存在、`child_session_id` 去唯一后同会话可插两张、`child_run_id` 仍拒重复、
      `(parent_run_id, idempotency_key)` 仍拒重复、历史行读回且 `source` 为 NULL / 链按正序可查、
      迁移脚本重跑不报错、PG 脚本静态核对四条关键语句齐全。**7 条。**

## 3. US1 — 同一子会话上追问（P1，FR-003 ~ FR-005）

- [x] T007 [US1] 新增 `ContinuationRejectionReason`（8 值：`SOURCE_NOT_FOUND` / `SOURCE_SESSION_MISMATCH` /
      `SOURCE_OWNER_MISMATCH` / `SOURCE_NOT_COMPLETED` / `SOURCE_NOT_READ_ONLY` / `CHILD_SESSION_UNUSABLE` /
      `TARGET_PROFILE_MISMATCH` / `SOURCE_GRANT_REVOKED`）；`DelegationConflictException` 增加 `detail` 与 3 参构造（旧 2 参委托 `null`）；
      `DelegationRejectionReason` 增加 `CONTINUATION_NOT_ELIGIBLE`。
- [x] T008 [US1] `DefaultDelegationServiceImpl`：`dispatch` 在**幂等重放之后**分支 `resolveContinuation`；
      有来源时不分配任务工作区、`childSessionId` 直接取 `source.childSessionId()`、工单末位填 `sourceWorkOrderId`；
      `openChildRun` 走 `reopenContinuationSession`（`sessionManager.get(id)`，缺失/归档抛 `CHILD_SESSION_UNUSABLE`）；
      子上下文工具授权取**本轮** `plan.grant().effectiveTools()`，绝不复用快照。
- [x] T009 [US1] `DelegationTools.delegate_task` 新增可选参数 `sourceWorkOrderId`（末位），透传 9 参 `WorkOrderRequest`；
      模型可见描述补充续派口径（同一主会话、同一主体、已完成只读、同一子会话追加）。
- [x] T010 [US1] `DelegationContinuationTest#continuationReusesChildSessionAndCarriesHistory`：
      真 `AgentService` + 假模型（记录每会话 messages）→ 同 `childSessionId`、异 `workOrderId`/`childRunId`、
      第二次 messages 含第一次问答、第一次不含第二次；`#chainedContinuationsAppendInOrder` 连追两次共 3 张工单、历史按序。

## 4. US2 — fail-closed 拒绝矩阵（P1，FR-006 ~ FR-013）

- [x] T011 [US2] `resolveContinuation` 依序校验：来源存在 → 父会话归属 → 主体一致 → `COMPLETED` → 只读快照
      （目录里消失的工具按不可续派）→ 本轮交集覆盖快照 → 目标 Agent 一致 → 子会话可用。
- [x] T012 [US2] `requireSourceToolsStillGranted`：`source.grantedTools()` 必须全部落在本轮 `effectiveTools()`，
      否则 `SOURCE_GRANT_REVOKED`（不是「有交集就行」，也不是「用剩下的接着跑」）。
- [x] T013 [US2] `DelegationContinuationTest`：`continuationRejectionMatrix`（其他父会话 / 其他主体 / 非 COMPLETED /
      含写工具 / 子会话归档 / 来源不存在，6 类）、`revocationMakesSourceIneligible`、`continuationTargetMustMatchSource`；
      每条都断言零子运行、零新工单、零额外模型调用。

## 5. US3 — 候选查询与只读端点（P2，FR-014 ~ FR-018、FR-022）

- [x] T014 [US3] 新增端口 `DelegationContinuationIndex` + `ContinuationView(workOrderId, childSessionId, status, finishedAt, summary, continuationCount)`；
      `DefaultDelegationServiceImpl` 实现之：`listContinuationCandidates` 走 `requireAuthenticated` → 空白即空 → 会话不存在即空 →
      `requireSessionAccess(READ)` → **始终** `findByParentSessionId` 取事实源 → `toCandidates`（按子会话取最新、只留 COMPLETED 只读、
      `truncate(resultSummary)`、`chain.size()`、按 `finishedAt` 倒序）。
- [x] T015 [US3] 运行期索引 `ConcurrentHashMap<parentSessionId, ContinuationView>`，上限 512 条，启动不预热；
      `finish` 时对可续派终态写入、否则按子会话移除；保留 `continuationIndexSnapshot()` 便于诊断与用例。
- [x] T016 [US3] `sableos-boot` 的 `DelegationConfiguration` 增加 `DelegationContinuationIndex` Bean
      （因 `DelegationService` 工厂方法返回类型隐去了实现，需显式转型并给出失败信息）。
- [x] T017 [US3] Web：新增 `ContinuationViewDto` / `ContinuationListView`（`Instant` → ISO 文本，不含原始历史）；
      `WorkOrderApiController` 保留 1 参构造 + 新增 2 参 `@Autowired` 构造，新增
      `GET /api/v1/sessions/{sessionId}/delegations/continuations`（索引未装配返回空列表，不伪造可续派）。
- [x] T018 [US3] 用例：`continuationCandidatesComeFromDatabaseWhenIndexMissing`（新实例空索引仍正确）、
      `continuationCandidatesEnforceSessionAccess`（403 / 不存在按空）、`candidatesExcludeFailedAndWritable`、
      `WorkOrderApiControllerTest` 的 200（5 字段信封 + `count` + 无 `messages`）与 403 两条。

## 6. US4 — 并发追问串行（P2，FR-019、FR-020）

- [x] T019 [US4] 续派不新增会话锁；依赖 `AgentService` 的 64 条纹 `ReentrantLock` + 锁内 `refreshFromStore`
      保证「读快照 → 追加 → 整列保存」串行。
- [x] T020 [US4] `DelegationContinuationTest#concurrentContinuationsSerializeHistory`：两虚拟线程、独立 `parentRunId`、
      假模型每次调用 120ms 放大覆盖窗口；断言历史恰为「基线 + 两轮问答」、每条追问后紧跟答复、
      两张工单各自独立 `childRunId` 且指向同一子会话。

## 7. 既有夹具与门禁适配

- [x] T021 `MemoryWorkOrderStore` 实现两个新查询、全部拷贝构造透传 `sourceWorkOrderId`（含终态拷贝）；
      `DefaultDelegationServiceTest.LoserStore` 补委托。
- [x] T022 `DelegationToolsTest` 调用点与反射签名随第 6 个参数更新，新增
      `delegateTaskPassesSourceWorkOrderId`、`delegateTaskDescriptionDocumentsContinuation`；
      `ToolSandboxWiringTest` 的豁免签名同步为 6 参 `delegateTask` 并补写理由。
- [x] T023 回归：`DefaultDelegationServiceTest` 21、`DelegationPolicyTest` 12、`DelegationQuotaManagerTest` 3、
      `JpaWorkOrderStoreTest` 4、`ToolAttributesClassificationTest` 4 全部保持通过，断言强度不削弱。

## 8. 收尾

- [x] T024 `mvn -q -o -B spotless:apply`；`mvn -q -B verify -Dowasp.skip=true` 全绿；
      Surefire 测试数 ≥ 1901（基线），Failsafe 8。计数取自 `TEST-*.xml` 的 `tests` 属性。
- [x] T025 交回协调者：结论、用例数、命令与结果、已知遗留（PostgreSQL 仅静态核对）写进
      [acceptance-report.md](./acceptance-report.md)；不合并、不 push、不建 PR、不改 `AGENTS.md`。
