# Contract: `sableos run` 机器可读输出 Schema（`text` / `json` / `jsonl`）

> 本文精确定义 `--output text`、`--output json` 与 `--output jsonl` 三种模式在 `stdout` 上的输出格式、三态 `Usage`（缺失 vs 显式零）序列化约定、唯一终态约束与脱敏错误格式。所有 JSON 输出使用 UTF-8 编码、**禁用 `@JsonInclude(Include.NON_NULL)`**，保证键集合稳定可预测。

---

## 1. `--output text`（默认模式）

- **退出码 `0`（`COMPLETED`）**：`stdout` 仅输出最终答复纯文本（UTF-8），末尾保证单个换行（若正文末尾已有换行不重复追加）；绝不包含横幅、日志、`> ` 提示符或额外元数据。
- **退出码 `1` / `2` / `124` / `130`**：`stdout` 保持完全为空（0 字节），可读错误摘要与（若有）`runId` / `traceId` 仅写入 `stderr`，确保脚本 `REPLY=$(sableos run ...)` 不会把报错误作 Agent 回复。

---

## 2. `--output json`（单对象最终结果视图）

`stdout` 输出**恰好一个** JSON 对象（后跟单个换行），固定包含 12 个顶层字段。

### 2.1 JSON Schema（Draft 2020-12 规范描述）

```json
{
  "$schema": "https://json-schema.org/draft/2020-12/schema",
  "title": "SingleRunOutput",
  "type": "object",
  "additionalProperties": false,
  "required": [
    "status",
    "exitCode",
    "agent",
    "runId",
    "sessionId",
    "traceId",
    "reply",
    "error",
    "usage",
    "durationMs",
    "partialOutputIncomplete",
    "finishedAt"
  ],
  "properties": {
    "status": {
      "type": "string",
      "enum": ["COMPLETED", "FAILED", "TIMED_OUT", "CANCELLED", "REJECTED"]
    },
    "exitCode": {
      "type": "integer",
      "enum": [0, 1, 2, 124, 130]
    },
    "agent": { "type": ["string", "null"] },
    "runId": { "type": ["string", "null"] },
    "sessionId": { "type": ["string", "null"] },
    "traceId": { "type": ["string", "null"] },
    "reply": { "type": ["string", "null"] },
    "error": {
      "type": ["object", "null"],
      "additionalProperties": false,
      "required": ["code", "message"],
      "properties": {
        "code": { "type": "string" },
        "message": { "type": "string" }
      }
    },
    "usage": {
      "type": ["object", "null"],
      "additionalProperties": false,
      "required": [
        "promptTokens",
        "completionTokens",
        "totalTokens",
        "cacheReadTokens",
        "cacheWriteTokens",
        "llmCallCount",
        "missingFields"
      ],
      "properties": {
        "promptTokens": { "type": ["integer", "null"], "minimum": 0 },
        "completionTokens": { "type": ["integer", "null"], "minimum": 0 },
        "totalTokens": { "type": ["integer", "null"], "minimum": 0 },
        "cacheReadTokens": { "type": ["integer", "null"], "minimum": 0 },
        "cacheWriteTokens": { "type": ["integer", "null"], "minimum": 0 },
        "llmCallCount": { "type": "integer", "minimum": 0 },
        "missingFields": {
          "type": "array",
          "items": {
            "type": "string",
            "enum": [
              "promptTokens",
              "completionTokens",
              "totalTokens",
              "cacheReadTokens",
              "cacheWriteTokens"
            ]
          }
        }
      }
    },
    "durationMs": { "type": "integer", "minimum": 0 },
    "partialOutputIncomplete": { "type": "boolean" },
    "finishedAt": { "type": "string", "format": "date-time" }
  }
}
```

### 2.2 典型样例

#### 样例 A：成功完成且含「显式 `0` vs 缺失 `null`」用量（TC-033-01 / TC-033-02）

上游报告 `promptTokens=120`、`completionTokens` 缺失（未返回）、`totalTokens=120`、`cacheReadTokens=0`（显式零）、`cacheWriteTokens` 缺失：

```json
{
  "status": "COMPLETED",
  "exitCode": 0,
  "agent": "ops-reporter",
  "runId": "run_01j9x4k8m2p7q3r5s6t8v0w1y2",
  "sessionId": "cli-run:ci-runner:ops-reporter:a1b2c3d4",
  "traceId": "4bf92f3577b34da6a3ce929d0e0e4736",
  "reply": "今日检查完成：全部 3 项指标正常。",
  "error": null,
  "usage": {
    "promptTokens": 120,
    "completionTokens": null,
    "totalTokens": 120,
    "cacheReadTokens": 0,
    "cacheWriteTokens": null,
    "llmCallCount": 1,
    "missingFields": ["completionTokens", "cacheWriteTokens"]
  },
  "durationMs": 428,
  "partialOutputIncomplete": false,
  "finishedAt": "2026-12-03T10:15:31.005Z"
}
```

