# REST API Contract: 会话清单与共享团队任务（024-persistent-team-tasks）

> 所有端点均严格返回 **5 字段 `ApiResponse` 信封**（`code` / `message` / `data` / `timestamp` / `traceId`；`traceId` 为 `null` 时照常输出，禁止 `@JsonInclude(NON_NULL)`）。
> 所有响应均由 `TraceFilter` 写回 `X-Trace-Id` 与 W3C `traceparent`。
> 所有认证均复用 018 `AuthenticationFilter` + `AuthenticationResolver`（Bearer Token / HMAC 签名网关头 / mTLS）；绝不授信请求体 `userId`、未签名头或回环/内网 IP。

## 1. 通用约定

### 1.1 版本并发控制（`ETag` / `If-Match` / `expectedVersion`）

- 所有返回单个共享任务的端点（`POST /api/v1/scopes/{scopeId}/tasks`、`GET /api/v1/tasks/{taskId}`、`PATCH /api/v1/tasks/{taskId}`、`POST /api/v1/tasks/{taskId}/claim`）在 HTTP 响应头附带当前乐观锁版本号：
  - `ETag: "<version>"`（例如 `ETag: "3"`）
- 所有修改或领取单个任务的端点（`PATCH /api/v1/tasks/{taskId}`、`POST /api/v1/tasks/{taskId}/claim`）**必须**提供期望版本号，支持两种方式：
  1. HTTP 请求头 `If-Match: "<version>"`（兼容不带引号的纯数字 `If-Match: 3` 与带双引号的 `If-Match: "3"`；禁止通配符 `*`）；
  2. 请求体字段 `expectedVersion`（正整数）。
  - 若两者同时提供且值不相等 → 返回 `400 Bad Request`；若两者均未提供 → 返回 `400 Bad Request`。
- 服务端执行行级 CAS 更新失败时返回 `409 Conflict`，响应头附带最新 `ETag: "<currentVersion>"`，`message` 明确说明期望版本、当前版本与重试指引。

### 1.2 幂等重试（`Idempotency-Key`）

- 写接口（`POST /api/v1/scopes/{scopeId}/tasks`、`PATCH /api/v1/tasks/{taskId}`、`POST /api/v1/tasks/{taskId}/claim`）支持可选请求头 `Idempotency-Key: <key>`（长度 `1..128`，仅允许可见 ASCII，非空白）。
- **重放规则**：
  - 同一 `(scopeId, Idempotency-Key)` + 相同目标与规范化请求指纹 → 返回 `200 OK`（与原任务最新快照，响应头 `X-Idempotent-Replay: true`），**不递增 `version`、不追加重复 `team_task_audit` 行、不产生重复状态变化**。
  - 同一 `(scopeId, Idempotency-Key)` 但请求指纹或目标 `taskId` 不同 → 返回 `409 Conflict`（`message` 明确指出幂等键冲突）。
  - 幂等查重优先于 `expectedVersion` 冲突判定，确保首次提交成功但响应超时后的重试安全收敛。

### 1.3 错误状态码矩阵（`GlobalExceptionHandler`）

| HTTP 状态码 | 领域异常 | 触发场景 | 信封示例说明 |
| --- | --- | --- | --- |
| `400` | `IllegalArgumentException` / MVC 校验异常 | 缺少 `If-Match`/`expectedVersion`、两者不一致、标题/阻塞原因为空、非法 `Idempotency-Key` | `code: 400`, `data: null` |
| `401` | `UnauthenticatedException`（018） | 未认证或凭证无效访问 `/api/v1/scopes/**`、`/api/v1/tasks/**` 或受保护会话的 `/todos` | `code: 401`, `message: "Authentication required"` |
| `403` | `ForbiddenException`（018） | 已认证但非范围成员（读/写均拒绝且零信息泄露）、`VIEWER` 尝试写/领、`MEMBER` 越权改他人任务或改派/改依赖、无权查看他人会话清单 | `code: 403`, `message: "Access denied"` |
| `404` | `ResourceNotFoundException` / `TaskNotFoundException` | `sessionId` 不存在或 `taskId` 不存在（仅在调用方已认证且不泄露非成员范围信息的前提下） | `code: 404`, `message` 点名资源类型 |
| `409` | `TaskConflictException` / `TaskDependencyException` | ① 旧版本号 CAS 失败（响应头附最新 `ETag`）；② 幂等键复用于不同载荷；③ 依赖成环（`message` 含环路径）；④ 前置任务未全部 `COMPLETED` 阻止进入 `IN_PROGRESS`（`message` 点名未满足前置及状态）；⑤ 终态任务禁止再次流转 | `code: 409`, 可读原因 + 5 字段信封 |

