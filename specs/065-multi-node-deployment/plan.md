# 实施计划 · 多节点高可用部署能力（清偿 `TD-003`）

**Feature** `065-multi-node-deployment` · **工作分支** `docs/p2-specs` · **日期** 2026-12-20 · **输入** [规格](spec.md)

## Summary

交付 **opt-in** 的多节点高可用部署模式（默认 `sableos.cluster.enabled=false`，单机 SQLite 行为 100% 不变且零额外线程），以共享 **PostgreSQL 16+** 作为零额外中间件的协调底座，抽象 `ClusterCoordinator` SPI 预留未来 Nacos / ETCD / Redis 扩展点。通过双轨 Flyway **V25** 迁移引入 `cluster_nodes`、`cluster_leases`、`schedule_fire_claims`、`cluster_config_versions` 与 `runs` 归属/租约/取消/fencing 扩列，完整清偿 `TD-003` 五项单机假设并收口 `064` IM 长连接单活租约与 `063` 索引重建租约。

> [!IMPORTANT]
> **人工评审检查点（开工前必过）**：宪章原则 I 当前表述为「单二进制 fat JAR、无外部中间件依赖」。本规格默认保持单机 SQLite 零外部依赖，仅在显式开启 `sableos.cluster.enabled=true` 时要求企业自备 PostgreSQL 16+。**正式编码前必须完成项目方人工评审，确认是否同步修订宪章原则 I 的部署口径。**

- **US1（P1）** 启动期 SQLite fail-fast 门禁、节点心跳（PG 服务端 `CURRENT_TIMESTAMP` 为唯一时钟源）与安全孤儿运行收敛（零误杀健康节点活跃运行）。
- **US2（P1）** DB 级会话写租约（`WAIT` / `REJECT 409 SESSION_BUSY`）+ 复用 `V8` `sessions.history_version` 存储层乐观锁 CAS（清偿 `TD-003 #1`）。
- **US3（P1）** `schedule_fire_claims` 唯一窗口抢占防定时双跑（清偿 `TD-003 #2`）+ `064` IM 长连接单活租约与 `fencing_token` 保护。
- **US4（P2）** `cluster_config_versions` + PG `LISTEN/NOTIFY`（独立连接管理）辅以周期轮询兜底的跨节点配置/注册表同步（清偿 `TD-003 #4`）、跨节点取消与 DB CAS 审批恢复。
- **US5（P2）** 跨节点 SSE 事件中继与 `lastSeq` 补发、W3C `traceparent` 跨节点审计串联、本地盘/任务工作区 fail-closed 属主边界（清偿 `TD-003 #5`）。

## Technical Context

| 维度 | 设计 |
| --- | --- |
| 运行时与构建 | JDK 21，Spring Boot 3.5.16，沿用既有 14 模块边界，不强制新增外部中间件或新服务发现依赖 |
| 协调底座 | 共享 PostgreSQL 16+；`cluster_nodes`、`cluster_leases`、`schedule_fire_claims`、`cluster_config_versions` 与 `runs` 扩列全部走 Flyway **V25**（SQLite 分支保持兼容占位对齐版本号） |
| 时钟与脑裂保护 | 租约过期、`fire_bucket_epoch` 与心跳判定统一以 PostgreSQL 服务端 `CURRENT_TIMESTAMP` 为唯一时钟源；所有受保护写入携带单调 `fencing_token` 拒绝旧主写回 |
| `LISTEN/NOTIFY` 连接策略 | `PgListenNotifyEventBus` 使用**独立于 HikariCP 业务请求池的专用 JDBC 长连接**（避免耗尽连接池或在事务中阻塞），断线自动退避重连；同时固定周期（默认 `3s`）轮询版本表/取消标记作为可靠性兜底 |
| 并发与上下文 | 阻塞 JDBC/网络 IO 禁用 `synchronized`（用 `ReentrantLock`）；跨线程传播 `RuntimeContextSnapshot`，不注册第二个 `TaskDecorator`；单机模式不创建任何集群轮询或 `LISTEN` 线程 |
| 优雅停机 | 收到停机信号立即标记节点 `DRAINING`、停止抢占新定时/IM 租约、主动释放自身已持租约并有界收敛活跃请求 |
| 测试与门禁 | **必须真实跑通双 JVM + 共享 PostgreSQL 16 集成测试 `MultiNodeClusterIT`**（严禁仅用单 JVM 内存 mock 代替）；同时跑单机全量回归与 `mvn -B clean verify` |

