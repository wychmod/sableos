# Web Interaction & Approval API Contract（022-web-interaction-approval）

> 所有非流式 JSON 端点与流式端点握手前错误均严格返回 **5 字段 `ApiResponse` 信封**（`code` / `message` / `data` / `timestamp` / `traceId`，`traceId` 为 `null` 时照常输出，禁 `@JsonInclude(NON_NULL)`）。
> 所有认证与对象授权沿用 018 可信身份体系（Bearer Token / HMAC 签名网关头 / mTLS）；原始客户端 `userId` 与内网 IP 绝不授信。

## 1. 认证、授权与可审批者规则（`401` / `403`）

| 场景 | HTTP 状态码 | 错误信封与行为 |
| --- | --- | --- |
| 未认证或凭证非法/过期调用流式交互、查询交互列表、提交答复/审批 | `401 Unauthorized` | `{"code":401,"message":"Authentication required","data":null,"timestamp":"...","traceId":"..."}`；零状态写入 |
| 服务端处于 `sableos.security.mode=unauthenticated-local`（未配置可信身份）时，请求开启 `interactive: true` | `403 Forbidden` | `{"code":403,"message":"未配置可信身份，Web 交互与审批不可用","data":null,"timestamp":"...","traceId":"..."}` |
| 已认证但无权访问目标会话/运行的主体查询 `GET /api/v1/runs/{runId}/interactions` | `403 Forbidden` | 拒绝且不暴露问题正文、目标地址或参数摘要 |
| 已认证但不在 `eligiblePrincipals` / `eligibleRoles` 或无权审批目标运行的主体调用 `POST /api/v1/interactions/{requestId}/respond` | `403 Forbidden` | 拒绝且 `run_interactions` 状态与 `version` 零变更，工具执行 0 次 |

**缺省可答复/可审批判定规则**：
- **`QUESTION`**：允许 `principal.id().equals(interaction.initiatorPrincipalId())` 或 `principal.isAdmin()`；其他已认证用户一律 `403`。
- **`APPROVAL`**：要求主体同时满足：
  1. 持有 `sableos.interaction.approver-roles`（默认 `["APPROVER", "ADMIN"]`）中的至少一个角色（或在 `eligiblePrincipals` 中被显式列明）；
  2. 对目标 Agent/运行具备授权范围（`principal.isAdmin()`，或 `principal.id().equals(run.ownerPrincipalId())`，或 `principal.allowedAgents().isEmpty()` / `principal.allowedAgents().contains(run.profileName())`）。
  - 普通 `USER`（无 `APPROVER`/`ADMIN` 角色）即便作为发起者提交 `APPROVE` 也会被拒（`403`）；合法审批者可批准或拒绝。

## 2. 流式运行显式启用交互开关

### 2.1 `POST /api/v1/sessions/{id}/runs/stream` 与 `POST /api/v1/agents/{name}/session/runs/stream`

在 018 既有请求体上向后兼容扩展两个可选字段：

```json
{
  "content": "请汇总今日发布清单，确认后再通知 ops 渠道",
  "interactive": true,
  "waitTimeoutSeconds": 180
}
```

| 字段 | 类型 | 必填 | 默认值 | 校验与语义 |
| --- | --- | --- | --- | --- |
| `content` | `string` | 是 | — | 1 ~ 32768 字符（沿用 `ApiConstraints.requireMessage`） |
| `interactive` | `boolean` | 否 | `false` | 显式 opt-in；缺省或 `false` 时完全沿用 018 非交互行为（遇 `ask_user`/需审批动作快速失败） |
| `waitTimeoutSeconds` | `integer` | 否 | `sableos.interaction.default-wait-timeout`（默认 `900`） | 仅 `interactive=true` 时生效；`< 1` 返回 `400`，超过 `max-wait-timeout` 裁剪为上限 |

