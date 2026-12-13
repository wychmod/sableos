# 验收报告 — 让只读子会话接着工作（续派工单，054）

**Feature**: `054-delegation-continuation`

**Date**: 2026-12-13

**Branch**: `wychmod/spec-054`

**Base**: `wychmod/feat-spec-kit-todo@9f7d560`（合并 052 之后）

**Scope**: 阶段一待办 §6.5「让只读子会话接着工作」——同一子会话上的多张工单（首次 + 续派）、
续派 fail-closed 校验、候选查询（内存索引 + 数据库回查 + 只读端点）、并发追问串行。

## 结论

待办要求的四项全部落地，**V21 双轨迁移**是唯一的结构改动：

1. **迁移**：`work_orders.child_session_id` 的 `UNIQUE` 已去掉（保留 `NOT NULL`），`child_run_id UNIQUE` 与
   `(parent_run_id, idempotency_key)` 唯一约束原样保留；新增可空 `source_work_order_id` 与两条索引。
   SQLite 走「新表 + `INSERT ... SELECT` + 改名」重建（Flyway 单事务内，脚本可重跑），PostgreSQL 走
   `DROP CONSTRAINT IF EXISTS` + `ADD COLUMN IF NOT EXISTS`。**历史行不回填**（`source` 保持 `NULL`）。
2. **续派入口**：`WorkOrderRequest.sourceWorkOrderId` / `delegate_task.sourceWorkOrderId`；
   复用来源工单的子会话（**不再**经 `SessionManager.childSessionId(...)` 派生），新 `workOrderId` / `childRunId`，
   历史由 `AgentService.process` 在会话锁内 `refreshFromStore` 后串行追加。
3. **fail-closed 矩阵**：8 类拒绝（来源不存在 / 跨父会话 / 跨主体 / 非 `COMPLETED` / 含写工具 /
   本轮交集未覆盖来源快照 / 目标 Agent 不一致 / 子会话缺失或归档），每条都零子运行、零新工单。
4. **候选查询**：`DelegationContinuationIndex.listContinuationCandidates` + 运行期有界索引（512 条、启动不预热）+
   Web 只读端点 `GET /api/v1/sessions/{sessionId}/delegations/continuations`（固定 5 字段信封）。

**零新增第三方依赖、零新增内置工具**（`delegate_task` 只多一个可选参数，工具数量不变）、**零前端改动**。

`mvn -q -B verify -Dowasp.skip=true`：**BUILD SUCCESS**（退出码 0）。测试数见下节。

## 命令与结果

| 命令 | 结果 |
| --- | --- |
| `mvn -q -o -B spotless:apply` | 通过（格式自查自动修复后重编） |
| `mvn -q -B verify -Dowasp.skip=true`（全量） | BUILD SUCCESS；Surefire / Failsafe 计数见下 |
| `mvn -B -o -pl sableos-core -am test -Dtest=DelegationContinuationTest` | 9 条通过 |
| `mvn -B -o -pl sableos-storage -am test -Dtest=WorkOrderContinuationMigrationTest` | 7 条通过 |
| `mvn -B -o -pl sableos-storage -am test -Dtest=JpaWorkOrderStoreTest` | 4 条通过 |
| `mvn -B -o -pl sableos-tool -am test -Dtest=DelegationToolsTest,ToolSandboxWiringTest,ToolAttributesClassificationTest` | 9 + 2 + 4 条通过 |
| `mvn -B -o -pl sableos-web -am test -Dtest=WorkOrderApiControllerTest` | 10 条通过 |
| `mvn -B -o -pl sableos-core -am test -Dtest=DefaultDelegationServiceTest,DelegationPolicyTest,DelegationQuotaManagerTest` | 21 + 12 + 3 条通过（回归，零削弱） |

测试数按 `target/surefire-reports/TEST-*.xml` 的 `tests` 属性逐文件汇总（**不读 `.txt`**，`@Nested` 会漏计）；
Failsafe 按其 `failsafe-reports/TEST-*.xml` 汇总。

| 指标 | 基线 `9f7d560` | 本次 | 变化 |
| --- | --- | --- | --- |
| Surefire | 1901 | **1936** | +35（其中 054 新增 20，其余为基线口径差异，见下） |
| Failsafe | 8 | **8** | 0 |
| 失败 / 错误 | 0 | **0** | 0 |
| Skipped | 1 | **1**（`ArtifactRetentionPostgresIT` 无 PostgreSQL 时 `assumeTrue`） | 0 |

