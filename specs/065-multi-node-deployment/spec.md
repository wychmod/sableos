# 功能规格 — 多节点高可用部署能力（清偿 `TD-003`）

**Feature**: `065-multi-node-deployment`

**Created**: 2026-12-20

**Status**: Draft

**模块**: `sableos-core`（最小协调 SPI 扩展）+ `sableos-storage`（PostgreSQL 集群协调实现）+ `sableos-boot`（条件装配与健康门禁）

**Flyway 迁移**: 预留 **V25**（PostgreSQL 集群协调表；SQLite 保持单机占位兼容）

**Input**: [TECH_DEBT.md TD-003](../../docs/TECH_DEBT.md)、[DemandAnalysis.md](../../docs/DemandAnalysis.md)、[TechnicalSolution.md](../../docs/TechnicalSolution.md)、[ROADMAP-062-065](../ROADMAP-062-065.md)。

---

## 背景与目标

SableOS v0.2.0 的默认定位是「单机、零外部中间件、SQLite」的 Agent 运行时内核。如 [TD-003](../../docs/TECH_DEBT.md) 所记录，当前有五处核心结构建立在单进程前提上：进程内条纹锁、内存态调度句柄、SQLite 单写者、内存态 `ProfileRegistry` + `WatchService`、`ThreadLocal` 上下文；此外 018–064 引入了启动孤儿运行收敛（`RunStartupReconciler`）、SSE 事件总线（`RunEventBus`）、审批恢复（`DefaultInteractionServiceImpl`）和 IM 长连接（`064`），直接部署两个副本会导致**定时任务双跑、会话丢更新、误杀别节点活跃运行、配置视图漂移、IM 重复消费**。

本规格定义多节点高可用部署模式（**opt-in**，默认关闭 `sableos.cluster.enabled=false`，单机行为 100% 不变）。首版以**共享 PostgreSQL 16+** 作为零额外中间件的协调底座，并抽象 `ClusterCoordinator` SPI 以便未来可选接入 Nacos / ETCD / Redis。

> **宪章对齐说明**：宪章原则 I 当前表述为「单二进制 fat JAR、无外部中间件依赖」。本规格默认保持单机 SQLite 模式；**开启多节点集群模式属于企业扩展阶段，进入实现前须经项目方人工评审**（详见 [ROADMAP-062-065](../ROADMAP-062-065.md)）。

---

## User Scenarios & Testing

### User Story 1 — 集群模式启动门禁、节点心跳与安全孤儿收敛（Priority: P1）

作为平台运维工程师，我希望多节点模式在误配 SQLite 时启动即失败；开启后每个节点维护独立 `nodeId` 心跳，只有当某个节点的租约真正过期失联后，其他节点才收敛其孤儿运行，绝不误杀仍在健康节点上执行的运行。

**优先级依据**: 误配 SQLite 或误杀健康节点活跃运行是多副本上线的首要灾难源。

**Independent Test**: 用两个 JVM 进程连接同一 PostgreSQL 16，验证配置 SQLite 时立即退出；正常启动后分别注册两节点，节点 A 持有活跃运行期间让节点 B 触发启动收敛/对账，确认 A 的运行零受影响；强制终止 A 并等待租约过期后，确认 B 安全收敛 A 的孤儿运行。

**Acceptance Scenarios**:

1. **Given** `sableos.cluster.enabled=true` 且数据源为 SQLite，**When** 进程启动，**Then** 启动期立即抛可读配置错误并退出（fail-fast），零端口监听。（FR-001）
2. **Given** 节点 A、B 均健康且节点 A 正执行 `run-A`，**When** 节点 B 启动或执行对账，**Then** 因 `run-A.owner_node_id == A` 且 A 心跳有效，B 绝不将 `run-A` 标为中断/失败。（FR-002、FR-003）
3. **Given** 节点 A 失联超过 `heartbeatTimeout`（默认 30s），**When** 节点 B 运行租约巡检，**Then** B 仅在原子 CAS 接管条件成立后将 A 的孤儿运行收敛为可核查终态/未知状态（衔接 057 `RECOVERABLE=UNKNOWN`）。（FR-003）

---

### User Story 2 — 跨节点会话串行化与防丢更新（TD-003 #1）（Priority: P1）

作为应用调用方，我希望同一会话的并发请求即使被负载均衡打到不同节点，也不会丢失任何一条消息或覆盖对方状态，结果与单机条纹锁一致。

**优先级依据**: 直接清偿 `TD-003 #1`（多副本下 `TD-001-B` 复现）。

