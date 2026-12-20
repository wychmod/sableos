# Tasks — 多节点高可用部署能力（065-multi-node-deployment）

**Status**: 待人工评审计划与宪章原则 I 后实施

> **重要前置**：正式启动任何代码任务前，必须先完成 `T001`（宪章原则 I 适用性人工评审）。验收阶段必须真实运行**双 JVM + 共享 PostgreSQL 16** 集成测试，严禁仅用单 JVM 内存 mock 代替。

## 1. 开工与依赖（H0）

- [ ] T001 **【人工评审门禁】** 完成宪章原则 I 适用性评审：确认默认 `sableos.cluster.enabled=false` 保持单机 SQLite 零外部中间件，并由项目方拍板是否同步修订 `.specify/memory/constitution.md` 的部署口径。
- [ ] T002 核对 `docs/TECH_DEBT.md` 的 `TD-003` 全部 5 项清单、`V8__runs_and_audit_run_id.sql` 中 `sessions.history_version` 既有列、PostgreSQL 16+ 环境前置及 HikariCP 之外的 `LISTEN/NOTIFY` 独立连接方案。

## 2. US1 — 启动门禁、节点心跳与安全孤儿收敛（P1，FR-001 ~ FR-003、FR-015）

- [ ] T003 [US1] 在 `sableos-core/cluster/` 定义 `ClusterCoordinator` SPI、`ClusterLease`、`ClusterEventBus`、`ClusterNodeIdentity`、`FencingTokenException` 与单机默认 `NoopClusterCoordinator`。
  - **预期落点**：`sableos-core/src/main/java/com/sableos/core/cluster/`。
- [ ] T004 [US1] 编写双轨 Flyway **V25** 迁移：PostgreSQL 创建 `cluster_nodes`、`cluster_leases`、`schedule_fire_claims`、`cluster_config_versions` 并为 `runs` 扩列（`owner_node_id`、`lease_expires_at`、`cancel_requested_at`、`fencing_token`）；SQLite 分支保持兼容占位/可空默认列对齐版本号。
  - **预期落点**：`sableos-storage/src/main/resources/db/migration/{postgresql,sqlite}/V25__cluster_coordination.sql`。
- [ ] T005 [US1] 实现 `JdbcPostgresClusterCoordinator`（节点注册、心跳、租约获取/续约/释放与单调 `fencing_token`；所有时间判定统一采用 PG 服务端 `CURRENT_TIMESTAMP`；阻塞 IO 禁 `synchronized`）。
  - **预期落点**：`sableos-storage/src/main/java/com/sableos/storage/cluster/JdbcPostgresClusterCoordinator.java`。
- [ ] T006 [US1] 实现 `ClusterConfiguration`（条件装配、SQLite 误配 fail-fast `ApplicationRunner`、优雅停机 `DRAINING` 与释放租约钩子）及安全 `RunStartupReconciler`（只收敛已失联节点过期运行，健康节点零误杀）。
  - **预期落点**：`sableos-boot/src/main/java/com/sableos/boot/cluster/ClusterConfiguration.java`、`sableos-boot/src/main/java/com/sableos/boot/run/RunStartupReconciler.java`。

## 3. US2 — 跨节点会话串行化与防丢更新（P1，FR-004 / FR-005，TD-003 #1）

- [ ] T007 [US2] 在 `AgentService` 接入集群模式下的会话写租约（`session:<sessionId>`），支持 `WAIT`（默认有界等待）与 `REJECT`（直接 `409 SESSION_BUSY`）策略。
  - **预期落点**：`sableos-core/src/main/java/com/sableos/core/agent/AgentService.java`。
- [ ] T008 [US2] 在 `JpaSessionManager` 实现基于既有 `sessions.history_version` 的乐观锁 CAS 更新（`WHERE id = ? AND history_version = ?`），冲突时显式失败或受控重试，杜绝跨节点 lost update。
  - **预期落点**：`sableos-storage/src/main/java/com/sableos/storage/JpaSessionManager.java`。
- [ ] T009 [US2] 编写单机/存储层乐观锁 CAS 与 `fencing_token` 拒绝旧主写回单测（覆盖 `WAIT`、`REJECT` 与过期版本号拦截）。
  - **预期落点**：`sableos-storage/src/test/java/com/sableos/storage/cluster/`。

## 4. US3 — 分布式定时任务防双跑与 IM 单活租约（P1，FR-006 / FR-007，TD-003 #2 + 064）

- [ ] T010 [US3] 实现 `JpaScheduleFireClaimStore` 并接入 `AgentScheduler`：触发前原子抢占 `(schedule_id, fire_bucket_epoch)` 唯一窗口，执行节点失联后按对账策略标记 `UNKNOWN` 而不盲目重放。
  - **预期落点**：`sableos-storage/src/main/java/com/sableos/storage/cluster/JpaScheduleFireClaimStore.java`、`sableos-core/src/main/java/com/sableos/core/scheduler/AgentScheduler.java`。
- [ ] T011 [US3] 为 `064` 企业 IM 入站渠道与 `063` 索引重建任务接入 `ClusterLease` 单活租约（键 `channel:<type>:<instanceId>` / `kb:rebuild:<kbId>`），主节点停机或失联后备节点自动接管。
  - **预期落点**：`sableos-core/src/main/java/com/sableos/core/channel/`、`sableos-boot/src/main/java/com/sableos/boot/cluster/`。
- [ ] T012 [US3] 确保关键写路径（会话保存、运行终态、定时结算、IM 出站前）携带并核验 `fencing_token`，过期 token 一律拒绝。
  - **预期落点**：`sableos-storage/src/main/java/com/sableos/storage/cluster/`、`sableos-core/src/main/java/com/sableos/core/run/RunCoordinator.java`。

