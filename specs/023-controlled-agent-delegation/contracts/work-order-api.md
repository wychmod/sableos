# REST API & Parent-Session Interaction Routing Contract（023-controlled-agent-delegation）

> 全部端点严格返回固定 **5 字段 `ApiResponse` 信封**（`code` / `message` / `data` / `timestamp` / `traceId`，`traceId` 为 `null` 时照常输出，禁止 `@JsonInclude(NON_NULL)`）。
> 所有响应均由 `TraceFilter` 写回 `X-Trace-Id` 与 W3C `traceparent`；日志中所有路径参数与外部输入经 `SensitiveDataSanitizer.sanitizeForLog(...)`（`replaceAll("[\r\n]", "_")`）净化。

---

## 1. 认证与授权规则（复用 018 `com.sableos.core.security`）

所有工单端点均属于新引入接口，**默认强制认证与对象级授权**（绝不采信未签名请求头、请求体 `userId` 或来源 IP）：

| 检查阶段 | 失败行为 | 规则 |
| --- | --- | --- |
| 身份解析（`AuthenticationResolver`） | `HTTP 401`（`UnauthenticatedException`） | 缺少有效凭证或凭证非法/过期即拒绝，返回标准 5 字段信封 |
| 对象归属校验（`AccessAuthorizer`） | `HTTP 403`（`ForbiddenException`） | - 查询类接口校验调用主体对 `parentRun`（以及 `workOrder` 对应 `childRun`）拥有 `RunAction.READ`<br>- 取消接口校验对 `childRun` / `parentRun` 拥有 `RunAction.CANCEL`<br>- 非归属且非管理员一律拒绝，不回显工单标题、摘要或他方运行 ID 存在详情 |
| 资源存在性 | `HTTP 404` | 已认证且具备入口访问权时，若 `runId` 或 `workOrderId` 不存在返回 `404` 5 字段信封 |
| 冲突 / 配额错误 | `HTTP 409` / `HTTP 429` | 幂等键参数冲突返回 `409`；超配额/并发限制返回 `429`（仅适用内部或扩展派工场景） |

---

## 2. REST 端点契约（`WorkOrderApiController`）

### 2.1 按父运行列出全部工单 — `GET /api/v1/runs/{runId}/work-orders`

- **认证与权限**：必需已验证 `Principal`（`401`）；校验对父运行 `{runId}` 的 `RunAction.READ`（`403`）；父运行不存在返回 `404`。
- **语义**：纯只读查询（支持运行中及重启后查询），按 `created_at ASC` 返回该父运行派发的所有工单，附带各工单对应的子会话、子运行引用、状态、耗时与用量汇总，支撑父运行逐个子运行下钻核对（FR-002、FR-003、SC-001）。
- **成功响应**（`HTTP 200 OK`，5 字段 `ApiResponse<WorkOrderListView>`）：

```json
{
  "code": 0,
  "message": "ok",
  "data": {
    "parentRunId": "run_0193c8a4f000000000000001",
    "parentSessionId": "web:user-a:researcher",
    "totalCount": 2,
    "items": [
      {
        "workOrderId": "wo_0193c8a4f2b19a01c3d4e5f6",
        "parentRunId": "run_0193c8a4f000000000000001",
        "parentSessionId": "web:user-a:researcher",
        "childRunId": "run_0193c8a4f2b19a01c3d4e5f7",
        "childSessionId": "web:user-a:researcher:wo-wo_0193c8a4f2b19a01c3d4e5f6",
        "idempotencyKey": "req-t1",
        "parentProfileName": "researcher",
        "targetProfileName": "researcher",
        "mode": "SYNC",
        "depth": 1,
        "traceId": "4bf92f3577b34da6a3ce929d0e0e4736",
        "taskTitle": "检索架构约束 T1",
        "grantedTools": ["read_file", "grep_search"],
        "workspaceId": null,
        "status": "COMPLETED",
        "terminal": true,
        "resultSummary": "已完成文档检索……",
        "errorMessage": null,
        "activeDurationMs": 842,
        "promptTokens": 310,
        "completionTokens": 95,
        "totalTokens": 405,
        "createdAt": "2026-12-03T10:20:01.000Z",
        "startedAt": "2026-12-03T10:20:01.012Z",
        "finishedAt": "2026-12-03T10:20:01.854Z"
      }
    ]
  },
  "timestamp": "2026-12-03T10:20:05.000Z",
  "traceId": "4bf92f3577b34da6a3ce929d0e0e4736"
}
```

---

### 2.2 查询单张工单详情 — `GET /api/v1/work-orders/{workOrderId}`

- **认证与权限**：必需已验证 `Principal`（`401`）；校验对工单所属父/子运行的 `RunAction.READ`（`403`）；工单不存在返回 `404`。
- **语义**：纯只读查询，绝不重跑子运行；当父运行已终结时仍以子运行与工单持久化记录中的唯一真实终态为准（Edge Case 1）。
- **成功响应**（`HTTP 200 OK`，5 字段 `ApiResponse<WorkOrderView>`）：`data` 结构与 2.1 中 `items[*]` 一致，另补充 `budgetMs` 与 `updatedAt`。

