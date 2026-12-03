# Admin & Audit REST API Contract: 生命周期 Hook（`029-runtime-lifecycle-hooks`）

> 所有端点均严格返回固定 **5 字段 `ApiResponse` 信封**（`code` / `message` / `data` / `timestamp` / `traceId`，`traceId` 为 `null` 时照常输出，禁 `@JsonInclude(NON_NULL)`），并由 `TraceFilter` 回写 `X-Trace-Id` 与 W3C `traceparent`。

---

## 1. 认证与授权约定（承接 018）

| 端点 | 所需身份与权限 | 未认证 | 越权 | 资源不存在 |
| --- | --- | --- | --- | --- |
| `GET /api/v1/hooks` | 已认证 `ADMIN`（`Principal.isAdmin()`） | `401` | `403` | — |
| `POST /api/v1/hooks` | 已认证 `ADMIN` | `401` | `403` | — |
| `GET /api/v1/hooks/{hookId}` | 已认证 `ADMIN` | `401` | `403` | `404` |
| `PUT /api/v1/hooks/{hookId}` | 已认证 `ADMIN` | `401` | `403` | `404` |
| `DELETE /api/v1/hooks/{hookId}` | 已认证 `ADMIN` | `401` | `403` | `404` |
| `GET /api/v1/runs/{runId}/hooks` | 已认证主体且满足 018 `AccessAuthorizer.requireRunAccess(principal, run, RunAction.READ)`（归属者或 `ADMIN`） | `401` | `403` | `404` |

- 可信凭证解析完全复用 018 `AuthenticationResolver`（Bearer Token / 签名网关头 / mTLS）；原始未签名请求头、请求体 `userId` 或回环 IP **绝不**授信。
- `401`（`UnauthenticatedException`）与 `403`（`ForbiddenException`）由 018 扩展后的 `GlobalExceptionHandler` 统一翻译为 5 字段 `ApiResponse`：
  ```json
  {
    "code": 403,
    "message": "Access denied",
    "data": null,
    "timestamp": "2026-12-03T10:15:30.123Z",
    "traceId": "4bf92f3577b34da6a3ce929d0e0e4736"
  }
  ```

---

## 2. Hook 规则管理端点（`/api/v1/hooks`）

### 2.1 查询规则列表 — `GET /api/v1/hooks`

- **可选查询参数**：
  - `hookPoint`：`PRE_TOOL` \| `POST_TOOL` \| `RUN_END`（非法值 `400`）
  - `enabled`：`true` \| `false`
  - `profileName`：按适用范围过滤（返回匹配该 Profile 的规则，含 `scope.profileNames=[]` 通配规则）
  - `toolName`：按适用范围过滤（仅对 `PRE_TOOL`/`POST_TOOL` 生效）
- **排序**：恒按 `(priority ASC, createdAt ASC, id ASC)`。
- **成功响应（`200 OK`）**：
  ```json
  {
    "code": 0,
    "message": "ok",
    "data": [
      {
        "id": "hk_01je9x8m2k7p",
        "name": "block-prod-notify",
        "description": "禁止向 prod-all 渠道直接发送消息",
        "hookPoint": "PRE_TOOL",
        "priority": 10,
        "enabled": true,
        "scope": {
          "profileNames": ["daily-report"],
          "toolNames": ["notify"]
        },
        "allowedInputFields": ["channel"],
        "actionType": "RULE_VALIDATE",
        "actionConfig": {
          "fieldDenylist": {
            "channel": ["prod-all"]
          },
          "denyMessage": "禁止向生产全员渠道发送通知"
        },
        "allowExternalSideEffect": false,
        "timeoutMs": 1500,
        "createdBy": "admin-1",
        "updatedBy": "admin-1",
        "createdAt": "2026-12-03T09:00:00Z",
        "updatedAt": "2026-12-03T09:00:00Z"
      }
    ],
    "timestamp": "2026-12-03T10:15:30.123Z",
    "traceId": "4bf92f3577b34da6a3ce929d0e0e4736"
  }
  ```

### 2.2 创建规则 — `POST /api/v1/hooks`

- **请求体（`application/json`）**：
  ```json
  {
    "name": "post-run-ops-alert",
    "description": "运行失败时向运维渠道发送净化告警摘要",
    "hookPoint": "RUN_END",
    "priority": 50,
    "enabled": true,
    "scope": {
      "profileNames": ["daily-report"],
      "toolNames": []
    },
    "allowedInputFields": [],
    "actionType": "NOTIFY_CHANNEL",
    "actionConfig": {
      "channelName": "ops-alerts",
      "onlyOnFailure": true,
      "titlePrefix": "[SableOS]"
    },
    "allowExternalSideEffect": true,
    "timeoutMs": 3000
  }
  ```