> 安全卫生：所有日志输出前须按 `String.replaceAll("[\r\n]", "_")` 净化；`401` / `403` 绝不回显凭据、Token 或未授权任务标题/描述。

---

## 2. 会话任务清单端点（US-1）

### 2.1 查询会话任务清单 — `GET /api/v1/sessions/{sessionId}/todos`

- **用途**：读取指定会话经 `todo_write` 持久化保存的任务清单；**同时支持活跃会话与软归档会话（017）**。
- **认证与权限**：
  - 经 `SessionManager.get(sessionId)` 查询会话（含 `status = "archived"`），不存在返回 `404`。
  - 调用 018 `AccessAuthorizer.requireSessionAccess(principal, session, SessionAction.READ)`（受保护会话未认证 `401`、非归属无权 `403`；未受保护本地旧会话遵循 018 兼容边界）。
- **成功响应**（`HTTP 200 OK`，5 字段 `ApiResponse<SessionTodoView>`）：

```json
{
  "code": 0,
  "message": "ok",
  "data": {
    "sessionId": "web:user-a:assistant",
    "sessionStatus": "archived",
    "items": [
      {
        "content": "核对迁移脚本",
        "status": "completed",
        "activeForm": null
      },
      {
        "content": "执行集成验证",
        "status": "in_progress",
        "activeForm": "正在执行集成验证"
      }
    ],
    "totalCount": 2,
    "completedCount": 1
  },
  "timestamp": "2026-12-03T11:00:00.000Z",
  "traceId": "4bf92f3577b34da6a3ce929d0e0e4736"
}
```

- 会话存在但从未调用过 `todo_write` 或已传空列表清空时，返回 `200 OK` 且 `items: []`, `totalCount: 0`, `completedCount: 0`。

---

## 3. 共享团队任务端点（US-2）

### 3.1 创建共享任务 — `POST /api/v1/scopes/{scopeId}/tasks`

- **认证与权限**：必需已验证 `Principal`（`401`）；校验 `TaskAction.CREATE`（需该 `scopeId` 的 `LEAD` 或系统 `ADMIN`，否则 `403`）。
- **可选请求头**：`Idempotency-Key: <key>`
- **请求体**（`application/json`）：

```json
{
  "scopeType": "WORK_ORDER",
  "workOrderId": "wo_01j...",
  "childRunId": null,
  "sessionId": null,
  "title": "汇总检索结果",
  "description": "等待前置资料检索任务完成后再执行汇总",
  "assigneePrincipalId": "member-a",
  "dependsOnTaskIds": ["tsk_01a..."]
}
```

- **校验规则**：
  - `title` 非空白、≤ 256 字符；`scopeType` 默认 `TEAM`（若提供 `workOrderId` 默认 `WORK_ORDER`）。
  - `dependsOnTaskIds` 中每一项必须已存在且同属该 `scopeId`，并经三色 DFS 校验无环（不满足抛 `409`）。
- **成功响应**（`HTTP 200 OK`，响应头 `ETag: "1"`，5 字段 `ApiResponse<TeamTaskView>`；幂等重放附 `X-Idempotent-Replay: true`）：

```json
{
  "code": 0,
  "message": "ok",
  "data": {
    "taskId": "tsk_01b...",
    "scopeId": "wo_01j...",
    "scopeType": "WORK_ORDER",
    "workOrderId": "wo_01j...",
    "childRunId": null,
    "sessionId": null,
    "title": "汇总检索结果",
    "description": "等待前置资料检索任务完成后再执行汇总",
    "status": "PENDING",
    "assigneePrincipalId": "member-a",
    "createdByPrincipalId": "lead-a",
    "blockedReason": null,
    "effectiveBlocked": true,
    "blockingReasons": ["前置任务 tsk_01a...（检索资料）尚未完成，当前状态：PENDING"],
    "dependsOnTaskIds": ["tsk_01a..."],
    "unmetDependencies": [
      {
        "taskId": "tsk_01a...",
        "title": "检索资料",
        "status": "PENDING",
        "blockedReason": null
      }
    ],
    "version": 1,
    "createdAt": "2026-12-03T11:01:00.000Z",
    "updatedAt": "2026-12-03T11:01:00.000Z",
    "completedAt": null
  },
  "timestamp": "2026-12-03T11:01:00.010Z",
  "traceId": "4bf92f3577b34da6a3ce929d0e0e4736"
}
```

