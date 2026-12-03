# Data Model: 模型接入、消息表达与用量增强（020）

> 遵循跨功能基线第 2 节 Flyway 迁移分配，本规格占用 **`V10`**（紧接 018 的 `V8` 与 019 的 `V9`）。所有数据库变更均提供 SQLite 与 PostgreSQL 双轨迁移脚本，禁止 `ddl-auto` 修改表结构。

## 1. 数据库变更：Flyway `V10__llm_calls_cache_usage.sql`

在既有 `llm_calls` 表（`V1` 建表、`V8` 追加 `run_id` 与 `attempt_index`）上追加 3 个可空列，用于持久化缓存读取/写入 token 与归一化终止原因：

| 列名 | SQLite 类型 | PostgreSQL 类型 | 可空 | 语义与三态口径 |
| --- | --- | --- | --- | --- |
| `cache_read_tokens` | `INTEGER` | `INTEGER` | 是（`NULL`） | 本次请求命中提示词缓存读取的 token 数；`NULL` = 上游未返回（不可用），`0` = 上游明确返回零，`> 0` = 实测值。**属于 `prompt_tokens` 的子集，不得再加回 `prompt_tokens`/`total_tokens`** |
| `cache_write_tokens` | `INTEGER` | `INTEGER` | 是（`NULL`） | 本次请求写入/创建提示词缓存的 token 数；`NULL` = 上游未返回（不可用），`0` = 上游明确返回零，`> 0` = 实测值。**属于 `prompt_tokens` 的分解口径，不得重复计入 `total_tokens`** |
| `finish_reason` | `TEXT` | `VARCHAR(32)` | 是（`NULL`） | 归一化终止原因枚举名：`STOP` / `TOOL_CALLS` / `LENGTH` / `CONTENT_FILTER` / `ERROR` / `UNKNOWN`；失败无响应或历史旧行为 `NULL` |

### 1.1 SQLite 迁移脚本

路径：`sableos-storage/src/main/resources/db/migration/sqlite/V10__llm_calls_cache_usage.sql`

```sql
-- 020: llm_calls 增加缓存读写用量分解列与归一化终止原因（FR-005、SC-002）。
-- 三态语义：正整数 = 实测值，0 = 上游明确返回零，NULL = 上游未提供（不可用）。
-- 严禁将 cache_read_tokens / cache_write_tokens 重复加回 prompt_tokens / total_tokens。
ALTER TABLE llm_calls ADD COLUMN cache_read_tokens  INTEGER;
ALTER TABLE llm_calls ADD COLUMN cache_write_tokens INTEGER;
ALTER TABLE llm_calls ADD COLUMN finish_reason      TEXT;
```

### 1.2 PostgreSQL 迁移脚本

路径：`sableos-storage/src/main/resources/db/migration/postgresql/V10__llm_calls_cache_usage.sql`

```sql
-- 020: llm_calls 增加缓存读写用量分解列与归一化终止原因（FR-005、SC-002）。
-- 三态语义：正整数 = 实测值，0 = 上游明确返回零，NULL = 上游未提供（不可用）。
-- 严禁将 cache_read_tokens / cache_write_tokens 重复加回 prompt_tokens / total_tokens。
ALTER TABLE llm_calls ADD COLUMN cache_read_tokens  INTEGER;
ALTER TABLE llm_calls ADD COLUMN cache_write_tokens INTEGER;
ALTER TABLE llm_calls ADD COLUMN finish_reason      VARCHAR(32);
```

### 1.3 JPA 实体 `LlmCall` 映射增量

文件：`sableos-storage/src/main/java/com/sableos/storage/LlmCall.java`

- 新增三个可空字段及 getter/setter（均为包装类型，绝不用基本类型 `int`）：
  - `@Column(name = "cache_read_tokens") private Integer cacheReadTokens;`
  - `@Column(name = "cache_write_tokens") private Integer cacheWriteTokens;`
  - `@Column(name = "finish_reason") private String finishReason;`
- 既有字段（`id`、`sessionId`、`provider`、`model`、`promptTokens`、`completionTokens`、`totalTokens`、`traceId`、`success`、`errorMessage`、`durationMs`、`createdAt`，及 V8 引入的 `runId`、`attemptIndex`）保持原语义不变。

## 2. 会话持久化兼容演进：`SessionMessage`（零表迁移）

`sessions.messages_json` 继续保存 `List<SessionMessage>` JSON 数组，**不需要新增 Flyway 迁移**。`JpaSessionManager` 已配置 `DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES = false`。