- **校验规则（失败返回 `400`，同名冲突返回 `409`）**：
  1. `name`：`^[A-Za-z0-9._-]{1,128}$` 且全局唯一（重复返回 `409 Conflict`）。
  2. `hookPoint` 与 `actionType` 组合合法性：
     - `RULE_VALIDATE` 仅允许 `PRE_TOOL`；
     - `NOTIFY_CHANNEL` 仅允许 `POST_TOOL` / `RUN_END`；
     - `AUDIT_LOG` 允许全部三节点。
  3. `scope.toolNames`：当 `hookPoint == RUN_END` 时必须为空数组。
  4. `allowedInputFields`：禁止包含 `_`/`__` 前缀或敏感关键字（`secret`/`token`/`password`/`passwd`/`pwd`/`apikey`/`api_key`/`authorization`/`auth`/`cookie`/`credential`/`private_key`/`access_key`/`bearer`）。
  5. `allowExternalSideEffect`：当 `actionType == NOTIFY_CHANNEL` 时必须显式为 `true`；否则返回 `400`（"外发型通知 Hook 必须显式确认 allowExternalSideEffect=true"）。
  6. `timeoutMs`：省略时取节点默认值（`PRE_TOOL` = `sableos.hooks.default-pre-tool-timeout-ms`，后置 = `sableos.hooks.default-post-hook-timeout-ms`）；提供时须满足 `100 <= timeoutMs <= maxCap(hookPoint)`。
  7. `priority`：省略默认 `100`；须在 `[0, 10000]` 范围内。
  8. 启用规则数上限：若 `enabled=true` 且该 `hookPoint` 已启用规则数达到 `sableos.hooks.max-rules-per-point`，返回 `400`。
  9. `actionConfig`：按 `data-model.md §2.2` 校验（含正则语法预编译与长度/条目数检查，及 `RULE_VALIDATE` 引用字段必在 `allowedInputFields` 内）。
- **生效语义**：写库提交成功后立即调用 `LifecycleHookEngine.reloadRules()`，无需重启即可生效。
- **成功响应（`200 OK`）**：`ApiResponse<HookRuleResponse>`。

### 2.3 获取单条规则 — `GET /api/v1/hooks/{hookId}`

- **成功响应（`200 OK`）**：`ApiResponse<HookRuleResponse>`；不存在返回 `404`。

### 2.4 更新规则 — `PUT /api/v1/hooks/{hookId}`

- **请求体**：与 `POST /api/v1/hooks` 同形（全量覆盖可编辑字段；`id`、`createdBy`、`createdAt` 保持不变，`updatedBy` 取当前 `Principal.id()`）。
- **校验与错误**：同 `POST`（规则不存在 `404`；改名与其他规则重名 `409`；参数非法 `400`）。写库后立即触发 `reloadRules()`。
- **成功响应（`200 OK`）**：`ApiResponse<HookRuleResponse>`。

### 2.5 删除规则 — `DELETE /api/v1/hooks/{hookId}`

- **语义**：删除 `hook_rules` 中对应配置并立即触发 `reloadRules()`；**保留** `hook_executions` 中既有历史审计记录。
- **成功响应（`200 OK`）**：`ApiResponse<Void>`（`data: null`）；不存在返回 `404`。

---

## 3. 运行 Hook 审计查询端点

### 3.1 查询某次运行的 Hook 执行记录 — `GET /api/v1/runs/{runId}/hooks`

- **认证与权限**：必需已认证主体（`401`）；校验 `runId` 存在（`404`）且满足 018 `AccessAuthorizer.requireRunAccess(principal, run, RunAction.READ)`（`403`）。
- **可选查询参数**：
  - `hookPoint`：`PRE_TOOL` \| `POST_TOOL` \| `RUN_END`
  - `toolCallId`：精准按工具调用标识过滤（与 `tool_invocations.tool_call_id` 对应）
  - `status`：`HookExecutionStatus` 枚举值
