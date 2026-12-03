# REST & Config Contract: 记忆候选审核与授权管理 API

**Feature**: `027-memory-candidates-recall` | **Controller**: `MemoryAdminApiController` (`sableos-web`)

> 所有端点均严格遵守：
> 1. **固定 5 字段响应信封** `ApiResponse<T>`：`{ code, message, data, timestamp, traceId }`（`traceId` 为 null 时也输出，严禁 `@JsonInclude(NON_NULL)`）。
> 2. **018 强制鉴权**：全部新增端点必须通过 `AccessAuthorizer.requireAuthenticated(principal)`；未认证/无效凭证返回 HTTP `401`，无权访问或越权操作返回 HTTP `403`。
> 3. **日志净化**：所有路径参数、拒绝原因与错误详情写日志前必须经 `String.replaceAll("[\r\n]", "_")` 与 `SensitiveDataSanitizer` 处理。

---

## 1. 端点总览

| 方法与路径 | 权限要求 | 说明 |
| --- | --- | --- |
| `GET /api/v1/agents/{name}/memory/candidates` | 已认证 + Agent 访问权 + 逐条源会话可见性过滤（018） | 查询候选列表（支持 `status` / `limit` 过滤） |
| `POST /api/v1/agents/{name}/memory/candidates/{candidateId}/approve` | 已认证 + Agent 管理权 + 源会话查看权 | 编辑并按显式 `scope` 批准候选写入长期记忆（幂等 / 两阶段 / 防重复） |
| `POST /api/v1/agents/{name}/memory/candidates/{candidateId}/reject` | 已认证 + Agent 管理权 + 源会话查看权 | 拒绝候选（零后端写入） |
| `POST /api/v1/agents/{name}/memory/candidates/{candidateId}/reconcile` | 已认证 + Agent 管理权 | 显式触发 `PENDING_RECONCILIATION` 候选的后端证据回查与恢复 |
| `POST /api/v1/agents/{name}/memory/entries` | 已认证 + Agent 管理权 | 授权手工新增一条带分类/有效期的长期记忆（返回 `entryId`） |
| `DELETE /api/v1/agents/{name}/memory/entries/{entryId}` | 已认证 + Agent 管理权（仅限本 Agent 条目） | 授权作废/清理本 Agent 下指定已确认或手工长期记忆条目 |

> **向后兼容**：既有 `GET /api/v1/agents/{name}/memory` 保持 `MemoryView(profile, content)` 响应形状不变；核心区已过期事实仍保留完整原文并附 `[已过期·待复核]` 标注，已作废或过期归档条目自动排除。

---

## 2. 端点详细契约

### 2.1 `GET /api/v1/agents/{name}/memory/candidates`

**Query Parameters**：
- `status`（可选）：`PENDING` | `WRITING` | `APPROVED` | `REJECTED` | `EXPIRED` | `PENDING_RECONCILIATION`；省略时返回全部状态（按 `createdAt` 倒序）。
- `limit`（可选，默认 `50`，范围 `1..200`）。

**安全过滤规则**：
- 先校验 Agent `{name}` 存在（不存在 `404`）且当前 `Principal` 已认证（`401`）并有权访问该 Agent（`403`）。
- 懒执行过期推进（将 `expiresAt <= now` 的 `PENDING` 候选标记 `EXPIRED`）。
- 逐条校验 `source_session_id` / `source_owner_principal_id` / `source_visibility`：调用方无权查看来源的候选直接从结果中剔除，不暴露任何事实文本。

**HTTP `200 OK` 响应示例**：

```json
{
  "code": 0,
  "message": "ok",
  "data": [
    {
      "id": "mc_01j9abc123",
      "profileName": "alpha",
      "sourceRunId": "run_01j9xyz789",
      "sourceSessionId": "web:user-a:alpha",
      "extractionLlmCallId": 42,
      "extractionTraceId": "4bf92f3577b34da6a3ce929d0e0e4736",
      "factSummary": "项目要求所有并发锁使用 ReentrantLock，禁止在 synchronized 内做阻塞 IO",
      "approvedContent": null,
      "category": "CONVENTION",
      "suggestedScope": "CORE",
      "targetScope": null,
      "correlationId": null,
      "status": "PENDING",
      "writeStage": "NONE",
      "writtenEntryId": null,
      "sensitiveFlagged": false,
      "statusReason": null,
      "attemptCount": 0,
      "suggestedExpiresAt": "2027-03-03T00:00:00Z",
      "expiresAt": "2027-03-03T00:00:00Z",
      "reviewedBy": null,
      "reviewedAt": null,
      "createdAt": "2026-12-03T04:00:00Z",
      "updatedAt": "2026-12-03T04:00:00Z"
    }
  ],
  "timestamp": "2026-12-03T04:01:00Z",
  "traceId": "4bf92f3577b34da6a3ce929d0e0e4736"
}
```