**Independent Test**: 启动双节点连同一 PostgreSQL 16，向同一个 `sessionId` 并发提交两条写入请求（分别落节点 A 与节点 B），验证两轮消息全部落库不丢失，或按 `busyStrategy` 明确返回 `409 SESSION_BUSY`（绝无静默覆盖）。

**Acceptance Scenarios**:

1. **Given** 会话 `s1` 在节点 A 持有 DB 写租约期间，**When** 节点 B 收到针对 `s1` 的写入请求，**Then** 节点 B 按配置等待租约（有界超时）或在超时/立即失败策略下返回 `409 SESSION_BUSY`；保存时再以 `WHERE id=? AND history_version=?` 乐观锁 CAS 校验，杜绝 lost update。（FR-004、FR-005）

---

### User Story 3 — 分布式定时任务防双跑与 IM 单活租约（TD-003 #2 + 064）（Priority: P1）

作为业务负责人，我希望部署 2 个及以上节点后，同一个定时任务在每个触发窗口全网**只执行一次**；同一个飞书/企微/钉钉长连接渠道实例全网**只有一个主节点建立连接**，主节点宕机后备节点自动接管。

**优先级依据**: 定时任务双跑会重复发日报、重复调外部写接口；IM 双连会导致一条消息被回复两次。

**Independent Test**: 双节点同时注册同一条 `every minute` cron 任务并运行 3 个周期，核对 `task_executions` 每个时间窗仅 1 条记录；再启动同一 `channelInstanceId` 的 Stub 适配器，强制停掉主节点，验证备节点在租约过期后接管并继续收消息。

**Acceptance Scenarios**:

1. **Given** 节点 A、B 同时到达 `2026-12-21T08:00` 触发点，**When** 双方调用 `schedule_fire_claims` 抢占 `(schedule_id, fire_bucket_epoch)`，**Then** 数据库唯一约束保证仅一方成功并执行，另一方幂等跳过。（FR-006）
2. **Given** 节点 A 持有 `channel:feishu:feishu-main` 租约，**When** 节点 A 正常停机或失联超时，**Then** 节点 B 成功续抢租约并切换为 `CONNECTED` 继续消费。（FR-007）

---

### User Story 4 — 配置 / 注册表跨节点同步、跨节点取消与审批恢复（TD-003 #4）（Priority: P2）

作为管理员，我希望在任意节点上更新 Agent、沙箱白名单、Hook 规则或取消/审批某个运行，变更能快速传播到其他节点并生效，避免请求落在「不是执行节点」时报错或失效。

**优先级依据**: 消除负载均衡下的粘性依赖与配置脑裂。

**Independent Test**: 在节点 A 修改沙箱白名单与 Hook 规则后，于同步 SLA 内（默认 ≤ 5s）在节点 B 校验新策略已生效；在节点 A 发起运行，在节点 B 调 `POST /api/v1/runs/{runId}/cancel` 和 `POST /api/v1/interactions/{requestId}/respond`，验证节点 A 及时中断或安全恢复。

**Acceptance Scenarios**:

1. **Given** 节点 A 修改白名单 / Hook / Agent 配置，**When** 写库提交并递增 `cluster_config_versions`，**Then** 节点 B 通过 PostgreSQL `LISTEN/NOTIFY`（辅以周期轮询兜底）刷新本地缓存/注册表，版本号与 A 一致。（FR-008、FR-009）
2. **Given** 运行 `run-1` 在节点 A 执行，**When** 客户端在节点 B 调用取消接口，**Then** 节点 B 写库标记取消并广播事件，节点 A 收到后中断运行并落唯一终态。（FR-010）
3. **Given** 交互审批挂起在数据库，**When** 用户在节点 B 提交 `APPROVE`，**Then** 经 DB CAS 原子认领恢复权后安全续跑（无论落在 A 还是 B，同一审批至多恢复执行一次）。（FR-011）

---

### User Story 5 — 跨节点 SSE 订阅、链路追踪与本地盘 fail-closed 边界（TD-003 #5）（Priority: P2）

作为开发者与运维，我希望在多节点模式下 `traceId` 能贯通跨节点请求与审计，SSE 支持断线重连与跨节点观测；同时对尚未共享化的本地磁盘能力（025 文件保护 / 本地 `MEMORY.md`）明确 fail-closed 边界，防止静默写到不同容器的本地盘。

**Independent Test**: 跨节点传递 W3C `traceparent` 核对同 `traceId` 汇总全部审计；在节点 B 连接节点 A 运行的 SSE 事件流核对事件顺序与唯一终态；在未声明共享存储/节点亲和的多节点配置下调用本地 `MEMORY.md` 写入验证启动告警或清晰拒绝。