- **排序**：恒按 `(createdAt ASC, id ASC)`。
- **成功响应（`200 OK`）**：
  ```json
  {
    "code": 0,
    "message": "ok",
    "data": [
      {
        "id": 101,
        "hookId": "hk_01je9x8m2k7p",
        "hookName": "block-prod-notify",
        "hookPoint": "PRE_TOOL",
        "actionType": "RULE_VALIDATE",
        "eventId": "pre_tool:run_01j:call_1",
        "runId": "run_01j",
        "sessionId": "web:user-a:daily-report",
        "toolCallId": "call_1",
        "toolName": "notify",
        "profileName": "daily-report",
        "runMode": "NORMAL",
        "executionOrder": 1,
        "decision": "ALLOW",
        "status": "SUCCEEDED",
        "executionMode": "REAL",
        "reason": "校验通过",
        "inputSummary": {
          "argumentKeys": ["channel"],
          "projectedArguments": {
            "channel": "ops-staging"
          },
          "inputRedacted": false
        },
        "durationMs": 2,
        "traceId": "4bf92f3577b34da6a3ce929d0e0e4736",
        "createdAt": "2026-12-03T10:15:30.200Z",
        "finishedAt": "2026-12-03T10:15:30.202Z"
      },
      {
        "id": 102,
        "hookId": "hk_01je9x9q3m8z",
        "hookName": "slow-post-observer",
        "hookPoint": "POST_TOOL",
        "actionType": "NOTIFY_CHANNEL",
        "eventId": "evt_4",
        "runId": "run_01j",
        "sessionId": "web:user-a:daily-report",
        "toolCallId": "call_1",
        "toolName": "notify",
        "profileName": "daily-report",
        "runMode": "NORMAL",
        "executionOrder": 1,
        "decision": null,
        "status": "TIMEOUT",
        "executionMode": "REAL",
        "reason": "Hook 执行超时（上限 3000ms）",
        "inputSummary": {
          "toolSuccess": true,
          "resultSummary": "已推送"
        },
        "durationMs": 3005,
        "traceId": "4bf92f3577b34da6a3ce929d0e0e4736",
        "createdAt": "2026-12-03T10:15:30.525Z",
        "finishedAt": "2026-12-03T10:15:33.530Z"
      }
    ],
    "timestamp": "2026-12-03T10:15:35.000Z",
    "traceId": "4bf92f3577b34da6a3ce929d0e0e4736"
  }
  ```

---

## 4. 配置项与默认上限（`sableos.hooks.*`）

在 `sableos-boot/src/main/resources/application.yaml` 中新增配置段（由 `HookBootProperties` 绑定）：

| 配置键 | 类型 | 默认值 | 允许范围 / 说明 |
| --- | --- | --- | --- |
| `sableos.hooks.enabled` | `boolean` | `true` | 全局开关；`false` 时跳过全部 Hook 评估与分发（仅保留管理查询） |
| `sableos.hooks.default-pre-tool-timeout-ms` | `int` | `2000` | `PRE_TOOL` 规则缺省超时（毫秒） |
| `sableos.hooks.max-pre-tool-timeout-ms` | `int` | `10000` | `PRE_TOOL` 单条规则硬超时封顶（毫秒），范围 `[200, 30000]` |
| `sableos.hooks.default-post-hook-timeout-ms` | `int` | `3000` | `POST_TOOL` / `RUN_END` 规则缺省超时（毫秒） |
| `sableos.hooks.max-post-hook-timeout-ms` | `int` | `15000` | `POST_TOOL` / `RUN_END` 单条规则硬超时封顶（毫秒），范围 `[200, 60000]` |
| `sableos.hooks.max-concurrent-post-hooks` | `int` | `8` | 后置虚拟线程执行器有界 `Semaphore` 配额，范围 `[1, 64]` |
| `sableos.hooks.dispatch-acquire-timeout-ms` | `int` | `500` | 后置 Hook 获取并发配额的最长等待时间（超时记 `FAILED` 不阻塞业务） |
| `sableos.hooks.max-rules-per-point` | `int` | `32` | 每个 `HookPoint` 允许同时启用的规则数量上限，范围 `[1, 128]` |
| `sableos.hooks.max-input-preview-chars` | `int` | `240` | `HookContext` 摘要预览截断上限（字符） |
| `sableos.hooks.max-regex-input-chars` | `int` | `2048` | `RULE_VALIDATE` 正则匹配单字段输入最大字符数（防 ReDoS） |
| `sableos.hooks.preflight-outbound-mode` | `enum` | `SIMULATE` | `RunMode.PREFLIGHT` 模式下 `NOTIFY_CHANNEL` 的行为：`SIMULATE` \| `SKIP`（绝不真实外发） |