> 基线口径说明：任务书写基线 1901；但在 `9f7d560` 上实测的 Surefire 是 **1916**（与 052 的验收报告一致）。
> 本次 1936 = 1916 + **20 条新增**（`DelegationContinuationTest` 9 + `WorkOrderContinuationMigrationTest` 7 +
> `DelegationToolsTest` 2 + `WorkOrderApiControllerTest` 2），与「新增用例」小节逐条对应。
> 无论按 1901 还是 1916 比较，本次都不低于基线且无失败。

## 新增用例

### US1 — 续派主线（`DelegationContinuationTest`）

| 用例 | 钉住的契约 |
| --- | --- |
| `continuationReusesChildSessionAndCarriesHistory` | 同一 `childSessionId`、不同 `workOrderId`/`childRunId`、`sourceWorkOrderId` 指向来源；第二次 messages 含第一次问答，第一次不含第二次 |
| `chainedContinuationsAppendInOrder` | 连追两次：同一子会话累计 3 张工单，历史按派发顺序一问一答 |

### US2 — fail-closed 拒绝矩阵（`DelegationContinuationTest`）

| 用例 | 钉住的契约 |
| --- | --- |
| `continuationRejectionMatrix` | 跨父会话 / 跨主体 / 非 `COMPLETED` / 含写工具 / 子会话归档 / 来源不存在，逐条断言 `detail()` 与零副作用 |
| `revocationMakesSourceIneligible` | 收窄目标 Agent 可委派池 → `SOURCE_GRANT_REVOKED`（本轮交集**覆盖**来源快照，不是「非空即可」） |
| `continuationTargetMustMatchSource` | 目标 Agent 与来源不一致 → `TARGET_PROFILE_MISMATCH` |

### US3 — 候选查询（`DelegationContinuationTest` + `WorkOrderApiControllerTest`）

| 用例 | 钉住的契约 |
| --- | --- |
| `continuationCandidatesComeFromDatabaseWhenIndexMissing` | 新装配实例（索引空）仍从库补查，结果与有索引时一致 |
| `continuationCandidatesEnforceSessionAccess` | 其他主体 403；父会话不存在按空列表（不泄露存在性） |
| `candidatesExcludeFailedAndWritable` | 失败工单与含写工具工单都不进候选 |
| `WorkOrderApiControllerTest#listContinuations` | 200、固定 5 字段信封、`count` 一致、无 `messages` 原始历史 |
| `WorkOrderApiControllerTest#listContinuationsForbidden` | 服务层 403 透传 |

### US4 — 并发串行（`DelegationContinuationTest`）

| 用例 | 钉住的契约 |
| --- | --- |
| `concurrentContinuationsSerializeHistory` | 两个虚拟线程并发追问（假模型每次 120ms 放大覆盖窗口）→ 历史恰为基线 + 两轮问答、每条追问后紧跟答复、两张工单各自独立 `childRunId` 且指向同一子会话 |

### 迁移（`WorkOrderContinuationMigrationTest`，真 SQLite + 真 Flyway）

| 用例 | 钉住的契约 |
| --- | --- |
| `migratesToV21` | 从 V20 升到 `21`，`work_orders` 含 `source_work_order_id` |
| `childSessionIdIsNoLongerUnique` | 同一子会话可落两张工单 |
| `childRunIdStillUnique` | 同一子运行仍不能对应两张工单 |
| `parentRunIdempotencyStillUnique` | `(parent_run_id, idempotency_key)` 唯一性仍在 |
| `listByParentSessionKeepsHistoryAndOrder` | 续派链按父会话可查、历史行 `source` 为 `NULL` |
| `migrationScriptIsRepeatable` | 脚本重跑不报错（临时表先 `DROP`） |
| `postgresScriptHasExpectedStatements` | PG 脚本静态核对四条关键语句 |

### 工具与装配（`DelegationToolsTest` / `ToolSandboxWiringTest`）

| 用例 | 钉住的契约 |
| --- | --- |
| `delegateTaskPassesSourceWorkOrderId` | 新参数原样进入派工请求 |
| `delegateTaskDescriptionDocumentsContinuation` | 模型可见描述写清续派用法与「同一主会话、已完成只读」 |
| `ToolSandboxWiringTest`（改） | 豁免签名同步为 6 参 `delegateTask`，理由补写 054 |