**Acceptance Scenarios**:

1. **Given** 多节点模式未显式开启 `local-fs-shared-confirmed` 且使用本地 `MarkdownMemoryStore` 或本地任务工作区，**When** 跨节点访问对应资源，**Then** 启动期告警/策略拦截（推荐使用 PostgreSQL/Mem0 等共享后端，任务工作区带 `owner_node_id` 校验，非属主节点拒绝直写）。（FR-013、FR-014）

---

### Edge Cases

- **网络抖动与脑裂保护**：所有租约续约与关键写操作（会话保存、运行终态、定时任务结算、IM 出站）均带单调 `fencing_token`（租约代数），旧主节点恢复后凭过期 token 写入必须被 DB 拒绝，防止双主写脏数据。
- **PostgreSQL `LISTEN/NOTIFY` 连接断开**：通知通道仅作低延迟加速，**不能**作为唯一可靠性保证；每个节点固定周期（默认 `3s`）轮询版本表/取消标记/心跳作为兜底，通知丢失仍可在 SLA 内收敛。
- **时钟漂移**：租约过期与 `fire_bucket_epoch` 判定统一以 **PostgreSQL 服务端 `CURRENT_TIMESTAMP`** 为唯一时钟源，不信任各应用节点本地系统时钟。
- **滚动升级与版本混合**：Flyway 迁移采用「向后兼容（先加列/表、再切代码）」策略；启动时若 DB 版本高于本节点期望则警告或按 `sableos.cluster.strict-schema-check` 拒绝混跑。
- **优雅停机（Drain）**：收到停机信号后立即标记 `DRAINING`、停止抢占新定时/IM 租约、主动释放自身已持租约（缩短备节点接管延迟），在有界超时内收敛活跃请求。
- **单机回归零退化**：`sableos.cluster.enabled=false` 时不启用任何集群轮询线程、不启动 `LISTEN` 连接，零额外性能开销。

---

## Requirements

### Functional Requirements

- **FR-001** 新增 `sableos.cluster.*` 配置（默认 `enabled: false`）；当 `enabled=true` 时强制校验数据源为 PostgreSQL 16+，检测到 SQLite 或非支持驱动立即 fail-fast 拒绝启动。
- **FR-002** 定义 `ClusterCoordinator` SPI（节点注册/心跳、租约获取/续约/释放带 `fencing_token`、配置版本广播/监听）并提供基于 PostgreSQL 的默认实现（`JdbcPostgresClusterCoordinator`）；预留未来接入 Nacos / ETCD / Redis 的扩展点。
- **FR-003** `runs` 表新增 `owner_node_id`、`lease_expires_at`、`cancel_requested_at`、`fencing_token`（V25）；`RunStartupReconciler` 与后台巡检在集群模式下**只收敛已失联节点的过期运行**，健康节点活跃运行零误杀。
- **FR-004** 会话写路径在集群模式下使用 DB 级会话租约（`cluster_leases`，键 `session:<sessionId>`）保护执行临界区，支持 `WAIT`（默认有界等待）与 `REJECT`（直接 `409 SESSION_BUSY`）两种并发策略。
- **FR-005** 利用 `V8` 已有的 `sessions.history_version` 实现存储层乐观锁 CAS（`UPDATE sessions SET ..., history_version = history_version + 1 WHERE id = ? AND history_version = ?`），冲突时显式失败/重试，杜绝跨节点 lost update。
- **FR-006** `AgentScheduler` 在集群模式下每次触发先向 `schedule_fire_claims` 原子插入 `(schedule_id, fire_bucket_epoch)`（唯一约束 + 租约）；同一时间窗全网最多执行 1 次；执行节点失联后按对账策略标记 `UNKNOWN`/失败而不盲目重放有副作用任务。
- **FR-007** 064 企业 IM 入站渠道在集群模式下按 `channel:<type>:<instanceId>` 获取单活租约，持锁节点才建立长连接，租约过期或原主 `DRAINING` 时备节点自动接管。
- **FR-008** 配置与注册表同步：沙箱白名单、Hook 规则、通知渠道、知识库元数据和 Agent 定义（支持 DB 快照表或受控共享目录模式）每次变更递增 `cluster_config_versions`，通过 `LISTEN/NOTIFY` + 周期轮询同步至全部健康节点。
- **FR-009** 集群模式下禁用本地 `WatchService` 作为多节点唯一真相源（仅在显式配置 `agent-registry-mode=shared-fs-single-writer` 时由单写者节点同步入库）。
- **FR-010** 跨节点取消：`POST /api/v1/runs/{runId}/cancel` 写 `runs.cancel_requested_at` 并广播 `run.cancel`；执行节点收到通知或心跳检测时立即触发 `CancellationToken` 并写唯一终态。
- **FR-011** 跨节点审批恢复：`POST /api/v1/interactions/{requestId}/respond` 可在任意节点受理，通过 DB CAS 原子认领执行权后从持久化 `suspended_state_json` 恢复运行，保证同一决定至多恢复一次。
- **FR-012** 跨节点 SSE：支持 `lastSeq` 补发；在无负载均衡粘性会话时，经共享 `run_events` 表或 PG `NOTIFY` 中继向订阅节点转发事件，保证序号单调与 `RUN_TERMINAL` 唯一（可按开关控制是否启用共享事件落库以平衡写放大）。
- **FR-013** 本地存储边界保护：025 任务工作区记录 `owner_node_id`，非属主节点拒绝直接操作；多节点模式下使用本地 `MarkdownMemoryStore` 启动期发出强警告（或按 `strict-shared-storage=true` 拒绝启动），推荐切换共享 DB / Mem0。
- **FR-014** 跨节点链路追踪：HTTP 响应与内部/中继事件完整传播 W3C `traceparent`（复用 `TraceParent`），同一 `traceId` 可在 `/api/v1/audit/traces/{traceId}` 汇总多节点产出的全部审计行。
- **FR-015** 双轨 Flyway **V25** 迁移（PostgreSQL 创建全部集群表与新列/索引；SQLite 分支保持兼容占位或仅加可空默认列以保持版本号严格对齐）。

