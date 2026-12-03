# REST & SSE API Contract（018-live-run-events）

> 所有非流式 JSON 端点与流式端点握手前错误均严格返回 **5 字段 `ApiResponse` 信封**（`code` / `message` / `data` / `timestamp` / `traceId`，`traceId` 为 `null` 时照常输出，禁 `@JsonInclude(NON_NULL)`）。
> 所有响应均由 `TraceFilter` 写回 `X-Trace-Id` 与 W3C `traceparent`。

## 1. 认证与授权约定（FR-004）

### 1.1 可信凭证来源

| 方式 | 请求头 / 属性 | 配置项 | 说明 |
| --- | --- | --- | --- |
| Bearer Token | `Authorization: Bearer <token>` | `sableos.security.tokens[*]` | 服务端常量时间比对，映射为可信 `Principal(id, type, roles, allowedAgents)` |
| 签名网关头 | `X-Sableos-Principal`, `X-Sableos-Roles`, `X-Sableos-Timestamp`, `X-Sableos-Signature` | `sableos.security.gateway.shared-secret` | HMAC-SHA256 校验，时间戳窗口 ±300s；原始未签名头一律忽略 |
| mTLS 客户端证书 | Servlet `X509Certificate` | `sableos.security.mtls.enabled` | 容器校验证书后映射 Subject |

**严禁授信项**：请求体 `userId`、未签名 `X-User-Id`、回环/内网来源 IP（`127.0.0.1` / `10.x` / `192.168.x`）均**不能**证明认证或授权。

### 1.2 错误状态码与信封（`GlobalExceptionHandler` 新增 `401` / `403`）

- **HTTP `401 Unauthorized`**（`UnauthenticatedException`）：未认证或凭证无效/过期访问新端点，或未认证访问 `visibility=protected` 的会话。
  ```json
  {
    "code": 401,
    "message": "Authentication required",
    "data": null,
    "timestamp": "2026-12-03T10:15:30.123Z",
    "traceId": "4bf92f3577b34da6a3ce929d0e0e4736"
  }
  ```
- **HTTP `403 Forbidden`**（`ForbiddenException`）：已认证主体无权操作目标会话或运行（如用户 B 访问/订阅/查询/取消用户 A 的受保护会话或运行）。
  ```json
  {
    "code": 403,
    "message": "Access denied",
    "data": null,
    "timestamp": "2026-12-03T10:15:30.123Z",
    "traceId": "4bf92f3577b34da6a3ce929d0e0e4736"
  }
  ```
- 安全卫生：`401`/`403` 与 `500`/`503` 错误消息均不得回显凭据、Token、上游密钥或他人会话内容。

## 2. 新增运行与流式端点

### 2.1 发起会话流式运行 — `POST /api/v1/sessions/{id}/runs/stream`

- **认证与权限**：必需已验证 `Principal`（未认证 `401`）；校验 `SessionAction.RUN`（越权 `403`）；会话不存在返回 `404`。
- **请求体**（`application/json`）：
  ```json
  {
    "content": "请查询今日天气并总结"
  }
  ```
  - 校验：`content` 非空、非纯空白，长度 ≤ `32768` 字符（复用 `ApiConstraints.requireMessage`；超长或空白返回 `400` 5 字段信封）。
