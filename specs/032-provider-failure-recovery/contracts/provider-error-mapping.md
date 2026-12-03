# Contract: 跨协议故障分类、等待提示解析与输出截断安全规则

> 本文定义 `sableos-provider` 中 `SpringAiProviderErrorClassifier` 与 `ToolCallCompletenessValidator` 对 **OpenAI 兼容（`openai`）**、**DashScope（`dashscope`）** 与 **Mock（`mock`）** 三类已注册协议的确定性错误映射、等待提示解析以及流式截断安全红线。**未显式命中可恢复规则的一切情形一律归类为 `UNRECOVERABLE`**。

## 1. 异常与 HTTP / SDK 错误映射表

> **前置门禁豁免**：`ProviderNotFoundException`（路由未命中）、`ModelCapabilityViolationException`（020 前置能力拦截）与 `BudgetExceededException`（019 本地必需内容超窗）均发生在发起上游请求之前，上游调用数 = `0`、不落 `llm_calls`，直接上抛、**绝不进入故障恢复**。

### 1.1 OpenAI 兼容协议（`type = openai`）

解析顺序：沿异常因果链提取最内层 `RestClientResponseException`（或 WebClient 对应流式响应异常）的 HTTP 状态码、响应头与 JSON 错误体 `{ "error": { "code": "...", "type": "...", "message": "..." } }`。

| HTTP 状态码 | 错误体 `error.code` / `error.type` / 特征 | `FailureCategory` | `RecoveryReasonCode` | 是否允许恢复 |
| :---: | --- | --- | --- | :---: |
| `429` | `code == "insufficient_quota"` 或 `type == "insufficient_quota"` 或 `code == "billing_hard_limit_reached"` | `UNRECOVERABLE` | `QUOTA_OR_BILLING_EXHAUSTED` | **否**（欠费非瞬时限流） |
| `429` | 其他 `429`（含 `rate_limit_exceeded`、无错误体纯 `429`） | `RATE_LIMIT` | `RATE_LIMIT_RETRY_AFTER` / 缺失提示策略 | **是**（受等待与预算约束） |
| `400` | `code == "context_length_exceeded"` 或 `code == "string_above_max_length"`，或 `code` 为空但消息明确含 `"maximum context length"` / `"context_length_exceeded"` / `"too many tokens"` | `CONTEXT_TOO_LONG` | `CONTEXT_TOO_LONG_COMPRESSING` | **是**（走 019 有界压缩） |
| `413` | 任意（请求体过大 / Payload Too Large） | `CONTEXT_TOO_LONG` | `CONTEXT_TOO_LONG_COMPRESSING` | **是**（走 019 有界压缩） |
| `400` / `422` | 工具 Schema 非法、参数缺失、模型参数不支持、JSON 格式错等其他 `400`/`422` | `UNRECOVERABLE` | `INVALID_REQUEST_OR_SCHEMA` | **否** |
| `401` / `403` | 任意（`invalid_api_key`、权限不足、组织禁用等） | `UNRECOVERABLE` | `AUTH_OR_PERMISSION_ERROR` | **否** |
| `404` | 模型不存在 / 端点路径错误 | `UNRECOVERABLE` | `INVALID_REQUEST_OR_SCHEMA` | **否** |
| `408` / `500` / `502` / `503` / `504` | 服务端错误或超时（请求状态不可确认） | `UNRECOVERABLE` | `UPSTREAM_SERVER_OR_AMBIGUOUS_ERROR` | **否** |
| *(无 HTTP 响应)* | `ConnectException` / `SocketTimeoutException` / `HttpTimeoutException` / 流式半途 `IOException` | `UNRECOVERABLE` | `UPSTREAM_SERVER_OR_AMBIGUOUS_ERROR` | **否** |
| *(其他)* | 任何未知或含糊异常 | `UNRECOVERABLE` | `UNKNOWN_ERROR` | **否** |

### 1.2 DashScope 协议（`type = dashscope`）

解析顺序：优先读取 DashScope SDK 响应状态码与错误体 `{ "code": "...", "message": "..." }`（或底层 `RestClientResponseException` HTTP 状态码与 JSON 错误体）。