---

### 2.2 `POST /api/v1/agents/{name}/memory/candidates/{candidateId}/approve`

**Request Body (`ApproveCandidateRequest`)**：

```json
{
  "scope": "CORE",
  "content": "项目统一使用 ReentrantLock（JDK 21 虚拟线程约束）",
  "category": "CONVENTION",
  "expiresAt": "2027-03-03T00:00:00Z"
}
```

| 字段 | 必填 | 约束 |
| --- | --- | --- |
| `scope` | **是** | 仅允许 `"CORE"` 或 `"ARCHIVAL"`（缺失或非法值 → `400`；系统不猜测） |
| `content` | 否 | 管理员编辑后的事实内容（`1..2000` 字符）；省略则沿用 `factSummary` |
| `category` | 否 | 覆盖分类（`PREFERENCE`/`CONVENTION`/`FACT`/`CONSTRAINT`/`OTHER`） |
| `expiresAt` | 否 | ISO-8601 时间戳（必须晚于当前时间，否则 `400`）；显式传 `null` 表示永不过期 |

**状态与幂等语义**：
- `200 OK`（`data.status = "APPROVED"`）：首次写入成功、同指纹去重复用、同 `targetScope` 重复批准幂等返回、或 `PENDING_RECONCILIATION` 经对账探针 `FOUND` 收敛成功。
- `200 OK`（`data.status = "PENDING_RECONCILIATION"`）：写入后端后发生回执丢失/断链/超时，或重启后探针返回 `INDETERMINATE` 无法确认是否已落盘——保留待对账状态，绝不盲目追加。
- `400 Bad Request`：缺少/非法 `scope`、空白或超长 `content`、非法或已过期的 `expiresAt`。
- `401 Unauthorized`：未认证或凭证非法。
- `403 Forbidden`：无该 Agent 管理权或无权查看该候选来源。
- `404 Not Found`：Agent 不存在或 `candidateId` 不属于该 Agent。
- `409 Conflict`：候选已为 `REJECTED` / `EXPIRED`、正在并发写入（`WRITING`）、或已以不同 `targetScope` 批准。
- `503 Service Unavailable`：提交前确证后端不可达（状态已安全回退 `PENDING`/`FAILED_RETRYABLE`，调用方可安全重试）。

---

### 2.3 `POST /api/v1/agents/{name}/memory/candidates/{candidateId}/reject`

**Request Body (`RejectCandidateRequest`，可为空对象)**：

```json
{
  "reason": "一次性排查上下文，不需要长期保留"
}
```

**响应与状态码**：
- `200 OK`：返回更新后的 `MemoryCandidateView`（`status = "REJECTED"`, `reviewedBy`, `reviewedAt`, `statusReason`）；**对长期记忆后端写入次数恒为 `0`**。重复拒绝同一已拒绝候选幂等返回 `200`。
- `401` / `403` / `404`：同上。
- `409 Conflict`：候选已处于 `APPROVED` / `WRITING` / `PENDING_RECONCILIATION` / `EXPIRED`。

---

### 2.4 `POST /api/v1/agents/{name}/memory/candidates/{candidateId}/reconcile`

无必填请求体。显式触发 `MemoryReconciliationProbe.probeByCorrelationId(...)`：
- 若当前状态已为 `APPROVED`：幂等返回 `200`（零写入）。
- 若处于 `PENDING_RECONCILIATION`：
  - 探针 `FOUND(entryId)` → 转为 `APPROVED`（`writeStage = RECONCILED`, `writtenEntryId = entryId`），返回 `200`，零额外写入；
  - 探针 `NOT_FOUND` → 使用同一 `correlationId` 安全重试写入一次，成功返回 `200`（`APPROVED`）；
  - 探针 `INDETERMINATE(reason)` → 仍保持 `PENDING_RECONCILIATION`，刷新 `statusReason`，返回 `200`（前端/调用方可清晰展示待对账状态），**绝不追加**。