---

### 2.3 下钻查询工单关联子运行审计 — `GET /api/v1/work-orders/{workOrderId}/audit`

- **认证与权限**：必需已验证 `Principal`（`401`）；校验 `RunAction.READ`（`403`）；不存在返回 `404`。
- **语义**：通过 `work_orders.child_run_id` 读取 018 的 `RunRecord` 与 `RunAuditReader.readByRunId(childRunId)`，返回该子运行专属的 `llm_calls` 与 `tool_invocations`（含 `executionMode = "DENIED"` 的越权拦截记录），**绝不混入父运行或兄弟工单的审计行**（FR-003、SC-001、SC-002）。
- **成功响应**（`HTTP 200 OK`，5 字段 `ApiResponse<WorkOrderAuditResponseView>`）：

```json
{
  "code": 0,
  "message": "ok",
  "data": {
    "workOrderId": "wo_0193c8a4f2b19a01c3d4e5f6",
    "parentRunId": "run_0193c8a4f000000000000001",
    "parentSessionId": "web:user-a:researcher",
    "childRunId": "run_0193c8a4f2b19a01c3d4e5f7",
    "childSessionId": "web:user-a:researcher:wo-wo_0193c8a4f2b19a01c3d4e5f6",
    "traceId": "4bf92f3577b34da6a3ce929d0e0e4736",
    "status": "COMPLETED",
    "terminalReason": "COMPLETED",
    "activeDurationMs": 842,
    "llmCalls": [
      {
        "id": 101,
        "sessionId": "web:user-a:researcher:wo-wo_0193c8a4f2b19a01c3d4e5f6",
        "runId": "run_0193c8a4f2b19a01c3d4e5f7",
        "runAssociationAvailable": true,
        "attemptIndex": 1,
        "provider": "openai-local",
        "model": "gpt-4o-mini",
        "promptTokens": 310,
        "completionTokens": 95,
        "totalTokens": 405,
        "success": true,
        "errorMessage": null,
        "durationMs": 620,
        "createdAt": "2026-12-03T10:20:01.632Z"
      }
    ],
    "toolInvocations": [
      {
        "id": 205,
        "sessionId": "web:user-a:researcher:wo-wo_0193c8a4f2b19a01c3d4e5f6",
        "runId": "run_0193c8a4f2b19a01c3d4e5f7",
        "runAssociationAvailable": true,
        "toolCallId": "call_sub_1",
        "executionMode": "REAL",
        "toolName": "read_file",
        "success": true,
        "errorMessage": null,
        "durationMs": 48,
        "createdAt": "2026-12-03T10:20:01.700Z"
      },
      {
        "id": 206,
        "sessionId": "web:user-a:researcher:wo-wo_0193c8a4f2b19a01c3d4e5f6",
        "runId": "run_0193c8a4f2b19a01c3d4e5f7",
        "runAssociationAvailable": true,
        "toolCallId": "call_sub_2",
        "executionMode": "DENIED",
        "toolName": "write_file",
        "success": false,
        "errorMessage": "[DENIED:RUN_GRANT_DENIED] 本次运行授权不包含工具：write_file",
        "durationMs": 1,
        "createdAt": "2026-12-03T10:20:01.720Z"
      }
    ]
  },
  "timestamp": "2026-12-03T10:20:06.000Z",
  "traceId": "8f2a..."
}
```

---

### 2.4 幂等取消单张工单 — `POST /api/v1/work-orders/{workOrderId}/cancel`

- **认证与权限**：必需已验证 `Principal`（`401`）；校验 `RunAction.CANCEL`（`403`）；不存在返回 `404`。
- **语义**：
  - 若工单仍处于 `CREATED` / `RUNNING` / `WAITING_INPUT`：触发对应子运行的 `CancellationToken(USER_CANCELLED)`，如有挂起的 022 互动请求同步以 `CANCELLED` 关闭，通过单终态 CAS 将子 `RunRecord` 与 `WorkOrder` 同步迁移至 `CANCELLED`，并返回 `cancelAccepted: true, alreadyTerminal: false`。
  - 若工单已处于任一终态（`COMPLETED` / `FAILED` / `TIMED_OUT` / `CANCELLED`）：幂等返回 `HTTP 200 OK`、`cancelAccepted: false, alreadyTerminal: true` 以及当前真实唯一终态，绝不覆盖原终态、绝不触发新执行。
  - 若是对**父运行**调用 018 的 `POST /api/v1/runs/{parentRunId}/cancel`，`RunCoordinator` 通过取消回调调用 `DelegationService.cancelControlledChildren(parentRunId, USER_CANCELLED)`，自动级联取消全部仍由父运行控制的活跃工单并阻断后续新派发。