- **成功响应**（`HTTP 200 OK`，`Content-Type: text/event-stream;charset=UTF-8`）：
  - 响应头：`X-Run-Id: <runId>`、`X-Trace-Id: <traceId>`、`Cache-Control: no-cache, no-transform`、`X-Accel-Buffering: no`。
  - SSE 帧格式（每帧含 `id`、`event`、`data`）：
    ```text
    id: 1
    event: RUN_ACCEPTED
    data: {"eventId":"evt_1","runId":"run_01...","sessionId":"web:user-a:assistant","traceId":"4bf9...","seq":1,"type":"RUN_ACCEPTED","timestamp":"2026-12-03T10:15:30.000Z","payload":{"entryPoint":"web_stream","profileName":"assistant","status":"ACCEPTED","deadlineAt":"2026-12-03T10:16:30.000Z","parentRunId":null}}

    id: 2
    event: TEXT_DELTA
    data: {"eventId":"evt_2","runId":"run_01...","sessionId":"web:user-a:assistant","traceId":"4bf9...","seq":2,"type":"TEXT_DELTA","timestamp":"2026-12-03T10:15:30.120Z","payload":{"text":"第一段","turn":1,"streaming":true}}

    id: 3
    event: TOOL_STARTED
    data: {"eventId":"evt_3","runId":"run_01...","sessionId":"web:user-a:assistant","traceId":"4bf9...","seq":3,"type":"TOOL_STARTED","timestamp":"2026-12-03T10:15:30.200Z","payload":{"toolCallId":"call_t1","toolName":"http_get","turn":1,"argumentKeys":["url"],"argumentPreview":"url=https://...","redacted":false}}

    id: 4
    event: TOOL_FINISHED
    data: {"eventId":"evt_4","runId":"run_01...","sessionId":"web:user-a:assistant","traceId":"4bf9...","seq":4,"type":"TOOL_FINISHED","timestamp":"2026-12-03T10:15:30.520Z","payload":{"toolCallId":"call_t1","toolName":"http_get","turn":1,"success":true,"durationMs":315,"summary":"HTTP 200 OK ... [REDACTED]","truncated":false,"redacted":true}}

    id: 5
    event: RUN_TERMINAL
    data: {"eventId":"evt_5","runId":"run_01...","sessionId":"web:user-a:assistant","traceId":"4bf9...","seq":5,"type":"RUN_TERMINAL","timestamp":"2026-12-03T10:15:31.010Z","payload":{"status":"COMPLETED","terminalReason":"COMPLETED","errorMessage":null,"partialOutputIncomplete":false,"finishedAt":"2026-12-03T10:15:31.005Z"}}
    ```
- **时限与断线语义**：
  - 受理时固化 `deadlineAt = acceptedAt + sableos.run.default-timeout`（默认 60 秒），排队等待 `sessionLock` 的耗时与执行耗时合并计入。
  - 客户端断开 TCP/HTTP 连接仅注销当前订阅者，不取消运行、不重置 `deadlineAt`。

### 2.2 发起管理台固定会话流式运行 — `POST /api/v1/agents/{name}/session/runs/stream`

- **认证与权限**：必需已验证 `Principal`（`401`）；Agent 不存在返回 `404`；使用该主体的固定管理台会话（或经授权的固定会话，归属当前 `Principal`，`visibility=protected`）。
- **请求体与响应**：与 `POST /api/v1/sessions/{id}/runs/stream` 完全一致（`entryPoint = "web_admin_stream"`）。

### 2.3 订阅既有活跃运行事件 — `GET /api/v1/runs/{runId}/events`

- **认证与权限**：必需已验证 `Principal`（`401`）；校验 `RunAction.SUBSCRIBE`（越权 `403`）；不存在 `404`。
- **行为**：
  - 若运行仍活跃（`ACCEPTED` / `RUNNING`）：注册新订阅者，仅推送附着之后产生的实时事件（首版不做历史逐条补发）。
  - 若运行已终态：立即发送单条终态快照事件 `RUN_TERMINAL`（含实际 `status`/`terminalReason`/`errorMessage`/`partialOutputIncomplete`/`finishedAt`）后正常结束 SSE 流。
  - 绝不触发新的模型或工具执行。

### 2.4 查询运行状态 — `GET /api/v1/runs/{runId}`

- **认证与权限**：必需已验证 `Principal`（`401`）；校验 `RunAction.READ`（越权 `403`）；不存在 `404`。
- **行为**：纯只读查询（支持进程运行中及重启后查询），绝不重跑模型或工具。
- **响应**（`HTTP 200 OK`，5 字段 `ApiResponse<RunStatusView>`）：
  ```json
  {
    "code": 0,
    "message": "ok",
    "data": {
      "runId": "run_01...",
      "sessionId": "web:user-a:assistant",
      "parentRunId": null,
      "profileName": "assistant",
      "entryPoint": "web_stream",
      "traceId": "4bf92f3577b34da6a3ce929d0e0e4736",
      "status": "COMPLETED",
      "terminal": true,
      "terminalReason": "COMPLETED",
      "errorMessage": null,
      "partialOutputIncomplete": false,
      "lastSeq": 5,
      "acceptedAt": "2026-12-03T10:15:30.000Z",
      "startedAt": "2026-12-03T10:15:30.005Z",
      "deadlineAt": "2026-12-03T10:16:30.000Z",
      "finishedAt": "2026-12-03T10:15:31.005Z"
    },
    "timestamp": "2026-12-03T10:15:32.000Z",
    "traceId": "9a1c..."
  }
  ```