| HTTP 状态码 / SDK 异常 | DashScope 错误 `code` / 特征 | `FailureCategory` | `RecoveryReasonCode` | 是否允许恢复 |
| :---: | --- | --- | --- | :---: |
| `429` 或任意状态 | `code` 精确为 `"Throttling"`、`"Throttling.RateQuota"`、`"Throttling.AllocationQuota"` 或 `"LimitRequests"` | `RATE_LIMIT` | `RATE_LIMIT_RETRY_AFTER` / 缺失提示策略 | **是** |
| `400` / `403` / `429` | `code` 为 `"Arrearage"` / `"QuotaExhausted"` / `"FreeTierOnly"` | `UNRECOVERABLE` | `QUOTA_OR_BILLING_EXHAUSTED` | **否** |
| `400` / `413` | `code` 为 `"InvalidParameter"`（或 `"RangeError"`）**且**消息明确匹配输入长度/token 超限信号（`"Range of input length"` / `"input length"` / `"exceeds the maximum"` / `"token"` 超限） | `CONTEXT_TOO_LONG` | `CONTEXT_TOO_LONG_COMPRESSING` | **是** |
| `400` | 其他 `InvalidParameter`（如温度、工具 Schema、角色顺序错误等） | `UNRECOVERABLE` | `INVALID_REQUEST_OR_SCHEMA` | **否** |
| `401` / `403` | `InvalidApiKey` / `AccessDenied` / `NoApiKeyException` | `UNRECOVERABLE` | `AUTH_OR_PERMISSION_ERROR` | **否** |
| `404` | `ModelNotFound` / `InvalidURL` | `UNRECOVERABLE` | `INVALID_REQUEST_OR_SCHEMA` | **否** |
| `500` / `502` / `503` / `504` | `InternalError` / `ServiceUnavailable` / 状态不可确认 | `UNRECOVERABLE` | `UPSTREAM_SERVER_OR_AMBIGUOUS_ERROR` | **否** |
| *(其他 / 网络异常)* | 任意网络中断、超时、未知错误码 | `UNRECOVERABLE` | `UNKNOWN_ERROR` / `UPSTREAM_SERVER_OR_AMBIGUOUS_ERROR` | **否** |

### 1.3 Mock 协议（`type = mock`）与测试受控异常

为了在无外网 Key 的单测与集成测试中获得与真实协议完全等价的分类路径：
- 若 `MockChatModel` 或测试替身抛出标准 `RestClientResponseException`（携带真实 HTTP 状态码、`Retry-After` 头与 JSON 错误体）→ 直接走 OpenAI 兼容同款分类规则；
- 若抛出已携带 `ClassifiedProviderFailure` 的 `ProviderFailureException` → 分类器直接原样透传（保留全部结构化字段）；
- 其他未识别异常 → 严格归类为 `FailureCategory.UNRECOVERABLE`（`UNKNOWN_ERROR`）。

## 2. `FinishReason` 与响应完整性映射表

响应返回后（同步 `chat` 或流式 `chatStream` 聚合完成），`SpringAiProviderServiceImpl` 依次执行 `ToolCallCompletenessValidator` 与 `ProviderErrorClassifier.classifyResponse(...)`：

| `FinishReason` | `toolCalls` / 流式工具分片状态 | `content` 状态 | 分类结果 | `safeToContinue` | 处理动作 |
| --- | --- | --- | --- | :---: | --- |
| `STOP` | 空 | 任意 | `null`（正常） | — | 正常返回，进入 ReAct 收尾 |
| `TOOL_CALLS` | 非空，且**全部**通过严格 JSON 对象校验 | 任意 | `null`（正常） | — | 正常返回，交由 `ToolExecutor` 执行 |
| `TOOL_CALLS` / `STOP` / `UNKNOWN` | 存在任意 `ToolCallRequest` 名称空白或 `argumentsJson` 非完整合法 JSON 对象 | 任意 | `OUTPUT_TRUNCATED`（`INCOMPLETE_TOOL_CALL`） | **`false`** | 落失败审计，拒绝执行残缺工具，中止步骤 |
| `LENGTH` | **空**且流中**零**工具调用分片 | 非空白正文 `P` | `OUTPUT_TRUNCATED`（`PURE_TEXT_TRUNCATED`） | **`true`** | 允许至多 1 次纯文本安全续写（带增量去重） |
| `LENGTH` | **空**且流中**零**工具调用分片 | `null` 或纯空白 | `OUTPUT_TRUNCATED`（`EMPTY_TEXT_TRUNCATED`） | **`false`** | 无有效正文可续写，中止步骤 |
| `LENGTH` | **非空**，或流式期间观测到任意 `tool_calls` 分片 | 任意 | `OUTPUT_TRUNCATED`（`INCOMPLETE_TOOL_CALL`） | **`false`** | **绝对禁止续写与执行**（残缺工具执行数 = `0`），中止步骤 |
| `CONTENT_FILTER` | 任意 | 任意 | `UNRECOVERABLE`（`UPSTREAM_SERVER_OR_AMBIGUOUS_ERROR`） | **`false`** | 立即结束，0 追加调用 |
| `ERROR` | 任意 | 任意 | `UNRECOVERABLE`（`UPSTREAM_SERVER_OR_AMBIGUOUS_ERROR`） | **`false`** | 立即结束，0 追加调用 |
| `UNKNOWN` | 空 | 正常文本 | `null`（兼容无 finish_reason 的旧/简化端点） | — | 按既有 020 行为正常返回 |

## 3. `Retry-After` 与等待提示解析和安全上限规则

### 3.1 解析优先级与语法