### 2.1 字段结构

| 字段 | Java 类型 | 适用角色 | 演进状态 | 语义 |
| --- | --- | --- | --- | --- |
| `role` | `MessageRole` | 全部 | 既有 | `USER` / `ASSISTANT` / `TOOL` |
| `content` | `String` | 全部 | 既有 | 文本正文（工具失败时为错误信息） |
| `toolCalls` | `List<ToolCallRequest>` | `ASSISTANT` | 既有 | 模型请求的工具列表（非 `ASSISTANT` 恒为空表） |
| `toolName` | `String` | `TOOL` | 既有 | 工具名（其他角色为 `null`） |
| `success` | `Boolean` | `TOOL` | 既有 | 工具成败标识（其他角色为 `null`） |
| `toolCallId` | `String` | `TOOL` | **新增（可选）** | 与前一条 `ASSISTANT.toolCalls[].id` 配对的唯一调用标识；旧会话行缺失时反序列化为 `null` |

### 2.2 新旧 JSON 兼容对比

**旧会话历史行（V3~V9 落库，无 `toolCallId`）**：

```json
[
  {"role":"USER","content":"查天气并记录","toolCalls":[],"toolName":null,"success":null},
  {"role":"ASSISTANT","content":"","toolCalls":[{"id":"call_1","name":"get_weather","argumentsJson":"{\"city\":\"Beijing\"}"}],"toolName":null,"success":null},
  {"role":"TOOL","content":"晴 22°C","toolCalls":[],"toolName":"get_weather","success":true}
]
```

- 反序列化结果：`TOOL` 条目的 `toolCallId == null`。
- `PromptBuilder` 处理结果：检测到该组配对不完整（缺 `toolCallId`），**不伪造 `call_1`**，将该组降级为只读兼容文本消息，保留 `"查天气并记录"`、`"get_weather"`、`"晴 22°C"` 全部事实；原 `sessions.messages_json` 不被篡改。

**新会话历史行（020 写入，完整配对）**：

```json
[
  {"role":"USER","content":"查天气并保存记忆","toolCalls":[],"toolName":null,"success":null,"toolCallId":null},
  {"role":"ASSISTANT","content":"","toolCalls":[
    {"id":"call_a1","name":"get_weather","argumentsJson":"{\"city\":\"Beijing\"}"},
    {"id":"call_a2","name":"save_memory","argumentsJson":"{\"content\":\"北京晴\"}"}
  ],"toolName":null,"success":null,"toolCallId":null},
  {"role":"TOOL","content":"晴 22°C","toolCalls":[],"toolName":"get_weather","success":true,"toolCallId":"call_a1"},
  {"role":"TOOL","content":"已保存","toolCalls":[],"toolName":"save_memory","success":true,"toolCallId":"call_a2"}
]
```

- `PromptBuilder` 处理结果：完整校验通过 → 产出原生 `ChatMessage.assistant`（含 `call_a1`, `call_a2`）+ 两条 `ChatMessage.toolResult`（分别带 `toolCallId="call_a1"` 与 `"call_a2"`）。

## 3. 核心领域值对象（`com.sableos.core.provider`）

### 3.1 `ChatMessage`

```text
ChatMessage
├── role: Role (SYSTEM | USER | ASSISTANT | TOOL_RESULT)  [非空]
├── content: String                                       [SYSTEM/USER 非空；ASSISTANT 可空/空串；TOOL_RESULT 非空]
├── toolCalls: List<ToolCallRequest>                      [恒非空不可变表；仅 ASSISTANT 可非空]
├── toolCallId: String                                    [仅 TOOL_RESULT 非空白；其余恒 null]
└── toolName: String                                      [仅 TOOL_RESULT 非空白；其余恒 null]
```

### 3.2 `Usage`

```text
Usage
├── promptTokens: Integer       [总输入 token，含缓存；上游未提供为 null]
├── completionTokens: Integer   [总输出 token；上游未提供为 null]
├── totalTokens: Integer        [合计 token；上游未提供为 null]
├── cacheReadTokens: Integer    [缓存读取 token（promptTokens 的子口径）；null=不可用，0=明确零，>0=实测]
└── cacheWriteTokens: Integer   [缓存写入 token（promptTokens 的子口径）；null=不可用，0=明确零，>0=实测]
```