## Constitution Check

| 原则 | Phase 0 门槛 | Phase 1 复核 |
| --- | --- | --- |
| I | 单二进制 fat JAR、无外部中间件依赖 | ⚠️ **需人工评审**：默认 `enabled=false` 保持单机 SQLite 零外部依赖；`enabled=true` 时依赖企业自备 PG 16+（无新增 Nacos/Redis/ETCD） |
| II | 保留自实现 ReAct | 不改 `ReActLoop` 语义；仅在运行边界补充归属租约、取消信号与跨节点恢复认领 |
| III | 禁用 Spring AI 自动工具执行 | 集群协调不涉及 Spring AI 工具调度 |
| IV | 保留显式 Provider 映射 | 保持既有显式映射；配置变更经 `cluster_config_versions` 同步 |
| V | Tool 保持单模块 | 协调 SPI 归 `sableos-core/cluster/`，实现归 `sableos-storage/cluster/`，装配归 `sableos-boot/cluster/` |
| VI | 审计继续落库 | 复用并扩展既有 `runs` / `sessions` / 审计表（Flyway V25），同一 `traceId` 跨节点汇总 |
| VII | 沿用 Sandbox | 沙箱白名单变更经 `cluster_config_versions` 同步至全部节点（`<= 5s` SLA），不得出现节点间策略漂移 |
| VIII | 严格契约与模块边界 | 通过 `ClusterCoordinator` SPI 解耦具体协调后端；本地盘未确认共享时 fail-closed |
| IX | US1–US5 各可独立验收 | `TC-065-01`..`TC-065-06` 以真实双 JVM + 共享 PG 16 逐项验证 |

## Project Structure

### 规格产物

```text
specs/065-multi-node-deployment/
├── spec.md
├── plan.md
└── tasks.md
```

### 实施落点

| 模块与路径 | 计划 |
| --- | --- |
| `sableos-core/src/main/java/com/sableos/core/cluster/` | 新增 `ClusterCoordinator` SPI、`ClusterLease`、`ClusterEventBus`、`ClusterNodeIdentity`、`ClusterProperties`（或绑定接口）、`FencingTokenException`、`NoopClusterCoordinator`（单机默认） |
| `sableos-core/src/main/java/com/sableos/core/agent/AgentService.java` | 会话临界区接入可选 `ClusterLease`（`WAIT`/`REJECT 409`）与 `fencing_token` 传递 |
| `sableos-core/src/main/java/com/sableos/core/scheduler/AgentScheduler.java` | 触发前接入 `schedule_fire_claims` 原子窗口抢占（唯一约束防双跑） |
| `sableos-core/src/main/java/com/sableos/core/run/RunCoordinator.java`、`RunEventBus.java` | 接入 `owner_node_id`/`lease_expires_at`/`fencing_token`、跨节点取消探测及可选共享 SSE 事件中继 |
| `sableos-core/src/main/java/com/sableos/core/interaction/DefaultInteractionServiceImpl.java` | 跨节点审批恢复走 DB CAS 原子认领恢复权（同一决定至多恢复一次） |
| `sableos-core/src/main/java/com/sableos/core/profile/ProfileRegistry.java` | 集群模式下禁用 `WatchService` 作为唯一真相源，接入 `cluster_config_versions` 刷新触发 |
| `sableos-core/src/main/java/com/sableos/core/channel/`、`sableos-core/src/main/java/com/sableos/core/filechange/` | 接入 `064` IM 单活租约钩子与 `025` 任务工作区 `owner_node_id` 非属主拒写保护 |
| `sableos-storage/src/main/resources/db/migration/{postgresql,sqlite}/V25__cluster_coordination.sql` | PG 创建 `cluster_nodes`、`cluster_leases`、`schedule_fire_claims`、`cluster_config_versions` 与 `runs` 扩列；SQLite 分支保持兼容占位/可空默认列对齐 V25 |
| `sableos-storage/src/main/java/com/sableos/storage/cluster/` | 新增 `JdbcPostgresClusterCoordinator`（服务端时钟 + CAS fencing）、`PgListenNotifyEventBus`（独立连接 + 自动重连 + 轮询兜底）、`JpaScheduleFireClaimStore`、`ClusterConfigVersionStore` |
| `sableos-storage/src/main/java/com/sableos/storage/JpaSessionManager.java` | 利用 `V8` 已有 `sessions.history_version` 实现存储层乐观锁 CAS（防跨节点 lost update） |
| `sableos-boot/src/main/java/com/sableos/boot/cluster/ClusterConfiguration.java` | 条件装配（`sableos.cluster.enabled=true`）、SQLite fail-fast `ApplicationRunner`、本地 `MarkdownMemoryStore` 告警/拦截、优雅停机 `DRAINING` 钩子 |
| `sableos-boot/src/main/java/com/sableos/boot/run/RunStartupReconciler.java` | 集群模式下仅在归属节点心跳失联且 CAS 接管成功后收敛孤儿运行，绝不误杀健康节点活跃运行 |
| `sableos-boot/src/test/java/com/sableos/boot/cluster/MultiNodeClusterIT.java` | 真实双 JVM 子进程 + 共享 PostgreSQL 16 集成测试，覆盖 `TC-065-01`..`TC-065-06` |
| `docs/TECH_DEBT.md` | 验收全绿后逐项勾选销账 `TD-003` 五项条目 |