### 3.2 列出范围共享任务 — `GET /api/v1/scopes/{scopeId}/tasks`

- **认证与权限**：必需已验证 `Principal`（`401`）；校验 `TaskAction.VIEW`（需 `VIEWER` / `MEMBER` / `LEAD`，非成员 `403`）。
- **可选查询参数**：`?status=PENDING|CLAIMED|IN_PROGRESS|BLOCKED|COMPLETED|CANCELLED`、`?assignee=<principalId>`。
- **成功响应**（`HTTP 200 OK`，5 字段 `ApiResponse<List<TeamTaskView>>`，按 `createdAt ASC, taskId ASC` 排序）。

### 3.3 查询单个共享任务 — `GET /api/v1/tasks/{taskId}`

- **认证与权限**：必需已验证 `Principal`（`401`）；加载任务后按其 `(scopeId, scopeType)` 校验 `TaskAction.VIEW`（非范围成员返回 `403`，绝不泄露任务详情；任务不存在返回 `404`）。
- **成功响应**（`HTTP 200 OK`，响应头 `ETag: "<version>"`，5 字段 `ApiResponse<TeamTaskView>`）。

### 3.4 领取共享任务 — `POST /api/v1/tasks/{taskId}/claim`

- **认证与权限**：必需已验证 `Principal`（`401`）；校验 `TaskAction.CLAIM`（需 `MEMBER` / `LEAD`；`VIEWER` 或非成员返回 `403`；若任务已指定 `assigneePrincipalId` 且非本人、且调用方非 `LEAD`，返回 `403`）。
- **请求头**：`If-Match: "<version>"`（或请求体 `expectedVersion`）、可选 `Idempotency-Key: <key>`。
- **请求体**（`application/json`）：

```json
{
  "expectedVersion": 1,
  "startImmediately": true
}
```

- **行为**：
  - `startImmediately = false`：将任务置为 `CLAIMED`，`assigneePrincipalId = principal.id()`（允许前置尚未完成时预先认领）。
  - `startImmediately = true`：校验全部前置依赖均已 `COMPLETED`（否则返回 `409`，点名未满足前置与状态），满足后置为 `IN_PROGRESS` 并绑定 `assigneePrincipalId = principal.id()`。
  - 经 `version` CAS 递增版本号并写入 `team_task_audit`（`action = "CLAIMED"`，记录 `actorPrincipalId = principal.id()`）。
- **成功响应**（`HTTP 200 OK`，响应头 `ETag: "<newVersion>"`，5 字段 `ApiResponse<TeamTaskView>`）。

### 3.5 更新共享任务 — `PATCH /api/v1/tasks/{taskId}`

- **认证与权限**：必需已验证 `Principal`（`401`）：
  - 若包含 `assigneePrincipalId` 变更或 `clearAssignee=true` → 额外校验 `TaskAction.ASSIGN`（需 `LEAD`）；
  - 若包含 `dependsOnTaskIds` 非空数组或空数组（调整依赖）→ 额外校验 `TaskAction.ADJUST_DEPENDENCIES`（需 `LEAD`）；
  - 若目标 `status == CANCELLED` → 需 `LEAD`；
  - 其余状态/进展/阻塞原因/子运行关联更新 → 校验 `TaskAction.UPDATE`（`MEMBER` 仅可更新自己负责的任务，`LEAD` 可更新范围内任意任务；`VIEWER` 或非成员 `403`）。
- **请求头**：`If-Match: "<version>"`（或请求体 `expectedVersion`）、可选 `Idempotency-Key: <key>`。
- **请求体**（`application/json`，省略字段保持原值）：

```json
{
  "expectedVersion": 2,
  "status": "IN_PROGRESS",
  "blockedReason": null,
  "clearBlockedReason": true,
  "childRunId": "run_01j...",
  "dependsOnTaskIds": null
}
```