- **成功响应**（`HTTP 200 OK`，5 字段 `ApiResponse<WorkOrderCancelView>`）：

```json
{
  "code": 0,
  "message": "ok",
  "data": {
    "workOrderId": "wo_0193c8a4f2b19a01c3d4e5f6",
    "childRunId": "run_0193c8a4f2b19a01c3d4e5f7",
    "status": "CANCELLED",
    "cancelAccepted": true,
    "alreadyTerminal": false,
    "terminalReason": "USER_CANCELLED",
    "finishedAt": "2026-12-03T10:20:10.000Z"
  },
  "timestamp": "2026-12-03T10:20:10.005Z",
  "traceId": "a1b2..."
}
```

---

## 3. 父会话呈现与 022 子运行互动路由契约（FR-004 / FR-007）

本节定义 023 与 `022-web-interaction-approval` 在有人值守与无人值守两类场景下的精确协作契约，确保满足 `TC-023-04` 与 SC-003：

### 3.1 有人值守同步工单触发提问或审批

```mermaid
sequenceDiagram
    participant U as 授权主体（父会话客户端）
    participant P as 父运行 (parentRunId / parentSessionId)
    participant D as DelegationService & ChildInteractionRouter
    participant C as 子运行 (childRunId / childSessionId)
    participant I as 022 InteractionService (run_interactions)

    P->>D: delegate_task (SYNC, 共享 RunBudget)
    D->>C: 启动子虚拟线程 (共享同一 RunBudget)
    C->>I: 发起 QUESTION / APPROVAL (绑定 run_id = childRunId)
    I-->>D: onChildWaiting(childRunId, requestId)
    D->>D: WorkOrder -> WAITING_INPUT; 冻结共享 RunBudget 活跃计时
    D->>P: 父运行同步进入 WAITING_INPUT（释放写锁），发 RUN_WAITING
    P-->>U: 父会话事件流/待处理交互列表展示问题（含 workOrderId, childRunId, requestId）
    U->>I: 提交合法答复/审批 (POST 022 decision endpoint, 携带 requestId)
    I->>I: 校验 018 身份 + 022 权限 + 单决定 CAS (绑定 childRunId 仅生效一次)
    I-->>D: onChildResumed(childRunId, requestId)
    D->>D: WorkOrder -> RUNNING; 恢复原剩余共享 RunBudget（不重置）
    D->>C: 恢复子运行完成剩余推理 -> COMPLETED
    D->>P: 恢复父运行，回填工单摘要 -> COMPLETED
```

### 3.2 父运行事件 `RUN_WAITING` / `RUN_RESUMED` 路由载荷约定

- 当同步子运行引发父运行同步等待时，父运行在 018 SSE 流发布的 `RUN_WAITING` 事件遵循 018 前向兼容规则，其 `payload` 包含：
  - `requestId`（022 `run_interactions.request_id`）
  - `interactionType`（`"QUESTION"` | `"APPROVAL"`）
  - `origin`: `"CHILD_WORK_ORDER"`
  - `workOrderId`、`childRunId`、`childSessionId`、`targetProfile`
  - `expiresAt`（022 独立等待到期时间）
  - `prompt` / `options` / 脱敏参数摘要（遵循 022 FR-005，绝不泄露凭据）
- 父会话待处理交互视图（022 列表查询）聚合展示「直接归属父运行」与「归属父运行活跃同步子工单」的 `PENDING` 交互请求，但每条记录显式暴露真实 `runId = childRunId` 与 `workOrderId`。
- **答复与重放规则**：
  1. 客户端向 022 的决定端点提交 `requestId` 的答复或审批决定；
  2. 服务端按 018 核验调用方身份与父/子运行归属权限，并按 022 核验答复/审批资格；
  3. 合法决定经 022 单决定 CAS 落库到实际 `childRunId`（只触发子运行恢复**一次**）；
  4. 相同主体以相同决定重放：幂等返回已生效决定，不二次恢复子运行、不产生额外执行；
  5. 不同决定或无权主体提交：分别返回 `409` / `403`，子运行不受干扰；
  6. 等待期限到期或父/工单被取消：按先成立的状态收敛为 `TIMED_OUT` 或 `CANCELLED`，子运行与父运行均不继续执行新步骤。

### 3.3 无人值守入口快速失败契约

- 当父运行的 `entryPoint` 属于无人值守入口（如 `scheduler`、`web_sync` 无交互旧同步入口），或父 Profile 未启用 `delegation.allow_interaction: true` 时：
  - `ChildInteractionRouter.isInteractiveSupported(childRunId)` 恒返回 `false`；
  - 子运行内部触发 `ask_user` 或需审批动作时，直接走 022 无人值守快速失败路径（返回明确的不支持/拒绝错误，并按 `childRunId` 记入工具失败/拒绝审计）；
  - **严格保证**：`run_interactions` 写入条数为 `0`，`WorkOrder` 与子 `RunRecord` 均**不进入** `WAITING_INPUT`。