- 若处于 `PENDING` / `REJECTED` / `EXPIRED` → 返回 `409 Conflict`。
- `401` / `403` / `404`：同上。

---

### 2.5 `POST /api/v1/agents/{name}/memory/entries`

授权管理员直接写入一条带结构化元信息的长期记忆（复用现有后端与权限边界）：

**Request Body (`CreateMemoryEntryRequest`)**：

```json
{
  "scope": "ARCHIVAL",
  "content": "默认发布窗口为每周四 20:00",
  "category": "CONVENTION",
  "expiresAt": "2027-01-01T00:00:00Z"
}
```

**HTTP `200 OK` 响应 (`MemoryEntryView`)**：

```json
{
  "code": 0,
  "message": "ok",
  "data": {
    "entryId": "101",
    "profileName": "alpha",
    "scope": "ARCHIVAL",
    "content": "默认发布窗口为每周四 20:00",
    "category": "CONVENTION",
    "sourceRunId": null,
    "sourceSessionId": null,
    "correlationId": null,
    "confirmedBy": "admin-1",
    "confirmedAt": "2026-12-03T04:10:00Z",
    "createdAt": "2026-12-03T04:10:00Z",
    "expiresAt": "2027-01-01T00:00:00Z",
    "expired": false,
    "invalidatedAt": null,
    "invalidatedBy": null
  },
  "timestamp": "2026-12-03T04:10:00Z",
  "traceId": "4bf92f3577b34da6a3ce929d0e0e4736"
}
```

---

### 2.6 `DELETE /api/v1/agents/{name}/memory/entries/{entryId}`

授权作废目标 Agent 下的指定记忆条目：
- `401 Unauthorized`：未认证。
- `403 Forbidden`：无目标 Agent 管理权（如普通对话用户或仅授权其他 Agent 的操作员，直击 `TC-027-03` 与 `TC-027-04`）。
- `404 Not Found`：Agent 不存在、条目不存在、或该 `entryId` 属于其他 Agent（严格 Agent 隔离）。
- `200 OK`：`ApiResponse.ok(null)`；条目在 SQLite / Markdown 标记 `invalidated_at` / `invalidated_by`（Mem0 验证归属后远端删除），立即退出有效加载与召回。

---

## 3. 配置属性契约（`sableos.memory.*`）

| 配置键 | 类型 | 默认值 | 说明 |
| --- | --- | --- | --- |
| `sableos.memory.extraction.enabled` | `boolean` | `false` | 实例级自动候选提取总开关（必须与 Agent `memory_extraction.enabled: true` 同时开启） |
| `sableos.memory.extraction.max-concurrency` | `int` | `4` | 后台提取最大并发数（虚拟线程 + `Semaphore` 硬上限，≥ 1） |
| `sableos.memory.extraction.queue-capacity` | `int` | `128` | 后台提取有界等待队列容量（满时非阻塞丢弃并记告警，不阻塞主运行） |
| `sableos.memory.extraction.timeout` | `Duration` | `30s` | 单次提取调用超时上限 |
| `sableos.memory.extraction.provider` | `String` | `""` | 实例级默认提取 Provider 名（显式映射；空则回退 Agent 自身 `provider.name`） |
| `sableos.memory.extraction.model` | `String` | `""` | 实例级默认提取模型名（空则回退 Agent 自身 `provider.model`） |
| `sableos.memory.reconciliation.on-startup` | `boolean` | `true` | 启动时是否自动扫描遗留 `WRITING` / `PENDING_RECONCILIATION` 并尝试对账 |
| `sableos.memory.reconciliation.probe-enabled` | `boolean` | `true` | 是否允许执行后端 `correlation_id` 回查探针（置 `false` 时探针恒返回 `INDETERMINATE`） |
| `sableos.memory.recall.max-archival-entries` | `int` | `8` | 单次按需召回最多注入的归档条目数 |
| `sableos.memory.recall.max-archival-chars` | `int` | `2000` | 单次按需召回归档段最大字符数（不触碰核心区，且服从 019 预算上限） |
| `sableos.memory.recall.min-score` | `double` | `0.15` | 按需召回最低相关性阈值（低于此值的归档不注入） |

> 既有配置 `memory.backend`（`markdown` / `sqlite` / `mem0`）与 `memory.mem0.*` 保持 100% 不变。
