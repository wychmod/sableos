# 数据模型 · 临时产物保留与清理

## 1. 迁移与作用域

新增 `sableos-storage/src/main/resources/db/migration/{sqlite,postgresql}/V20__temporary_artifacts.sql`。V18 与 V19 随前序版本发布，或与 V20 同一发布包按版本顺序执行。SQLite 使用 `TEXT` ID、`INTEGER` 字节数及 Unix 毫秒时间，PostgreSQL 使用等价的 `VARCHAR`、`BIGINT` 与 `TIMESTAMPTZ`。枚举按字符串存储，沿用 `ddl-auto=none`。V20 的职责限于以下登记与清理相关表。正式业务数据由各自所属模块管理。

每个运行实例只管理自身工作区。启动时从部署配置或既有工作区身份解析稳定的 `workspace_key`。数据库重复连接到其他工作区时也只查询自身范围，HTTP 请求不提供该值。

## 2. 表与约束

### 2.1 `temporary_artifacts` · 产物登记与删除资格

| 字段 | 约束与用途 |
| --- | --- |
| `artifact_id`, `workspace_key` | 服务端分配不可复用的 ID。主键 `artifact_id`，增加 `UNIQUE(workspace_key, artifact_id)` 供关联表限定归属 |
| `category`, `storage_key` | 类别为 `TOOL_RESULT_CACHE`、`TASK_SNAPSHOT`、`PREFLIGHT_ARTIFACT` 之一。存储键由生产端按类别在受管存储根内分配，`UNIQUE(workspace_key, category, storage_key)` 覆盖已删除登记 |
| `source_run_id`, `source_object_id`, `source_session_id` | 来源为 018 `runs.run_id` 及类别对应的引用、变更或试跑附件 ID。运行、来源对象必填。会话在来源具备该信息时记录。跨表关系为查询关联，保留历史行且无级联删除 |
| `size_bytes`, `content_sha256`, `storage_fingerprint` | 发布时核实的非负逻辑字节数、SHA-256、内部根和物理对象身份。对外仅返回大小，重新使用相同路径会被校验拒绝 |
| `published_at`, `retain_until`, `retention_reason` | 发布时刻，单件可选保留至时刻及原因码。有效到期时刻 = `max(publishedAt + TTL[category], retainUntil)` |
| `status`, `object_state`, `version` | 状态及物理结果标志见下节。非负递增版本为竞争写入提供复核条件 |
| `claim_token`, `cleanup_run_id`, `claimed_at` | 仅 `CLAIMING_DELETE` 有值。在同一事务内和清理项绑定，作为单次执行及落账条件 |
| `updated_at`, `deleted_at`, `last_failure_code` | 最近状态变更、缺失确认时刻和净化原因码。已删除保留登记及原 ID |

索引 `(workspace_key, category, published_at, artifact_id)` 支持分页预览，`(workspace_key, status, claimed_at)` 支持启动对账，`(workspace_key, source_run_id)` 支持溯源。有意延长单件保留期的更新与申请清理共同序列化。

### 2.2 `artifact_protected_references` · 有效引用

| 字段 | 约束与用途 |
| --- | --- |
| `workspace_key`, `artifact_id`, `reference_id` | 联合主键，前两列外键指向登记。引用 ID 可由真实操作标识稳定派生，同一申请可幂等核对 |
| `kind`, `owner_id`, `created_at` | `ACTIVE_RUN`、`SESSION_USE`、`ROLLBACK`、`READ`，以及其真实运行、会话、回退或读操作 ID、创建时间 |
| `runtime_instance_id` | 临时读和进程内回退引用记录当前实例 ID，进程退出并确认任务无法继续时可按前实例对账。持久业务引用为空，随业务依赖解除后显式释放 |

索引 `(workspace_key, kind, owner_id)` 用于业务释放。来源运行处于 018 的 `ACCEPTED`、`RUNNING` 或 `WAITING_INPUT` 时也受保护。持久业务引用由调用者在暴露业务依赖的同一事务申请，解除依赖时释放。文件实际打开到关闭期间至少持有一个有效引用。历史关联和原 `artifact_id` 始终可保留用于查询，保护引用有独立生命周期。

### 2.3 `artifact_cleanup_runs` · 清理流水

`cleanup_run_id` 主键，另有 `UNIQUE(workspace_key, cleanup_run_id)`。`workspace_key`、`executed_by`、`idempotency_key` 唯一，记录基于排序 ID 的 `selection_digest`、`trace_id` 以及 `requested_at`、`started_at`、`finished_at`。状态为 `QUEUED`、`RUNNING`、`COMPLETED`、`PARTIAL_FAILED`、`FAILED`。聚合按逐项流水计算，包括已删、已缺失、保留、失败与已确认释放字节。索引 `(workspace_key, status, requested_at)` 用于服务启动及查询。

### 2.4 `artifact_cleanup_items` · 批次逐项结果

主键 `(workspace_key, cleanup_run_id, artifact_id)`，外键分别约束当前工作区内的批次和登记。保存 `category`、`requested_size_bytes`、`state`、可选 `claim_token`、`reason_code`、`finalized_at` 和 `released_bytes`。逐项状态为 `PENDING`、`CLAIMED`、`DELETED`、`ALREADY_ABSENT`、`RETAINED`、`FAILED`。已完成项保持原结果。失败重试通过新批次产生单独记录。资格状态和完成结果在同一事务写回登记与对应清理项。

## 3. 状态和恢复

| 登记状态 / 物理状态 | 新引用 | 转移 |
| --- | --- | --- |
| `ACTIVE / PRESENT` | 可授予，仍需生产端授权 | 到期、无保护且当前作用域合规时申请资格 |
| `CLAIMING_DELETE / UNKNOWN` | 返回 `CLEANUP_IN_PROGRESS` | 以资格令牌核对后执行物理删除并收敛。即使超时也保留资格，直至原操作结束或确认先前实例退出 |
| `DELETED / ABSENT` | 返回 `EXPIRED` | 终态，保留原 ID 和删除结果 |
| `FAILED / PRESENT` | 可授予，须确认仍为原且完整文件 | 释放资格并记失败，可重试，重新检查保护引用 |
| `FAILED / UNKNOWN` | 返回 `UNAVAILABLE`，允许生产端按原授权回查 | 洁净状态下可重新申请资格并核对原文件。范围、身份或结果仍不明时维持不可读 |

登记以 `ACTIVE / PRESENT` 发布。在持久化批次的条件更新内取得资格，确认原文件未被改动才允许从失败恢复读取，确认缺失才标过期。回调失败或 DB 写失败时保留 `CLAIMING_DELETE`，后续凭原令牌补写。对于已退出实例遗留的资格，核查已锚定路径：缺失记 `DELETED / ABSENT` 且逐项 `ALREADY_ABSENT`，完好记 `FAILED / PRESENT`，其余记 `FAILED / UNKNOWN`。本次可核实的释放量只来自单个已完成的删除调用，崩溃后确认缺失的逻辑字节数记为 0 并在原因码注明证据边界。

生产端同事务回调依据 `artifact_id` 更新附件或缓存提示。019 保留原返回记录及 `refId`。025 保留既有回退结论，待回退项由新读取门禁解释为清理中或快照过期。030 保留 V18 基础报告及 `runId` 审计。类别回调只能触及这些派生关联，不能删除父记录。