### 2.5 查询单次运行审计对账 — `GET /api/v1/runs/{runId}/audit`

- **认证与权限**：必需已验证 `Principal`（`401`）；校验 `RunAction.READ`（越权 `403`）；不存在 `404`。
- **用途**：供自动化对账与诊断读取该 `runId` 专属的 `llm_calls` 与 `tool_invocations`（不含其他 run 或其他会话记录，零串账；结果摘要已脱敏）。
- **响应**（`HTTP 200 OK`，5 字段 `ApiResponse<RunAuditView>`）：
  ```json
  {
    "code": 0,
    "message": "ok",
    "data": {
      "runId": "run_01...",
      "sessionId": "web:user-a:assistant",
      "traceId": "4bf92f3577b34da6a3ce929d0e0e4736",
      "llmCalls": [
        {
          "id": 12,
          "runId": "run_01...",
          "runAssociationAvailable": true,
          "attemptIndex": 1,
          "provider": "openai-local",
          "model": "gpt-test",
          "promptTokens": 42,
          "completionTokens": 18,
          "totalTokens": 60,
          "success": true,
          "errorMessage": null,
          "durationMs": 410,
          "createdAt": "2026-12-03T10:15:30.415Z"
        }
      ],
      "toolInvocations": [
        {
          "id": 7,
          "runId": "run_01...",
          "runAssociationAvailable": true,
          "toolCallId": "call_t1",
          "executionMode": "REAL",
          "toolName": "http_get",
          "success": true,
          "errorMessage": null,
          "durationMs": 315,
          "createdAt": "2026-12-03T10:15:30.515Z"
        }
      ]
    },
    "timestamp": "2026-12-03T10:15:33.000Z",
    "traceId": "b72e..."
  }
  ```

### 2.6 幂等取消运行 — `POST /api/v1/runs/{runId}/cancel`

- **认证与权限**：必需已验证 `Principal`（`401`）；校验 `RunAction.CANCEL`（越权 `403`）；不存在 `404`。
- **幂等行为**：
  - 首次对活跃运行请求取消 → 触发 `CancellationToken`、执行单终态 CAS 迁移为 `CANCELLED` 并发布唯一 `RUN_TERMINAL(CANCELLED)`；返回 `cancelAccepted: true`, `alreadyTerminal: false`, `status: "CANCELLED"`。
  - 若完成/超时/失败已先赢得终态，或对已取消运行重复请求取消 → 返回 `HTTP 200 OK`、`alreadyTerminal: true` 以及当前唯一终态（绝不触发新运行、绝不覆盖原终态、绝不发第二条终态事件）。
- **响应**（`HTTP 200 OK`，5 字段 `ApiResponse<RunCancelView>`）：
  ```json
  {
    "code": 0,
    "message": "ok",
    "data": {
      "runId": "run_01...",
      "status": "CANCELLED",
      "cancelAccepted": true,
      "alreadyTerminal": false,
      "terminalReason": "USER_CANCELLED",
      "finishedAt": "2026-12-03T10:15:35.000Z"
    },
    "timestamp": "2026-12-03T10:15:35.002Z",
    "traceId": "c91f..."
  }
  ```

## 3. 既有同步端点回归与受保护会话防护契约