## 生产代码改动

| 文件 | 改动 |
| --- | --- |
| `sableos-storage/.../sqlite/V21__work_order_continuations.sql`（新增） | 表重建去掉 `child_session_id` 唯一、新增 `source_work_order_id`、重建 3 条旧索引 + 2 条新索引 |
| `sableos-storage/.../postgresql/V21__work_order_continuations.sql`（新增） | `DROP CONSTRAINT IF EXISTS` + `ADD COLUMN IF NOT EXISTS` + 2 条新索引 |
| `sableos-core/.../ContinuationRejectionReason.java`（新增） | 8 值续派专用原因 |
| `sableos-core/.../DelegationContinuationIndex.java`（新增） | 候选查询端口与 `ContinuationView` |
| `sableos-core/.../WorkOrder.java` | 第 30 分量 `sourceWorkOrderId`；保留 29 参兼容构造 |
| `sableos-core/.../WorkOrderRequest.java` | 9 参规范构造 + 8 参兼容构造 + `isContinuation()` |
| `sableos-core/.../WorkOrderStore.java` | 新增 `findByParentSessionId` / `findByChildSessionId` |
| `sableos-core/.../DelegationConflictException.java` | 新增 `detail`（续派原因）与 3 参构造 |
| `sableos-core/.../DelegationRejectionReason.java` | 新增 `CONTINUATION_NOT_ELIGIBLE` |
| `sableos-core/.../DefaultDelegationServiceImpl.java` | 续派解析 / 子会话复用 / 撤权覆盖校验 / 候选派生与有界索引 |
| `sableos-storage/.../WorkOrderEntity.java` / `WorkOrderRepository.java` / `JpaWorkOrderStore.java` | 新列映射、两个按会话查询、双向映射 |
| `sableos-tool/.../DelegationTools.java` | `delegate_task` 新增可选 `sourceWorkOrderId` 与描述 |
| `sableos-boot/.../DelegationConfiguration.java` | 工厂方法返回类型改为具体实现（见下节「实施期修正」） |
| `sableos-web/.../WorkOrderApiController.java` + `dto/{ContinuationViewDto,ContinuationListView}.java` | 续派候选只读端点与视图 |

## 与任务书的前提差异（以代码为准）

1. **「当前 `work_orders.child_session_id` 有唯一约束」属实**（V12 列内联 `UNIQUE`），但 PostgreSQL 的约束是
   隐式命名的 `work_orders_child_session_id_key`。脚本用 `DROP CONSTRAINT IF EXISTS`；**若某套环境的约束名被
   手工改过，需先人工核对**——这是本规格唯一的部署前提。
2. **任务书说「迁移时将关联改为同一子会话可对应多张工单，同时保持每张工单的子运行标识唯一」**：已按要求实现，
   并额外保留了 `(parent_run_id, idempotency_key)`（023 的幂等语义，未在任务书里点名，但去掉会破坏重放）。
3. **任务书说「当前最高 V20」**：属实（V20 = `temporary artifacts`）。V21 双轨已按编号连续落位。
4. **「撤权后不能继续使用失去授权的工具或历史材料」的判定口径**：任务书未细化。实现取**严格覆盖**——
   本轮三方交集必须包含来源工单的**全部**快照工具，少一个就 `SOURCE_GRANT_REVOKED`；不是「有交集就用剩下的接着跑」。
   理由见 spec 的 Clarifications。若采纳宽松口径，`revocationMakesSourceIneligible` 会失去可失败的断言。
5. **并发**：任务书要求「并发追问串行落历史」，未要求入口拒绝。实现**不**在入口拦截在飞工单，而是复用
   `AgentService` 的 64 条纹 `ReentrantLock`（锁内 `refreshFromStore`）自然串行；入口另造「在飞即拒」会误伤合法的
   顺序调用，并需要第二套状态判断（与「禁止第二把会话锁」冲突）。早期版本曾加过 `PREVIOUS_STILL_RUNNING`
   拒绝并因此误伤顺序调用，已删除该原因与检查。

## 实施期修正（全量门禁首轮抓到的真实缺陷）