## 5. US4 — 配置同步、跨节点取消与审批恢复（P2，FR-008 ~ FR-011，TD-003 #4）

- [ ] T013 [US4] 实现 `PgListenNotifyEventBus`：独立于 HikariCP 池的专用 JDBC 长连接监听 + 指数退避自动重连，严禁把 `LISTEN` 作为唯一可靠性来源。
  - **预期落点**：`sableos-storage/src/main/java/com/sableos/storage/cluster/PgListenNotifyEventBus.java`。
- [ ] T014 [US4] 实现 `ClusterConfigVersionStore` 与 `3s` 周期轮询兜底：Agents / Sandbox / Hooks / Channels / KB 变更递增 `cluster_config_versions` 并广播失效刷新（SLA `<= 5s`）。
  - **预期落点**：`sableos-storage/src/main/java/com/sableos/storage/cluster/ClusterConfigVersionStore.java`、`sableos-boot/src/main/java/com/sableos/boot/cluster/`。
- [ ] T015 [US4] 在集群模式下禁用 `ProfileRegistry` 本地 `WatchService` 作为唯一真相源（仅 `agent-registry-mode=shared-fs-single-writer` 时单写者同步入库）。
  - **预期落点**：`sableos-core/src/main/java/com/sableos/core/profile/ProfileRegistry.java`。
- [ ] T016 [US4] 实现跨节点取消：任一节点 `POST /api/v1/runs/{runId}/cancel` 写 `runs.cancel_requested_at` 并广播 `run.cancel`，属主节点触发 `CancellationToken` 并落唯一终态。
  - **预期落点**：`sableos-core/src/main/java/com/sableos/core/run/RunCoordinator.java`、`sableos-web/src/main/java/com/sableos/web/api/RunApiController.java`。
- [ ] T017 [US4] 实现跨节点审批恢复：`DefaultInteractionServiceImpl` 在受理 `respond` 时通过 DB CAS 原子认领恢复权，确保同一审批跨任意节点至多恢复执行一次。
  - **预期落点**：`sableos-core/src/main/java/com/sableos/core/interaction/DefaultInteractionServiceImpl.java`。

## 6. US5 — 跨节点 SSE、链路追踪与本地盘 fail-closed（P2，FR-012 ~ FR-014，TD-003 #5）

- [ ] T018 [US5] 实现可选跨节点 SSE 事件中继（`sableos.cluster.shared-sse-events`）：支持 `lastSeq` 补发，保证序号单调与 `RUN_TERMINAL` 唯一；默认关闭避免单机/粘性部署写放大。
  - **预期落点**：`sableos-core/src/main/java/com/sableos/core/run/RunEventBus.java`、`sableos-storage/src/main/java/com/sableos/storage/cluster/`。
- [ ] T019 [US5] 核验 W3C `traceparent` 跨节点 HTTP/内部事件完整透传，确认 `/api/v1/audit/traces/{traceId}` 可跨节点汇总全部审计行。
  - **预期落点**：`sableos-core/src/main/java/com/sableos/core/trace/TraceParent.java`、`sableos-boot/src/test/java/com/sableos/boot/cluster/`。
- [ ] T020 [US5] 落实本地盘 fail-closed 边界：`025` 任务工作区校验 `owner_node_id` 拒绝对非属主节点直写；集群模式使用本地 `MarkdownMemoryStore` 时启动强告警或按 `strict-shared-storage=true` 拒绝启动。
  - **预期落点**：`sableos-core/src/main/java/com/sableos/core/filechange/`、`sableos-boot/src/main/java/com/sableos/boot/cluster/ClusterConfiguration.java`。

## 7. 验收与 Harness 门禁（TC-065-01 ~ TC-065-06，H1 ~ H6）

- [ ] T021 搭建真实**双 JVM 子进程 + 共享 PostgreSQL 16** 集成测试夹具 `MultiNodeClusterIT`（严禁单 JVM 内存 mock 代替）。
  - **预期落点**：`sableos-boot/src/test/java/com/sableos/boot/cluster/MultiNodeClusterIT.java`。
- [ ] T022 实跑 `TC-065-01`（SQLite 拒启、健康节点零误杀、强杀超时收敛）与 `TC-065-02`（双节点 50+ 轮并发写同一会话、`WAIT`/`REJECT` 与过期 `history_version` CAS 拦截）。
- [ ] T023 实跑 `TC-065-03`（双节点 5 条高频 cron × 3 个窗口防双跑）与 `TC-065-04`（IM 单活租约接管与过期 `fencing_token` 拒绝写回）。
- [ ] T024 实跑 `TC-065-05`（`<= 5s` 配置同步、跨节点取消与审批恢复仅生效 1 次、跨节点 SSE 断线重连）与 `TC-065-06`（非属主写工作区拒绝与 `traceId` 跨节点汇总）。
- [ ] T025 单机零退化与全局门禁：回归 `RunCoordinator*Test`、`DefaultInteractionServiceTest`、`AgentScheduler*Test`、`SessionConcurrencyTest`、`ArchitectureTest`，确认 `enabled=false` 零额外集群线程且 `mvn -B clean verify` 全绿。
- [ ] T026 验收留证与销账：产出 `specs/065-multi-node-deployment/acceptance-report.md`，记录双 JVM PostgreSQL 16 实跑日志与 `TEST-*.xml` 精确测试数，并在 `docs/TECH_DEBT.md` 逐项勾选销账 `TD-003`。