### 依赖与顺序

1. **H0**：完成**宪章原则 I 适用性人工评审**；核对 `TD-003` 全部 5 项清单、PostgreSQL 16+ 前置以及 HikariCP + `LISTEN/NOTIFY` 独立连接策略。
2. **US1**：交付 `sableos-core/cluster/` SPI、双轨 V25 迁移、`JdbcPostgresClusterCoordinator`、SQLite fail-fast 门禁、节点心跳与安全 `RunStartupReconciler`。
3. **US2**：交付 `ClusterLease` 会话写保护与 `JpaSessionManager` `history_version` 乐观锁 CAS（`WAIT` / `REJECT 409`）。
4. **US3**：交付 `schedule_fire_claims` 防定时双跑、IM 单活租约接线（`064`）与 `fencing_token` 拒绝旧主写回。
5. **US4**：交付 `PgListenNotifyEventBus` + 周期轮询、`cluster_config_versions`（Agents/Sandbox/Hooks/Channels/KB 同步）、禁用本地 `WatchService` 单源、跨节点取消与审批 CAS 恢复。
6. **US5**：交付可选共享 SSE 中继、跨节点 `traceparent` 汇总、任务工作区 `owner_node_id` 拒写与本地 `MarkdownMemoryStore` 告警/fail-closed。
7. **验证**：实跑真实双 JVM + PostgreSQL 16 `MultiNodeClusterIT`、单机零退化全量 `mvn -B clean verify`、销账 `TD-003` 并补齐 `acceptance-report.md`。

## Complexity Tracking

| 偏离 / 新增复杂度 | 为何需要 | 为何不选更简方案 |
| --- | --- | --- |
| 宪章原则 I：opt-in 依赖 PostgreSQL 16+ | 多副本无共享协调存储无法解决定时双跑、会话丢更新与脑裂 | SQLite 不支持多节点网络并发写；PG 是企业最常见基础设施，比引入 Nacos/ETCD/Redis 更轻且与业务库合一 |
| `PgListenNotifyEventBus` 独立 JDBC 连接 | HikariCP 池内连接不能长期执行 `LISTEN`，否则耗尽请求池并受事务边界干扰 | 仅轮询会牺牲取消/配置传播延迟；`LISTEN/NOTIFY` 加速 + `3s` 轮询兜底兼顾实时性与可靠性 |
| `fencing_token` 单调代数校验 | 防止 GC 停顿或网络抖动后的旧主节点恢复写脏数据 | 仅靠应用层心跳判断无法防止过期持锁者回写 |