1. **`Retry-After` HTTP 响应头**（不区分大小写，忽略首尾空白，单值最大长度限制 64 字符防异常头攻击）：
   - **数值秒格式**：匹配 `^\d+(?:\.\d{1,3})?$`，向上取整到毫秒（如 `"2"` → `2000ms`，`"1.5"` → `1500ms`）；上限钳位校验防止 `long` 溢出（例如 `> 86400` 秒视为超过 `maxWait`，直接触发 `WAIT_EXCEEDS_MAX_CAP` 拒绝）。
   - **RFC 1123 HTTP-Date 格式**：`DateTimeFormatter.RFC_1123_DATE_TIME.parse(raw)` 计算 `Duration.between(clock.instant(), targetInstant)`；若目标时刻已过去（`< 0`），钳位为 `Duration.ZERO`。
2. **`x-ratelimit-reset-requests` / `x-ratelimit-reset-tokens` 响应头**（仅当 `Retry-After` 缺失或不可解析时）：
   - 严格定界解析（最大长度 32 字符）：支持 `500ms`、`2s`、`1m2s`、`2.5s` 等 Go/OpenAI 风格时长；同时存在两者时取较大值。
3. **畸形或缺失处理**：
   - 格式非法、负数、NaN/Infinity 或全部缺失 → 记 `retryAfterPresent = false, retryAfter = null`，交由 `RecoveryPolicy.rateLimit().missingHintStrategy()` 决定走 `BOUNDED_WAIT`（`defaultWait`）还是 `FAIL_FAST`。

### 3.2 等待前置安全门禁（零浪费校验）

在调用 `RecoverySleeper.await(...)` 之前，按以下顺序强制评估：

1. 若 `cancellationToken.isCancelled()` → 立即拒绝（`CANCELLED_BEFORE_RECOVERY`，0 等待、0 追加调用）；
2. 计算 `remainingBudget = Duration.between(clock.instant(), deadlineAt)`；若 `remainingBudget <= 0` → 立即拒绝（`DEADLINE_EXCEEDED`，0 等待、0 追加调用）；
3. 若 `plannedWait > policy.rateLimit().maxWait()` → 立即拒绝（`WAIT_EXCEEDS_MAX_CAP`，0 等待、0 追加调用）；
4. 若 `remainingBudget.minus(plannedWait) < policy.minRemainingBudget()` → 立即拒绝（`WAIT_EXCEEDS_BUDGET`，0 等待、0 追加调用）；
5. 通过全部门禁后，发 `RECOVERY_STAGE(stage=WAITING, waitMs=plannedWait)` → 调用 `sleeper.await(plannedWait, deadlineAt, cancellationToken)` → 返回后**再次**检查 `cancellationToken.isCancelled()` 与 `clock.instant() < deadlineAt`，任一不满足则发 `RECOVERY_STAGE(stage=ABORTED)` 并终止（**0 追加调用**）。

## 4. 流式部分输出与残缺工具调用安全红线

1. **工具参数严格 JSON 对象校验（`ToolCallCompletenessValidator`）**：
   - 使用独立 `ObjectMapper`（禁用尾随垃圾容忍 `DeserializationFeature.FAIL_ON_TRAILING_TOKENS`）解析每条 `ToolCallRequest.argumentsJson()`；
   - 必须满足：`toolCall.name()` 非空白，且解析结果 `node != null && node.isObject()`；
   - 例外处理：部分 OpenAI 兼容模型对无参工具返回空串 `""` 时，仅当 `finishReason == TOOL_CALLS`（非 `LENGTH`）且流完整结束时可归一为 `"{}"`；一旦 `finishReason == LENGTH`，**空串、非闭合 JSON、非对象 JSON 或任何工具调用一律判定残缺并拒绝执行**。
2. **流式文本零重复与未完成终态**：
   - 第 1 次尝试流式推送过前缀 `P` 后遇 `FinishReason.LENGTH`：
     - 若可安全续写：第 2 次尝试的流经 `ContinuationDeltaDeduplicator(P, maxOverlapChars, minOverlapChars, downstream)` 过滤，仅向下游推送净新增 `TEXT_DELTA`，确保客户端拼接的最终文本严格等于 `P + C_net`、无顺序错乱且无重复片段；
     - 若不可安全续写（如禁用恢复、预算不足、再次截断、续写失败、等待/续写期取消或检测到残缺工具调用）：因为 `RunContext.hasEmittedText() == true`，018 `RunCoordinator` 在落唯一 `RUN_TERMINAL` 时必置 `partialOutputIncomplete = true`，明确告知消费方已流式展示的内容不完整。
3. **敏感信息脱敏**：
   - 上游原始错误体可能回显 API Key、Bearer Token 或内网 URL；`SpringAiProviderErrorClassifier` 构造 `ClassifiedProviderFailure.safeMessage` 时，必须经过 `SensitiveDataSanitizer.sanitize(...)` 脱敏、`replaceAll("[\r\n]", "_")` 净化并截断至 ≤ 256 字符。