### Flyway V25 数据模型（PostgreSQL）

| 表 / 列变更 | 关键字段 | 说明 |
| --- | --- | --- |
| `cluster_nodes` | `node_id` (PK), `hostname`, `status` (`UP`/`DRAINING`/`DOWN`), `started_at`, `last_heartbeat_at`, `version` | 节点登记与存活心跳（时间以 PG `CURRENT_TIMESTAMP` 为准） |
| `cluster_leases` | `lease_key` (PK), `owner_node_id`, `fencing_token`, `acquired_at`, `expires_at` | 通用租约（会话 / IM 单活 / 索引重建等） |
| `schedule_fire_claims` | `id` (PK), `schedule_id`, `fire_bucket_epoch`, `owner_node_id`, `fencing_token`, `status`, `claimed_at`, `finished_at` | 唯一约束 `(schedule_id, fire_bucket_epoch)` 防定时双跑 |
| `cluster_config_versions` | `scope` (PK: `agents`/`sandbox`/`hooks`/`channels`/`kb`), `version` (BIGINT), `updated_by_node`, `updated_at` | 全局配置版本号，驱动缓存/注册表失效刷新 |
| `runs` 扩列 | `owner_node_id`, `lease_expires_at`, `cancel_requested_at`, `fencing_token` | 区分活跃归属与孤儿收敛、支持跨节点取消 |

### 配置项样例

```yaml
sableos:
  cluster:
    enabled: false
    node-id: ${HOSTNAME:local-node}
    heartbeat-interval: 5s
    heartbeat-timeout: 30s
    lease-duration: 20s
    config-poll-interval: 3s
    session-busy-strategy: WAIT       # WAIT | REJECT
    session-lock-wait-timeout: 15s
    agent-registry-mode: db-synced    # db-synced | shared-fs-single-writer
    strict-shared-storage: false
    shared-sse-events: false          # true 时支持无粘性负载均衡跨节点 SSE
```

---

## Success Criteria

- **SC-001** `sableos.cluster.enabled=true` + SQLite 100% 启动期快速失败；双 JVM 共享 PostgreSQL 16 下节点 A 活跃运行绝不被节点 B 误收敛，节点 A 失联超时后由 B 准确收敛。（FR-001 ~ FR-003）
- **SC-002** 双节点并发写同一会话压测 100 轮：消息零丢失、零静默覆盖（CAS 冲突可控处理）。（FR-004、FR-005）
- **SC-003** 双节点同挂 5 条高频定时任务连跑 3 个窗口：每个窗口 `schedule_fire_claims` 唯一、执行次数恒为 1。（FR-006）
- **SC-004** 双节点共享 IM 实例：任意时刻最多 1 个节点处于 `CONNECTED`，主节点强杀后备节点在 `<= leaseDuration + heartbeatInterval` 内完成接管。（FR-007）
- **SC-005** 跨节点白名单/Hook/Agent 更新在 `<= 5s` 内同步生效；跨节点取消与审批恢复准确率 100%、零重复执行。（FR-008 ~ FR-012）
- **SC-006** 单机模式（`enabled=false`）全量既有测试零退化、零额外集群线程。（回归保障）

