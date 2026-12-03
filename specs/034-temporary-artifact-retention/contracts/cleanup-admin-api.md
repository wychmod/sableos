# 契约 · 临时产物清理管理 API

## 1. 入口与授权

| 方法与路径 | 用途 | 成功状态 |
| --- | --- | --- |
| `GET /api/v1/artifacts/cleanup/preview` | 只读查看当前工作区候选及保护理由 | `200` |
| `POST /api/v1/artifacts/cleanup-runs` | 显式提交选定产物，异步执行 | 新批次 `202`，同键同范围重放 `200` |
| `GET /api/v1/artifacts/cleanup-runs/{cleanupRunId}` | 查询批次、结果和释放量 | `200` |

所有请求由 018 的 `AuthenticationResolver` 与 `AccessAuthorizer.requireAuthenticated` 取得可信主体，并根据部署授权校验其全工作区管理权限。全工作区管理员由服务端映射为 `Principal.isAdmin()` 且没有 `allowedAgents` 限制。当前工作区由服务端解析。Agent 范围权限、匿名档和请求参数均不能授予该权限。认证缺失返回 `401`，权限不足返回 `403`。授权通过后，同范围内找不到任一已选 ID 或指定批次返回 `404`。所有响应沿用 `ApiResponse<T>` 的 `code`、`message`、`data`、`timestamp`、`traceId`。

响应和日志只输出净化后的标识、状态和原因码。实际路径、存储键、凭据、原始工具结果正文及附件内容只由生产端原有权限契约处理。

## 2. 预览

可用参数 `category`（三类枚举之一）、`limit`（默认 50，范围 1–100）、`cursor`（上页返回的分页游标，绑定当前范围与过滤条件）。固定排序 `publishedAt DESC, artifactId DESC`。每次请求以当前 `observedAt` 观察，预览期间无文件写入、资格或审计行插入。预览状态以登记和有效保护为依据。物理对象、权限或策略发生变化会在真正执行时反映到逐项结果。

`data` 包括 `observedAt`、`nextCursor`、本页 `estimatedReclaimableBytes` 和 `items`。每项包括 `artifactId`、`category`、`sourceRunId`、`sizeBytes`、`publishedAt`、`effectiveExpiresAt`、`eligibility`（`ELIGIBLE` 或 `RETAINED`）、`reasonCodes`、`activeSourceRun` 及 `protectedReferenceCount`。合理原因包括 `RETENTION_ELAPSED`、`RETENTION_NOT_ELAPSED`、`RETENTION_EXTENDED`、`ACTIVE_SOURCE_RUN`、`PROTECTED_REFERENCE`、`CLEANUP_IN_PROGRESS`、`ALREADY_EXPIRED`、`SCOPE_UNVERIFIED`。估算释放量仅为本页候选文件的逻辑字节总和。客户端可对分页结果按 ID 去重并自行合计。

## 3. 显式提交、重放与查询

请求体示例：

```json
{"artifactIds":["art_sample_01","art_sample_02"]}
```

限制为 1–100 个互不重复的登记 ID，且请求头 `Idempotency-Key` 为 1–128 位 ASCII 字母、数字、点、下划线或短横线。服务端按 ID 排序形成选择摘要。参数无效或含路径字段返回 `400`。同一主体重用幂等键并改选范围返回 `409`。同键同范围返回原批次当前结果。队列容量不足可返回 `503`，且不预留新的幂等键。失败项显式选中原 ID、使用新键重试。

返回 `data` 字段：

| 字段 | 含义 |
| --- | --- |
| `cleanupRunId`, `status` | 批次标识与状态 `QUEUED`、`RUNNING`、`COMPLETED`、`PARTIAL_FAILED`、`FAILED` |
| `executedBy`, `requestedAt`, `startedAt`, `finishedAt` | 净化后的可信执行者及批次时刻，尚未发生的时刻为空 |
| `deletedCount`, `alreadyAbsentCount`, `retainedCount`, `failedCount`, `releasedBytes` | 已结算项的分类计数及经确认的文件删除逻辑字节数 |
| `items` | 初始选择范围和逐项结论，每项含 `artifactId`、`category`、`state`、`reasonCode`、`releasedBytes`、`finalizedAt` |

执行前资格丢失或登记已标记清除的项返回 `RETAINED` 并带决策原因，例如 `PROTECTED_REFERENCE`、`RETENTION_EXTENDED`、`ALREADY_EXPIRED`。确认文件缺失时按证据分别记 `DELETED` 或 `ALREADY_ABSENT`。权限、目录或文件身份无法核实时为 `FAILED`，例如 `SANDBOX_DENIED`、`OBJECT_IDENTITY_MISMATCH`、`STORAGE_UNVERIFIED`。正常执行且无失败则批次为 `COMPLETED`。有失败或中断的批次，若已有其他正常结算项为 `PARTIAL_FAILED`，否则为 `FAILED`。数据库故障令提交结果不明时用同一个键查询或重放。运行中的批次通过 GET 获取进度。

| 部署键 | 默认 | 口径 |
| --- | --- | --- |
| `sableos.artifacts.retention.tool-result-cache` | `7d` | 工具结果派生文件自发布时起 |
| `sableos.artifacts.retention.task-snapshot` | `30d` | 写前快照自发布时起 |
| `sableos.artifacts.retention.preflight-artifact` | `7d` | 试跑临时附件自发布时起 |

正 Duration 在启动时校验。配置使产物进入可评估状态，清理由本节显式提交。正式数据由其业务保留策略管理。