| 端点 | 既有契约保持（H2 回归） | 018 新增防护（FR-004 / FR-007） |
| --- | --- | --- |
| `POST /api/v1/sessions` | 沿用 017 `newConversation` 契约与 5 字段 `ApiResponse<SessionView>` | 若调用方已认证，强制写入 `owner_principal_id = principal.id()`、`visibility = protected`（不采信客户端自报 `userId` 作为所有权）；未认证仅在 `unauthenticated-local` 模式创建 `unprotected` 会话（`enforced` 模式返回 `401`） |
| `POST /api/v1/sessions/{id}/messages` | 保持 5 字段 `ApiResponse<ReplyView>`、`32768` 字符允许、`32769` 返回 `400`、60 秒超时返回 `504` | 目标会话为 `protected` 时强制校验 `SessionAction.RUN`（未认证 `401`，越权 `403`）；内部创建 `entryPoint = "web_sync"` 的 `RunRecord` 使审计落真实 `run_id` |
| `GET /api/v1/sessions` | 按 `lastActiveAt` 倒序最多 100 条，支持 `?status=` | 存储层过滤：绝不返回调用方无权的 `protected` 会话（未认证只返回 `unprotected`） |
| `GET /api/v1/sessions/{id}` | 返回最多 100 条历史，归档同样可查 | 目标为 `protected` 时强制 `SessionAction.READ`（未认证 `401`，越权 `403`） |
| `DELETE /api/v1/sessions/{id}` | 软归档，幂等 | 目标为 `protected` 时强制 `SessionAction.ARCHIVE`（未认证 `401`，越权 `403`） |
| `GET/POST /api/v1/agents/{name}/session*` | 固定管理台会话幂等契约不变 | 若对应会话为 `protected` 或 `enforced` 模式，强制身份与归属校验 |

## 4. 新增配置属性（`application.yaml`）

```yaml
sableos:
  run:
    default-timeout: 60s              # 普通 Web 流式运行默认总时限（受理起计，含排队）
    subscriber-queue-capacity: 256    # 单 SSE 订阅者有界队列容量（满则断该订阅者，不阻断生产者）
  security:
    mode: enforced                    # enforced（默认，新入口强制认证）| unauthenticated-local（仅限独立本地可信工作区旧入口）
    tokens: []                        # 可选静态 Bearer Token 列表：[{id, token, type, roles, allowed-agents}]
    gateway:
      shared-secret: ${SABLEOS_SECURITY_GATEWAY_SECRET:}
      max-skew-seconds: 300
    mtls:
      enabled: false
```

## 5. 管理台前端 SSE 客户端契约（`sableos-web/src/main/frontend/`）

1. **传输与鉴权**：`src/api/sse.ts` 使用 `fetch(..., { method: 'POST', headers: { 'Content-Type': 'application/json', Accept: 'text/event-stream', ...(bearerToken ? { Authorization: ... } : {}) }, credentials: 'same-origin', signal })` + `response.body.getReader()` 逐块解析 SSE 帧（处理跨 TCP 分片的行缓冲与 `\r\n` / `\n\n` 帧分隔）。
2. **握手前错误处理**：若 `!response.ok`（`400`/`401`/`403`/`404`/`500`），按统一 5 字段 `ApiResponse` 解析并抛出 `ApiError`，界面展示可读错误与 `traceId`。
3. **事件处理状态机**：
   - `RUN_ACCEPTED` → 记录 `runId`、`deadlineAt`，启用「取消」按钮；
   - `TEXT_DELTA` → 立即追加到当前流式回复气泡（首个分片到达即渲染，不等终态）；
   - `TOOL_STARTED` → 按 `toolCallId` 新增/更新「执行中」工具进度条目（展示 `toolName` 与安全参数摘要）；
   - `TOOL_FINISHED` → 按 `toolCallId` 将对应条目更新为成功/失败并展示 `durationMs` 与服务端筛选后的 `summary`（绝不渲染原始凭据）；
   - **未知非终态事件**（如未来 `RUN_WAITING` / `RECOVERY_STAGE`）→ 跳过并保持流监听，不报错；
   - `RUN_TERMINAL` → 禁用取消按钮，显示终态标签；若 `partialOutputIncomplete=true` 标注「输出未完成」；若 `status === 'COMPLETED'` 立即回刷 `getSession(id)`（或 `getAgentSession(name)`）对齐持久化历史。
4. **断线自同步**：若流在收到 `RUN_TERMINAL` 前意外断开（网络抖动或用户切换），前端通过 `getRunStatus(runId)` 轮询/查询最新状态直到终态，绝不自动重发原始消息。
5. **主动取消**：点击「取消」调用 `cancelRun(runId)`（`POST /api/v1/runs/{runId}/cancel`），支持幂等点击，不中断状态核验。