- **握手前校验顺序**：认证（`401`）→ `interactive=true` 可信身份模式校验（`403`）→ 参数校验（`400`）→ 会话存在与 `SessionAction.RUN` 权限（`404`/`403`）→ **同会话忙碌检查（`409`）**→ 受理并开始 SSE 流（`200 text/event-stream`）。
- **SSE 流内新增事件**：`RUN_WAITING`（挂起并释锁释线程）与 `RUN_RESUMED`（答复/批准/拒绝后继续原 `runId`），负载定义见 [interaction-core.md](./interaction-core.md#4-runeventtyperun_waiting-与-run_resumed-事件载荷契约)。客户端在 `RUN_WAITING` 后断开 SSE 不取消等待，可后续通过 `GET /api/v1/runs/{runId}/events` 重新附着或轮询 `GET /api/v1/runs/{runId}` 与 `GET /api/v1/runs/{runId}/interactions`。

## 3. 新增交互查询与提交端点

### 3.1 查询运行的交互请求列表 — `GET /api/v1/runs/{runId}/interactions`

- **认证与权限**：必须已认证（`401`）；校验 `RunAction.READ` 或审批者可见权限（`403`）；`runId` 不存在返回 `404`。
- **行为**：纯只读查询（支持进程重启后、软归档会话后查询）；惰性检查并同步已过期但尚未被清扫器扫描的 `PENDING` 行。
- **响应**（`HTTP 200 OK`，5 字段 `ApiResponse<List<RunInteractionView>>`）：

```json
{
  "code": 0,
  "message": "ok",
  "data": [
    {
      "requestId": "req_01j8a9b2c3d4e5f6a7b8c9d0",
      "runId": "run_01j8a9...",
      "sessionId": "web:user-a:assistant",
      "interactionType": "APPROVAL",
      "status": "PENDING",
      "initiatorPrincipalId": "user-a",
      "toolCallId": "call_notify_1",
      "toolName": "notify",
      "logicalTarget": "ops",
      "resolvedTarget": "https://hooks.a.example/alert",
      "targetVersion": "9e107d9d372bb6826bd81d3542a419d6...",
      "paramsHash": "2c26b46b68ffc68ff99b453c1d304134...",
      "paramsSummary": "channel=ops, content=发布完成（版本 v1.2）",
      "question": null,
      "decidedByPrincipalId": null,
      "decisionNote": null,
      "decidedAt": null,
      "executionPhase": "NONE",
      "executionOutcome": "NONE",
      "executionToolInvocationId": null,
      "invalidationReason": null,
      "expiresAt": "2026-12-03T10:30:30.000Z",
      "createdAt": "2026-12-03T10:15:30.000Z"
    }
  ],
  "timestamp": "2026-12-03T10:15:31.000Z",
  "traceId": "4bf92f3577b34da6a3ce929d0e0e4736"
}
```

- 当 `interactionType == "QUESTION"` 时，`question` 字段包含：
  ```json
  {
    "prompt": "请选择本次日报覆盖的环境范围",
    "options": ["staging", "production"],
    "allowNote": true,
    "noteLabel": "补充说明（可选）"
  }
  ```
- **安全红线**：响应体绝不含 `runs.suspended_state_json` 原文或未脱敏工具参数；`resolvedTarget` 与 `paramsSummary` 均已由服务端完成凭据脱敏。

### 3.2 提交交互决定（答复 / 批准 / 拒绝） — `POST /api/v1/interactions/{requestId}/respond`

- **认证与权限**：必须已认证（`401`）；`requestId` 不存在返回 `404`；通过 `AccessAuthorizer.requireInteractionRespondAccess` 核验对象授权及可答复/可审批身份（`403`）。
- **请求体**（`application/json`）：
  - **回答问题（`QUESTION`）**：
    ```json
    {
      "decision": "ANSWER",
      "selectedOption": "production",
      "answerText": "仅统计今日已上线模块",
      "note": "含回滚记录"
    }
    ```
  - **审批通过或拒绝（`APPROVAL`）**：
    ```json
    {
      "decision": "APPROVE",
      "note": "已核对目标 hooks.a.example，同意发送"
    }
    ```
    或 `"decision": "DENY"`（建议附 `note` 告知拒绝原因，反馈给运行）。
- **参数校验（`400 Bad Request`）**：
  - `QUESTION` 仅接受 `decision = "ANSWER"`，且 `selectedOption` 与 `answerText` 不可同时为空；若问题定义了非空 `options` 且传了 `selectedOption`，必须命中候选项（或同时启用自由文本）。
  - `APPROVAL` 仅接受 `decision = "APPROVE"` 或 `"DENY"`。
  - `answerText` ≤ 8192 字符，`note` ≤ 2000 字符。
- **成功与幂等重放响应**（`HTTP 200 OK`，5 字段 `ApiResponse<RespondInteractionView>`）：
  ```json
  {
    "code": 0,
    "message": "ok",
    "data": {
      "requestId": "req_01j8a9b2c3d4e5f6a7b8c9d0",
      "runId": "run_01j8a9...",
      "status": "APPROVED",
      "idempotentReplay": false,
      "runStatus": "RUNNING",
      "resumeScheduled": true,
      "decidedByPrincipalId": "approver-1",
      "decidedAt": "2026-12-03T10:17:00.000Z"
    },
    "timestamp": "2026-12-03T10:17:00.010Z",
    "traceId": "7d1a..."
  }
  ```
  - 同一主体以相同规范内容重复提交时，返回 `HTTP 200 OK`，`idempotentReplay: true`，`resumeScheduled: false`，绝不二次恢复或二次执行工具。
- **状态冲突响应**（`HTTP 409 Conflict`，5 字段 `ApiResponse<Void>`）：
  - 对已生效决定提交不同内容（例如已 `APPROVED` 后提交 `DENY`，或已 `ANSWERED` 后提交不同答案）；
  - 对已 `EXPIRED` 或已 `CANCELLED` 的请求提交决定；
  - 均返回 `HTTP 409 Conflict`，绝不覆盖原决定。

### 3.3 `GET /api/v1/runs/{runId}` 兼容扩展

在 018 的 `RunStatusView` 中增加两个只读字段（纯追加，向后兼容）：
- `waitingRequestId`（`string | null`）：处于 `WAITING_INPUT` 时为当前 `requestId`，否则 `null`；
- `activeElapsedMs`（`long`）：已累计消耗的活跃执行时间（毫秒，不含持久化等人时长）。

## 4. 全入口同会话忙碌契约（`409 Conflict` & CLI）

当目标 `sessionId` 存在 `status = 'WAITING_INPUT'` 的运行时，各入口行为严格统一：

| 入口 | 行为与状态码 | 响应形状 | 数据库副作用 |
| --- | --- | --- | --- |
| `POST /api/v1/sessions/{id}/messages`（旧同步 HTTP） | `HTTP 409 Conflict` | 既有 5 字段 `ApiResponse`（`code: 409`, `message: "会话正在等待交互响应，暂不可发送新消息（runId=..., requestId=...）"`, `data: null`, `timestamp`, `traceId`） | 零新 `runs` 行、零新 `SessionMessage` |
| `POST /api/v1/agents/{name}/session/messages`（管理台固定会话同步 HTTP） | `HTTP 409 Conflict` | 既有 5 字段 `ApiResponse` | 零新 `runs` 行、零新 `SessionMessage` |
| `POST /api/v1/sessions/{id}/runs/stream`（新 Web 流式） | 握手前 `HTTP 409 Conflict` | 5 字段 `ApiResponse` | 零新 `runs` 行、零新 `SessionMessage` |
| `POST /api/v1/agents/{name}/session/runs/stream`（管理台固定会话流式） | 握手前 `HTTP 409 Conflict` | 5 字段 `ApiResponse` | 零新 `runs` 行、零新 `SessionMessage` |
| `sableos chat --session <id>`（CLI） | 捕获 `SessionBusyException` | 终端打印同口径忙碌提示（含 `runId` / `requestId`），**保持终端 REPL 循环不退出** | 零新 `runs` 行、零新 `SessionMessage` |
| `GET /api/v1/sessions/{id}`、`GET /api/v1/agents/{name}/session` | `HTTP 200 OK` | 正常返回历史（经 018 鉴权） | 只读 |
| 其他 `sessionId` 的消息/流式请求 | 正常执行 | 正常返回（会话写入锁已释放） | 互不阻塞 |

## 5. 新增配置属性（`application.yaml`）

```yaml
sableos:
  interaction:
    default-wait-timeout: 15m                  # 独立交互等待默认期限（不计入 60s 活跃执行预算）
    max-wait-timeout: 24h                      # 单次请求可申请的最大等待期限上限
    expiry-sweep-interval: 5s                  # 后台到期清扫器轮询间隔（配合提交/查询惰性检查）
    approval-required-tools:                   # 在交互式 Web 运行中需人工审批才执行的工具清单
      - notify
      - shell_exec
      - write_file
      - edit_file
      - http_post
    approver-roles:                            # 获准执行 APPROVAL 决定的角色集合
      - APPROVER
      - ADMIN
    reprompt-on-target-drift: true             # 批准后实际目标/版本变更且新目标仍合法时，令旧审批失效并重发新审批请求
```

## 6. 管理台前端 Q&A 与审批抽屉契约（`sableos-web/src/main/frontend/`）

1. **显式开启开关**（`SessionsPage.vue`、`AgentDetailPage.vue` 会话页签）：
   - 对话输入框旁提供「启用交互问答与审批」勾选开关（默认关闭以保持既有流式/同步兼容；打开后流式请求携带 `interactive: true`）。
   - 若服务端返回 `401`/`403`（未配置可信身份或无权），在页面清晰展示可读错误与 `traceId`。
2. **等待态与忙碌提示**：
   - SSE 收到 `RUN_WAITING`（或页面刷新后 `GET /api/v1/runs/{runId}` 返回 `status === 'WAITING_INPUT'`）时，自动加载 `GET /api/v1/runs/{runId}/interactions` 并弹出/展开 **`InteractionDrawer.vue`**。
   - 等待期间同会话发送框显示「当前会话有待处理的提问/审批」提示；若用户仍尝试从其他标签页或接口发送，收到 `409` 后保留当前会话历史并引导打开待处理抽屉。
   - 切换查看其他会话或读取当前会话历史完全畅通。
3. **`InteractionDrawer.vue` 展示与提交契约**：
   - **提问模式（`QUESTION`）**：渲染问题正文、单选/选项按钮组（`options`）、可选自由输入与补充说明文本框（`allowNote`）、到期倒计时；提交后调用 `POST /api/v1/interactions/{requestId}/respond`（`decision: "ANSWER"`），按钮置灰防连点（且服务端幂等兜底）。
   - **审批模式（`APPROVAL`）**：醒目展示动作/工具名（`toolName`）、逻辑目标（`logicalTarget`）、**经解析的实际目标（`resolvedTarget`）**、目标版本指纹前 12 位（`targetVersion`）、**不含秘密的参数摘要（`paramsSummary`）**、审批备注框以及「批准（`APPROVE`）」与「拒绝（`DENY`）」双按钮。
   - 收到 `RUN_RESUMED` 后收起/标绿已完成卡片并继续流式渲染原 `runId` 后续增量；若目标漂移生成了新的 `PENDING` 审批请求（新 `RUN_WAITING`），抽屉自动切换到新请求并标明原审批已因目标变更失效。
   - 收到 `RUN_TERMINAL` 后同步最终状态并回刷 `getSession(id)`。
