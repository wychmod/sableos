# REST 与管理台契约 — Agent 配置和依赖诊断

## 1. 授权读取

| 项 | 契约 |
| --- | --- |
| 方法与路径 | `GET /api/v1/agents/{name}/diagnostics`，无请求体。 |
| 可信身份 | [018 可信入口](../../018-live-run-events/contracts/rest-sse-api.md)，从 `PrincipalContext` 取得主体并委托 [核心授权](diagnostics-core.md#12-对象授权)。 |
| 200 | `ApiResponse<AgentDiagnosticsReport>`，缺失或失联的子依赖按报告状态表示。 |
| 400 | Agent 名格式无效。 |
| 401 | 缺失或无效认证。 |
| 403 | 已认证但欠缺目标的管理权。无论目标存在与否，响应使用同一固定文案。 |
| 404 | 对目标的授权已通过，注册表中无对应 Agent。 |
| 409 | 读取期间 Profile 反复换代，手动重试可重新观测。 |
| 500 | 无法构造报告，返回通用内部错误。 |
| 缓存与跟踪 | 各结果均携带 `Cache-Control: no-store`，使用现有 `TraceFilter` 和五字段信封。 |

普通 JSON 结果固定携带 `code`、`message`、`data`、`timestamp`、`traceId`。错误的 `data=null`，成功的 `code=0` 和 `message="ok"`。下例展示一项可用 stdio 依赖与一项断开的 Skill。

```json
{
  "code": 0,
  "message": "ok",
  "data": {
    "agentName": "daily-report",
    "observedAt": "2026-12-03T01:00:00Z",
    "profile": {
      "name": "daily-report",
      "source": "workspace:agents/daily-report/AGENT.md",
      "definitionState": "MATCHES_REGISTERED",
      "bodySource": "workspace:agents/daily-report/AGENT.md#body",
      "bodyAvailable": true,
      "maxIterations": 10,
      "maxHistoryTurns": 20
    },
    "provider": {
      "name": "fixture",
      "model": "report-model",
      "type": "mock",
      "configState": "EFFECTIVE",
      "credentialStatus": "NOT_REQUIRED",
      "dependencyStatus": "UNCHECKED",
      "capabilitySource": "CONSERVATIVE_FALLBACK"
    },
    "tools": [{"name":"list_metrics","state":"EAGER","ownerServer":"metrics"}],
    "skills": [
      {
        "name":"report-format",
        "source":"workspace:agents/daily-report/skills/report-format",
        "state":"MISSING",
        "issueCode":"BROKEN_LINK",
        "summary":"绑定目标缺失"
      }
    ],
    "mcpServers": [
      {
        "name":"metrics",
        "transport":"STDIO",
        "source":"YAML_FILE",
        "status":"AVAILABLE",
        "credentialStatus":"NOT_REQUIRED",
        "loadedToolCount":2,
        "lastCheckedAt":"2026-12-03T00:59:01Z",
        "configVersion":1,
        "stale":false,
        "issueCode":null,
        "summary":null
      }
    ]
  },
  "timestamp": "2026-12-03T01:00:00Z",
  "traceId": "4bf92f3577b34da6a3ce929d0e0e4736"
}
```

## 2. 管理台与终端行为

- Agent 详情页链接到独立视图 `/admin/agents/:name/diagnostics`。直接打开诊断视图时仅使用诊断报告作为 Agent 数据来源，使用 018 可信网关或 mTLS 支持的部署会话。
- 视图展示观察时间、生效配置、标有已声明和不可用的工具、绑定故障及依赖状态。MCP 状态和时间同时可见，旧观测附 `stale` 标记。输出使用 Vue 文本转义。
- 重新读取报告时只调用本契约 GET。挂载或在诊断路由上刷新管理台时，布局使用非探测路径，避免进入会主动探测 Provider 的 `/info`。切换目标、退出或遇到 401/403 时清除旧报告，较慢的旧请求结果不可覆盖当前目标。
- 终端通过已认证 HTTP 请求可获得相同 JSON。现有 `sableos status` 继续输出工作区概况。首版公开接口是被动查询 GET。