> **判别约定**：
> - `cacheReadTokens: 0` 且不在 `missingFields` 中 → 上游明确返回 `0`；
> - `completionTokens: null` 且在 `missingFields` 中 → 上游省略该项（不可用），**严禁被静默改写为 `0`**。

#### 样例 B：前置校验失败（未知 Agent，退出码 `2`，零 `runId`）

```json
{
  "status": "REJECTED",
  "exitCode": 2,
  "agent": "nonexistent-agent",
  "runId": null,
  "sessionId": null,
  "traceId": null,
  "reply": null,
  "error": {
    "code": "AGENT_NOT_FOUND",
    "message": "Agent not found: nonexistent-agent"
  },
  "usage": null,
  "durationMs": 0,
  "partialOutputIncomplete": false,
  "finishedAt": "2026-12-03T10:16:00.012Z"
}
```

#### 样例 C：无人值守拒绝 `ask_user` / 审批（退出码 `1`，保留实际 `runId`）

```json
{
  "status": "FAILED",
  "exitCode": 1,
  "agent": "interactive-agent",
  "runId": "run_01j9x5a1b2c3d4e5f6g7h8j9k0",
  "sessionId": "cli-run:ci-runner:interactive-agent:e5f6g7h8",
  "traceId": "9a1c2b3d4e5f60718293a4b5c6d7e8f9",
  "reply": null,
  "error": {
    "code": "UNATTENDED_INTERACTION_UNSUPPORTED",
    "message": "当前渠道不支持向用户提问或人工审批（无人值守模式）"
  },
  "usage": {
    "promptTokens": 85,
    "completionTokens": 24,
    "totalTokens": 109,
    "cacheReadTokens": null,
    "cacheWriteTokens": null,
    "llmCallCount": 1,
    "missingFields": ["cacheReadTokens", "cacheWriteTokens"]
  },
  "durationMs": 310,
  "partialOutputIncomplete": false,
  "finishedAt": "2026-12-03T10:17:02.310Z"
}
```

#### 样例 D：超时或信号取消（退出码 `124` / `130`）

```json
{
  "status": "TIMED_OUT",
  "exitCode": 124,
  "agent": "slow-agent",
  "runId": "run_01j9x6z9y8x7w6v5u4t3s2r1q0",
  "sessionId": "cli-run:ci-runner:slow-agent:11223344",
  "traceId": "11223344556677889900aabbccddeeff",
  "reply": null,
  "error": {
    "code": "RUN_TIMED_OUT",
    "message": "Run exceeded timeout budget of 5s"
  },
  "usage": {
    "promptTokens": 60,
    "completionTokens": 15,
    "totalTokens": 75,
    "cacheReadTokens": null,
    "cacheWriteTokens": null,
    "llmCallCount": 1,
    "missingFields": ["cacheReadTokens", "cacheWriteTokens"]
  },
  "durationMs": 5004,
  "partialOutputIncomplete": true,
  "finishedAt": "2026-12-03T10:18:05.004Z"
}
```

---

## 3. `--output jsonl`（统一 018 `RunEvent` JSON Lines 流）

每条事件以**单行紧凑 JSON**（无内部未转义换行符，行尾 `\n`）写入 `stdout` 并立即 `flush()`。

### 3.1 行结构与不变量

1. **统一信封**：每行严格遵守 018 `RunEvent` 的 8 个顶层键：`eventId`, `runId`, `sessionId`, `traceId`, `seq`, `type`, `timestamp`, `payload`。
2. **统一标识与严格序号**：同一运行中所有行的 `runId`、`sessionId`、`traceId` 完全一致；`seq` 从 `1` 开始严格递增（`1, 2, 3, ...`）；`RUN_ACCEPTED` 恒为 `seq = 1`。
3. **唯一终态（Edge Case 3 / TC-033-02）**：每次已受理运行**有且仅有 1 行** `type = "RUN_TERMINAL"` 且必为最后一行；最终结果（`reply`, `usage`, `durationMs`, `exitCode`, `error`）只在该行中出现一次，绝不额外输出第二条摘要 JSON。
4. **前置校验拒绝（退出码 `2`）**：未创建 `runId`，`stdout` 输出 **0 行**，错误信息仅写 `stderr`。
5. **前向兼容**：若 032 触发模型故障恢复，中间可能出现 `type = "RECOVERY_STAGE"` 事件行，其 `seq` 正常递增，消费方按 018 规则可识别或静默跳过，最终仍收敛于唯一 `RUN_TERMINAL`。

### 3.2 `RUN_TERMINAL.payload` 契约（018 基础字段 + 033 终态摘要）