**数值一致性约束**：
- 若上游同时提供 `promptTokens` 与 `cacheReadTokens`，展示或聚合总消耗时**恒取 `totalTokens`**（或 `promptTokens + completionTokens`），不得计算 `totalTokens + cacheReadTokens + cacheWriteTokens`。
- `cacheReadTokens == null` 与 `cacheReadTokens == 0` 在对象、JSON 与 SQL 列中严格区分。

### 3.3 `FinishReason`

| 枚举值 | 语义 | 常见上游原始值示例 | 下游消费方 |
| --- | --- | --- | --- |
| `STOP` | 正常自然终止 | `stop`, `STOP`, `end_turn`, `stop_sequence` | ReAct 收尾、审计 |
| `TOOL_CALLS` | 模型要求调用工具 | `tool_calls`, `TOOL_CALLS`, `tool_call`, `tool_use`, `function_call` | ReAct 工具分发、审计 |
| `LENGTH` | 触及最大输出长度截断 | `length`, `LENGTH`, `max_tokens`, `max_output_tokens` | 032 `OUTPUT_TRUNCATED` 恢复协调、审计 |
| `CONTENT_FILTER` | 触发上游安全过滤 | `content_filter`, `CONTENT_FILTER`, `safety` | 审计、诊断 |
| `ERROR` | 上游明确报告错误终态 | `error`, `failed` | 032 故障恢复、审计 |
| `UNKNOWN` | 上游未提供或无法识别 | `null`, `""`, `"null"`, 其他未知值 | 审计、保守处理 |

### 3.4 `ModelCapability` 与配置模型

```text
ModelCapability
├── contextWindowTokens: int          [> 0，供 019 上下文预算作为总窗口上限]
├── maxOutputTokens: int              [> 0 且 < contextWindowTokens，供 019 预留输出]
├── supportsStreamingText: boolean    [供 018 决定真实增量流或整段交付]
├── supportsNativeToolCalling: boolean[供 020 前置能力门禁：false 时拒绝带工具请求]
├── supportsCacheUsage: boolean       [标识上游协议/模型是否可能回传缓存用量]
└── source: CapabilitySource          [CONFIGURED | BUILTIN_DEFAULT | CONSERVATIVE_FALLBACK]
```

**配置绑定模型（`ProvidersProperties.Provider` 扩展）**：

```yaml
sableos:
  providers:
    - name: deepseek
      type: openai
      api-key: ${DEEPSEEK_API_KEY:}
      base-url: https://api.deepseek.com
      models:
        deepseek-chat:
          context-window-tokens: 65536
          max-output-tokens: 8192
          supports-streaming-text: true
          supports-native-tool-calling: true
          supports-cache-usage: true
```

- `models` 为可选 `Map<String, ModelConfig>`（缺省空表，100% 兼容既有仅配 `name`/`type`/`api-key`/`base-url` 的配置）。
- `ModelConfig` 的每个能力字段均为包装类型（`Integer` / `Boolean`），允许**按需部分覆写**（例如只改 `context-window-tokens`，其余字段自动继承内置基线或保守兜底），最终 `source` 标记为 `CONFIGURED`。

## 4. 状态与流转约束

### 4.1 一次 Provider 调用的前置校验与审计流转

```text
ProviderService.chat / chatStream
  │
  ├─► [1] 显式查找 models.get(profile.provider().name())
  │         └─ 未找到 ─► 抛 ProviderNotFoundException（上游调用=0，不写 llm_calls）
  │
  ├─► [2] capability = capabilityRegistry.resolve(providerName, modelName)
  │         └─ 请求含工具或原生 TOOL_RESULT，且 !capability.supportsNativeToolCalling()
  │               ─► 抛 ModelCapabilityViolationException（上游调用=0，不写 llm_calls）
  │
  ├─► [3] SpringAiMessageMapper 翻译（结构化 ChatMessage 或兼容 content）
  │       ToolSchemaAdapter 翻译工具定义（只翻译不执行）
  │       ChatOptions 强制 internalToolExecutionEnabled(false)
  │
  ├─► [4] 执行模型调用（chat 或 supportsStreamingText 决定的 stream）
  │         ├─ 异常 ─► 写 llm_calls(success=false, usage=null, finish_reason=ERROR) ─► 抛 ProviderFailureException
  │         └─ 成功 ─► UsageExtractor 提取三态 Usage + FinishReasonNormalizer 归一
  │                   ─► 写 llm_calls(success=true, prompt/completion/total/cache_read/cache_write/finish_reason)
  │                      （成功路径写库失败 fail-open）
  │                   ─► 返回 ProviderResponse(content, toolCalls, usage, finishReason)
```