---

## Assumptions & 跨规格衔接

- 多节点部署的前提是企业已自备高可用 PostgreSQL 16+ 实例（主备/Patroni/云托管 RDS）。
- 完整 RBAC / SSO / 多租户与容器级隔离不在本规格范围，仍按后续独立治理规格推进。
- 若未来需要跨机房/大规模服务发现（Nacos / ETCD / Redis），仅需为 `ClusterCoordinator` SPI 新增对应实现模块，无需重写核心调度与会话语义。

---

## Harness 与完成门禁

### 验收用例（须真实双 JVM + 共享 PostgreSQL 16 实跑）

| 用例 | 优先级与类型 | 需求追溯 | 前置与测试数据 | 执行步骤 | 通过判据 | 实跑状态 |
| --- | --- | --- | --- | --- | --- | --- |
| TC-065-01 · SQLite 拒绝与健康节点保护 | P1 / 安全、启动 | FR-001 ~ FR-003、SC-001 | SQLite 误配用例 + 双 JVM 共享 PG 16 | 校验 SQLite fail-fast；A 持长运行期间重启 B；强杀 A 等超时 | SQLite 拒启；B 不误杀 A 活跃运行；A 超时后 B 准确收敛 | 待实现 |
| TC-065-02 · 跨节点会话并发防丢更新 | P1 / 并发、多副本 | FR-004、FR-005、SC-002 | 双 JVM 共享 PG 16 | 并发 50 轮分别打向 A/B 同一 `sessionId`，覆盖 `WAIT` 与 `REJECT` | `WAIT` 下消息一条不丢；`REJECT` 下明确 `409 SESSION_BUSY`；强插过期 `history_version` 被 CAS 拦截 | 待实现 |
| TC-065-03 · 分布式定时任务防双跑 | P1 / 并发、多副本 | FR-006、SC-003 | 双 JVM 同时挂相同 cron | 连跑 3 个触发窗口并核对 `schedule_fire_claims` 与 `task_executions` | 每窗口全局仅执行 1 次 | 待实现 |
| TC-065-04 · IM 单活租约与 fencing 保护 | P1 / 故障转移 | FR-007、SC-004 | 双 JVM + Stub 渠道实例 | 强杀持锁 A，观察 B 接管；模拟旧 token 写回 | 任意时刻仅 1 个 `CONNECTED`；过期 `fencing_token` 写回被拒绝 | 待实现 |
| TC-065-05 · 配置同步、跨节点取消与审批 | P1 / 集成、多副本 | FR-008 ~ FR-012、SC-005 | 双 JVM 共享 PG 16 | A 改白名单/Hook → B 校验生效；A 运行 → B 取消；A 挂起审批 → B 批准；跨节点 SSE 断线重连 | 配置 `<= 5s` 同步；取消与审批恢复仅生效 1 次；SSE 无重复无漏终态 | 待实现 |
| TC-065-06 · 单机零退化与本地盘边界 | P2 / 回归、边界 | FR-013 ~ FR-015、SC-006 | 默认单机 SQLite + 双节点无共享盘配置 | 跑全量既有测试；校验非属主节点写工作区拒绝与 `traceId` 跨节点汇总 | 单机全绿零集群线程；非属主拒绝；跨节点 `traceId` 完整串联 | 待实现 |

### 完成检查表

- [ ] **H0 开工与依赖** 完成宪章原则 I 适用性人工评审；核对 `TD-003` 全部 5 项清单与 PostgreSQL 16+ 前置。
- [ ] **H1 设计保真** 核对 `fencing_token`、PG 服务端时钟、单机默认零变化、本地盘 fail-closed。
- [ ] **H2 跨功能回归** 回归 `RunCoordinator*Test`、`DefaultInteractionServiceTest`、`AgentScheduler*Test`、`SessionConcurrencyTest`。
- [ ] **H3 依赖核实** 确认无强制新增中间件；验证 PG `LISTEN/NOTIFY` 在连接池（HikariCP）下的独立连接管理与重连行为。
- [ ] **H4 全局不变量** 无 `synchronized` 阻塞 IO、不注册第二个 `TaskDecorator`、`traceparent` 跨节点透传、双轨 V25 对齐。
- [ ] **H5 实现质量** `mvn -B clean verify` 全绿 + 双 JVM PostgreSQL 16 多副本集成测试真实实跑全绿（不得只用单 JVM 内存 mock 代替）。
- [ ] **H6 验收与留证** 补齐 `acceptance-report.md` 并在 `docs/TECH_DEBT.md` 逐项勾选销账 `TD-003`。