| 字段 | 来源 | 类型 | 说明 |
| --- | --- | --- | --- |
| `status` | 018 必填 | `string` | `COMPLETED` \| `FAILED` \| `TIMED_OUT` \| `CANCELLED` |
| `terminalReason` | 018 必填 | `string` | 终态原因码（如 `COMPLETED`、`UNATTENDED_INTERACTION_UNSUPPORTED`、`TIMED_OUT`、`USER_CANCELLED`） |
| `errorMessage` | 018 必填 | `string \| null` | 脱敏错误摘要（`COMPLETED` 为 `null`） |
| `partialOutputIncomplete` | 018 必填 | `boolean` | 非完成态且之前推送过 `TEXT_DELTA` 时为 `true` |
| `finishedAt` | 018 必填 | `string (ISO-8601)` | 终态时间（UTC） |
| `reply` | 033 附加 | `string \| null` | `COMPLETED` 时的最终答复文本，非完成态为 `null` |
| `usage` | 033 附加 | `SingleRunUsage` | 三态聚合用量对象（含 `missingFields`，显式 `null` vs `0`） |
| `durationMs` | 033 附加 | `integer` | 总耗时（毫秒） |
| `exitCode` | 033 附加 | `integer` | 对应退出码（`0` / `1` / `124` / `130`） |
| `error` | 033 附加 | `SingleRunError \| null` | 非完成态的 `{code, message}`，`COMPLETED` 为 `null` |

### 3.3 典型 JSONL 流样例（TC-033-02：两条增量 + 工具事件 + 缺失一项用量 + 唯一终态）

```jsonl
{"eventId":"evt_01","runId":"run_01j9x","sessionId":"cli-run:ci:demo:ab12","traceId":"4bf92f3577b34da6a3ce929d0e0e4736","seq":1,"type":"RUN_ACCEPTED","timestamp":"2026-12-03T10:20:00.000Z","payload":{"entryPoint":"cli_run","profileName":"demo","status":"ACCEPTED","deadlineAt":"2026-12-03T10:21:00.000Z","parentRunId":null}}
{"eventId":"evt_02","runId":"run_01j9x","sessionId":"cli-run:ci:demo:ab12","traceId":"4bf92f3577b34da6a3ce929d0e0e4736","seq":2,"type":"TOOL_STARTED","timestamp":"2026-12-03T10:20:00.050Z","payload":{"toolCallId":"call_1","toolName":"read_file","turn":1,"argumentKeys":["path"],"argumentPreview":"path=README.md","redacted":false}}
{"eventId":"evt_03","runId":"run_01j9x","sessionId":"cli-run:ci:demo:ab12","traceId":"4bf92f3577b34da6a3ce929d0e0e4736","seq":3,"type":"TOOL_FINISHED","timestamp":"2026-12-03T10:20:00.095Z","payload":{"toolCallId":"call_1","toolName":"read_file","turn":1,"success":true,"durationMs":45,"summary":"ok (128 chars)","truncated":false,"redacted":false}}
{"eventId":"evt_04","runId":"run_01j9x","sessionId":"cli-run:ci:demo:ab12","traceId":"4bf92f3577b34da6a3ce929d0e0e4736","seq":4,"type":"TEXT_DELTA","timestamp":"2026-12-03T10:20:00.140Z","payload":{"text":"第一段增量","turn":2,"streaming":true}}
{"eventId":"evt_05","runId":"run_01j9x","sessionId":"cli-run:ci:demo:ab12","traceId":"4bf92f3577b34da6a3ce929d0e0e4736","seq":5,"type":"TEXT_DELTA","timestamp":"2026-12-03T10:20:00.180Z","payload":{"text":"第二段增量","turn":2,"streaming":true}}
{"eventId":"evt_06","runId":"run_01j9x","sessionId":"cli-run:ci:demo:ab12","traceId":"4bf92f3577b34da6a3ce929d0e0e4736","seq":6,"type":"RUN_TERMINAL","timestamp":"2026-12-03T10:20:00.210Z","payload":{"status":"COMPLETED","terminalReason":"COMPLETED","errorMessage":null,"partialOutputIncomplete":false,"finishedAt":"2026-12-03T10:20:00.205Z","reply":"第一段增量第二段增量","usage":{"promptTokens":90,"completionTokens":null,"totalTokens":90,"cacheReadTokens":0,"cacheWriteTokens":null,"llmCallCount":2,"missingFields":["completionTokens","cacheWriteTokens"]},"durationMs":205,"exitCode":0,"error":null}}
```

---

## 4. 公开错误信息脱敏卫生规则

1. 所有写入 `SingleRunOutput.error.message`、`RUN_TERMINAL.payload.errorMessage`、`TOOL_STARTED` / `TOOL_FINISHED` 摘要与 `stderr` 报错行的文本，必须经过 018 `SensitiveDataSanitizer.sanitize(...)` 脱敏：
   - 配置的 Provider API Key、MCP 凭据、Authorization Bearer Token、常见密钥模式一律替换为 `[REDACTED]`；
   - 严禁将 Java 异常堆栈或内部 SQL 原文输出到 `SingleRunOutput.error.message`；
   - 写日志前额外经 `sanitizeForLog(...)` 做 `String.replaceAll("[\r\n]", "_")` CRLF 净化（满足 findsecbugs 校验）。