- **校验与并发规则**：
  1. 先做认证与对象权限核验（`401` / `403`）；
  2. 再查 `(scopeId, Idempotency-Key)` 幂等重放（指纹一致直接返回 `200` + `X-Idempotent-Replay: true`，指纹不一致 `409`）；
  3. 校验状态流转合法性、目标 `IN_PROGRESS` 时的前置全部 `COMPLETED`、及 `dependsOnTaskIds` 变更时的同范围校验与分条锁内三色 DFS 判环（不通过均返回 `409` 并附可读原因）；
  4. 执行行级 `WHERE task_id = ? AND version = ?` CAS 更新，递增 `version + 1`，同事务落 `team_task_audit`；CAS 命中 0 行返回 `409` 并附最新 `ETag`。
- **成功响应**（`HTTP 200 OK`，响应头 `ETag: "<newVersion>"`，5 字段 `ApiResponse<TeamTaskView>`）。

### 3.6 范围工单对账视图 — `GET /api/v1/scopes/{scopeId}/tasks/reconcile`

- **认证与权限**：必需已验证 `Principal`（`401`）；校验 `TaskAction.RECONCILE`（需 `VIEWER` / `MEMBER` / `LEAD`，非成员 `403`）。
- **用途**：单次只读查询聚合任务进度、负责人、未满足依赖与阻塞原因、关联 023 工单与 018 子运行终态，以及全部重要变更审计流（实际操作者与时间）。成员离队/失权后其历史审计记录仍完整可见。
- **成功响应**（`HTTP 200 OK`，5 字段 `ApiResponse<TeamTaskReconcileResponse>`）：

```json
{
  "code": 0,
  "message": "ok",
  "data": {
    "scopeId": "wo_01j...",
    "scopeType": "WORK_ORDER",
    "workOrder": {
      "workOrderId": "wo_01j...",
      "status": "RUNNING",
      "parentRunId": "run_parent_01",
      "childSessionId": "web:lead-a:assistant:wo_01j...",
      "childRunId": "run_child_01"
    },
    "summary": {
      "total": 2,
      "pending": 0,
      "claimed": 0,
      "inProgress": 1,
      "blocked": 0,
      "completed": 1,
      "cancelled": 0,
      "effectiveBlockedCount": 0
    },
    "tasks": [
      {
        "task": {
          "taskId": "tsk_01a...",
          "title": "检索资料",
          "status": "COMPLETED",
          "assigneePrincipalId": "member-a",
          "version": 3,
          "childRunId": "run_child_01",
          "blockedReason": null,
          "effectiveBlocked": false,
          "blockingReasons": [],
          "dependsOnTaskIds": [],
          "unmetDependencies": [],
          "completedAt": "2026-12-03T11:05:00.000Z"
        },
        "childRun": {
          "runId": "run_child_01",
          "status": "COMPLETED",
          "terminalReason": "COMPLETED",
          "sessionId": "web:lead-a:assistant:wo_01j...",
          "finishedAt": "2026-12-03T11:04:58.000Z"
        },
        "auditEntries": [
          {
            "id": 101,
            "action": "CREATED",
            "actorPrincipalId": "lead-a",
            "fromStatus": null,
            "toStatus": "PENDING",
            "fromVersion": null,
            "toVersion": 1,
            "detail": { "assigneePrincipalId": "member-a" },
            "traceId": "4bf92f3577b34da6a3ce929d0e0e4736",
            "createdAt": "2026-12-03T11:01:00.000Z"
          },
          {
            "id": 102,
            "action": "STATUS_CHANGED",
            "actorPrincipalId": "member-a",
            "fromStatus": "IN_PROGRESS",
            "toStatus": "COMPLETED",
            "fromVersion": 2,
            "toVersion": 3,
            "detail": { "childRunId": "run_child_01" },
            "traceId": "4bf92f3577b34da6a3ce929d0e0e4736",
            "createdAt": "2026-12-03T11:05:00.000Z"
          }
        ]
      }
    ],
    "generatedAt": "2026-12-03T11:06:00.000Z"
  },
  "timestamp": "2026-12-03T11:06:00.005Z",
  "traceId": "4bf92f3577b34da6a3ce929d0e0e4736"
}
```
