# Web Contract — 试跑与报告

## 1. 入口与返回

| 方法及路径 | 成功状态 | 约束 |
| --- | --- | --- |
| `POST /api/v1/agents/{name}/preflights` | 202 | 校验 018 身份及 Agent 管理权限后，接收 `{"message":"请执行天气任务"}`，`message` 非空且不超过 32768 字符。返回 `runId`、`sessionId`、`mode=PREFLIGHT`、`status=ACCEPTED`、`configVersion`、`deadlineAt`。`Location` 指向该报告 |
| `GET /api/v1/agents/{name}/preflights/{runId}` | 200 | 同时校验 Agent 管理范围和试跑读权限，按 018 和 V18 查询部分或完成报告 |
| `GET /api/v1/runs/{runId}`、`GET /api/v1/runs/{runId}/audit`、`GET /api/v1/runs/{runId}/events`、`POST /api/v1/runs/{runId}/cancel` | 018 状态码与流契约 | 沿用 [018 REST/SSE](../../018-live-run-events/contracts/rest-sse-api.md)，本规格定义的试跑权限适用于这些入口 |

普通 JSON 使用 `ApiResponse` 的 `code`、`message`、`data`、`timestamp`、`traceId`，成功时 `code=0`，即使 `traceId` 缺失也保留字段。缺少可信身份为 401。身份已验证但未授权为 403。已获目标范围时，未找到 Agent、runId 与 Agent 不匹配或目标属于正式运行时为 404，错误返回统一安全摘要。非法入参或草稿、自定义接收器、任意会话字段返回 400。瞬时出站错误出现在报告里，无需用报告查询的 HTTP 状态代替运行状态。

## 2. 报告数据

```json
{
  "runId": "run_example",
  "sessionId": "preflight:operator:weather-daily:example",
  "traceId": "4bf92f3577b34da6a3ce929d0e0e4736",
  "profileName": "weather-daily",
  "mode": "PREFLIGHT",
  "config": {"source": "REGISTERED", "version": "cfg_example", "observedAt": "2026-12-03T02:00:00Z"},
  "status": "COMPLETED",
  "terminalReason": null,
  "partialOutputIncomplete": false,
  "previewText": "北京 4°C，建议穿保暖外套。",
  "previewTruncated": false,
  "sources": [{"toolCallId": "read_1", "source": "测试天气源", "status": "READ"}],
  "plannedChannels": [{"toolCallId": "notify_1", "channel": "lesson31-weather", "type": "webhook"}],
  "testDelivery": {"status": "DELIVERED", "toolCallId": "notify_1", "targetAlias": "weather-test", "reason": null},
  "toolSteps": [{"toolCallId": "notify_1", "toolName": "notify", "executionMode": "REAL", "success": true, "summary": "测试接收器已确认"}],
  "hookSteps": [],
  "stepsTruncated": false,
  "updatedAt": "2026-12-03T02:00:02Z"
}
```

- 报告 `data` 含 `traceId` 用于运行检索，与信封当前请求 traceId 区别。没有正文、计划目标时允许缺省值，数组返回空数组。
- `sources` 表示实际尝试的准入来源以及 `READ`、`FAILED` 状态，来源名称由配置标签或安全摘要提供。只有实际取得数据的来源状态为 `READ`。报告注明部分输出。工具步骤和 Hook 步骤分别按审计事实渲染，按 runId 查询。
- 报告正文优先展示试跑拟发送的脱敏通知内容。按 UTF-8 至多 32 KiB，按字符边界截断并设 `previewTruncated`。每类步骤最多回传按时间排序的前 100 条，超出时明确标记并链接该次运行审计。报告与日志禁止输出生产/测试目标真实地址、凭据及未经处理的上游错误。

## 3. 部署配置与页面

| 配置 | 默认及含义 |
| --- | --- |
| `sableos.preflight.read-allowlist` | 空。按受信任的工具实现和资源范围授权，首版支持按 Agent 配置显式 `http_get` 目标，仍走沙箱 |
| `sableos.preflight.test-delivery-enabled` | `false`。开启仅允许显式映射的隔离目标发送 |
| `sableos.preflight.test-targets` | 空。管理员配置 `profileName`、正式逻辑渠道、测试别名及受管测试地址，凭据由现有部署密钥来源提供 |

管理台 Agent 详情提供「试跑」动作及明确的「试跑结果」状态。提交后用 202 返回的 runId 查询状态，可选择取消。终态保留结果、来源、计划渠道、测试投递、工具与 Hook 记录，并可进入按 runId 过滤的审计。原来的手动运行按钮和既有定时任务使用正式路径。