首轮 `mvn verify` 在 **boot 模块 49 项测试**上报 `NoUniqueBeanDefinitionException`：
`WorkOrderApiController` 按类型注入 `DelegationContinuationIndex` 时，容器里有 **两个** 候选——
`delegationService`（实现类也实现了该端口）与为「Spring 不按实现推断类型」而额外注册的 `delegationContinuationIndex`。

修正：**删掉那个额外的端口 Bean**，把 `delegationService` 工厂方法的返回类型从 `DelegationService` 接口改成
`DefaultDelegationServiceImpl` 具体类型。Spring 按工厂方法**声明**的返回类型判定 Bean 类型，改具体类型后
`DelegationService` 与 `DelegationContinuationIndex` 各只有一个 Bean，两个既有注入点（`DelegationTools`、
`ToolConfiguration`）无需改动。

> 教训（已写进 `DelegationConfiguration` 的 javadoc）：为「接口返回类型推断不到实现」补注册同实例 Bean，
> 会让实现类本身也成为候选，反而制造「不唯一」。正确做法是把工厂方法返回类型写具体。

修正后单点复跑：`ProviderAssemblyTest` 2、`ReactAssemblyTest` 5、`MultiAgentIsolationTest` 3、
`PersistentTeamTasksIntegrationTest` 6、`SandboxWhitelistApiTest` 5、`SandboxWhitelistDisabledTest` 2、
`MockAgentE2ETest` 1、`SafeFileChangesIntegrationTest` 4、`ExplicitNewSessionHttpTest` 7、
`InteractionRestartReconciliationIT` 2、`AuditArgumentMinimizationIT` 2、`StaleFileReadEndToEndTest` 1，
共 **38 条全绿**。

## 关键口径复核

- **续派绝不重新派生子会话 id**：`buildCandidate` 在续派分支直接取 `source.childSessionId()`，
  首次派工才走 `SessionManager.childSessionId(...)`。用例以「`sessions.all()` 恰为 2 个会话」钉住。
- **授权重算**：续派工单的 `grantedTools` 取本轮 `plan.grant().effectiveTools()`；来源快照只用于只读性判定与撤权覆盖校验，
  从不直接复用。
- **零副作用拒绝**：所有拒绝路径都在 `createOrGetExisting` 之前抛出，`parentSnapshot()`
  （会话集合 + 工单集合）前后相等。
- **索引只做缓存**：`listContinuationCandidates` **总是**先 `findByParentSessionId` 取事实源；
  索引由终态路径维护、上限 512 条、启动不预热。`continuationCandidatesComeFromDatabaseWhenIndexMissing`
  用「新实例 + 空索引」证明重启后仍正确。
- **候选摘要脱敏**：取 `resultSummary`（已是 052 脱敏 + 结构化收口后的产物）再 `truncate(summaryMaxChars)`，
  不返回子会话原始历史。
- **信封**：`ApiResponse` 5 字段未动；`ContinuationListView` 是 `parentSessionId / count / items`，
  `ContinuationViewDto` 为引用 + 状态 + 摘要，均无 message 正文。
- **既有兼容**：`WorkOrder` 29 参、`WorkOrderRequest` 8 参、`WorkOrderApiController` 1 参构造全部保留；
  `MemoryWorkOrderStore` 与既有 23/52 用例零改动即通过。

## 已知遗留

- **PostgreSQL 迁移只做了静态核对**（`postgresScriptHasExpectedStatements` 检查四条关键语句存在且顺序合理）。
  本机无 PostgreSQL，动态验证由 `ArtifactRetentionPostgresIT` 同一套 `assumeTrue` 惯例兜底（无 PG 时跳过）。
  上线前建议在真实 PG 实例上跑一次 `flyway migrate`，并确认 `work_orders_child_session_id_key` 确实存在。
- **`source_work_order_id` 不建外键**：工单删除属扩展阶段，且 SQLite 表重建时外键兼容成本高于收益（历史行本就不回填）。
- **续派链无可视化树**：候选按子会话取最近一张 + `continuationCount`；不做父子聚合视图。
- **跨 Agent 续派**仍被 `TARGET_PROFILE_MISMATCH` 拒绝，属于首版范围外。
- 未改 `AGENTS.md` / `docs/` / 前端 / 依赖；未合并、未 push、未开 PR（按任务书交回协调者）。
