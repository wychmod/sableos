# Research: 模型接入、消息表达与用量增强（020）

> 每条决策按「问题 → 选择 → 理由 → 被否方案」展开，并在文末记录 H3 锁定版本依赖（Spring AI `1.1.8`、Spring AI Alibaba `1.1.2.4-security-fix`）的 `javap` 字节码实测结论。

## D-01 结构化 `ChatMessage` 模型与 `ProviderRequest` 向后兼容演进

- **问题**：当前 `ProviderRequest(String content, List<SableTool> availableTools)` 仅携带一段合并文本，`SpringAiProviderServiceImpl` 每次把整段文本塞进单个 `UserMessage`。这导致系统指令、多轮历史、模型发起的 `tool_calls` 与工具返回的 `tool_result` 在上游协议中失去角色边界和调用 ID 配对，多工具往返时模型容易混淆已执行结果与待调用工具。但同时，仓库内既有调用方（`ProviderSmokeIT`、`AgentLifecycleService.generate` 及多套单元测试）直接调用两参 `new ProviderRequest(content, tools)`。
- **选择**：
  - 在 `com.sableos.core.provider` 新增不可变 `ChatMessage` record 与 `ChatMessage.Role` 枚举：
    - `Role`：`SYSTEM`、`USER`、`ASSISTANT`、`TOOL_RESULT`。
    - 字段：`(Role role, String content, List<ToolCallRequest> toolCalls, String toolCallId, String toolName)`。
    - 约束：紧凑构造器内联 `List.copyOf`（防止 SpotBugs `EI_EXPOSE_REP`）；`SYSTEM`/`USER` 要求 `toolCalls` 为空且 `toolCallId`/`toolName` 为 `null`；`TOOL_RESULT` 要求 `toolCallId` 与 `toolName` 非空白。提供静态工厂 `system(String)`、`user(String)`、`assistant(String, List<ToolCallRequest>)`、`toolResult(String toolCallId, String toolName, String content)`。
  - 演进 `ProviderRequest(String content, List<ChatMessage> messages, List<SableTool> availableTools)`：
    - 保留既有两参构造器 `ProviderRequest(String content, List<SableTool> availableTools)`（设置 `messages = List.of()`），零破坏兼容单轮纯文本调用。
    - 提供结构化工厂 `ProviderRequest.structured(List<ChatMessage> messages, List<SableTool> availableTools)`（`content = null`）以及 `ProviderRequest.of(String fallbackContent, List<ChatMessage> messages, List<SableTool> availableTools)`。
    - `hasStructuredMessages()` 返回 `!messages.isEmpty()`。
- **理由**：`sableos-core` 保持零 Spring AI 依赖（守住 `ArchitectureTest` 红线）；单轮简单调用与多轮结构化 ReAct 调用平滑共存，既有全部调用方零改动即可编译运行。
- **被否方案**：
  - 直接删除 `content` 字段 → 导致 16/17/26/27/30 节既有调用与测试大面积破坏。
  - 在 `ProviderRequest` 中直接使用 `org.springframework.ai.chat.messages.Message` → `sableos-core` 被迫依赖 `spring-ai-model`，破坏内核中立性。

## D-02 `SessionMessage` 补齐 `toolCallId` 与旧会话无伪造兼容降级

- **问题**：现有 `SessionMessage(MessageRole role, String content, List<ToolCallRequest> toolCalls, String toolName, Boolean success)` 在 `ASSISTANT` 消息中已保存 `ToolCallRequest(id, name, argumentsJson)`，但在 `TOOL` 消息中未记录 `toolCallId`（`ReActLoop` 只调 `session.appendToolResult(call.name(), result)`）。线上已落库的旧 `sessions.messages_json` 缺少 `toolCallId`，甚至可能存在单侧缺失配对的历史条目。规格明确要求「旧历史角色可读但工具配对不完整时，采用兼容表达，不伪造调用记录」（FR-003 / Edge Case / TC-020-02）。
- **选择**：
  - `SessionMessage` 在记录末尾追加可选字段 `String toolCallId`：
    - 保留既有 5 参工厂 `SessionMessage.tool(String toolName, ToolResult result)`（`toolCallId = null`），新增 6 参工厂 `SessionMessage.tool(String toolCallId, String toolName, ToolResult result)`。
    - `Session` 保留既有 `appendToolResult(String toolName, ToolResult result)`，新增 `appendToolResult(String toolCallId, String toolName, ToolResult result)`；`ReActLoop` 改为传 `call.id()`。
    - `JpaSessionManager` 已配置 `DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES = false`，旧行 `messages_json` 反序列化时 `toolCallId` 自动为 `null`，**无需对 `sessions` 表执行任何 DDL 迁移或历史数据改写**。
  - `PromptBuilder` 生成结构化消息时按「**分段配对完整性校验（Segment Pairing Integrity Check）**」处理历史：
    1. 系统指令（`contextLoader.systemPrompt(profile)` + 当前时间 + 可选 `memorySection`）组装为首条 `ChatMessage.system(...)`。
    2. 遍历历史窗口（兼容 019 的预算窗口与工具对原子边界）：
       - `USER` → `ChatMessage.user(msg.content())`；当前轮用户消息保留既有任务边界提示（可前置为系统/辅助上下文或贴附当前轮边界说明，不破坏用户原文）。
       - 纯文本 `ASSISTANT`（`toolCalls.isEmpty()`）→ `ChatMessage.assistant(msg.content(), List.of())`。
       - 带 `toolCalls` 的 `ASSISTANT` + 紧随其后的连续 `TOOL` 序列作为一个候选配对组，校验四项条件：
         (a) 所有 `ToolCallRequest.id()` 非空白且组内唯一；
         (b) 紧随的 `TOOL` 数量与 `toolCalls` 数量相等（每条请求都有对应结果）；
         (c) 每条 `TOOL` 的 `toolCallId` 非空白且精确匹配一个尚未配对的 `ToolCallRequest.id()`；
         (d) 每条 `TOOL` 的 `toolName` 非空白（缺省可与匹配请求校验一致）。
       - **全部满足** → 输出原生 `ChatMessage.assistant(msg.content(), msg.toolCalls())` + 逐条 `ChatMessage.toolResult(tool.toolCallId(), tool.toolName(), tool.content())`。
       - **任一不满足（或遇到孤立 `TOOL` 条目）** → **绝不合成/伪造 `toolCallId`**；将该不完整组安全降级为只读兼容文本表达（例如合并为带清晰标签的 `ChatMessage.assistant` / 兼容上下文段落，如 `"[历史记录（旧会话兼容表达）]\nAssistant: ...\n(曾请求工具: ...)\nTool[name]: ..."`），完整保留已存用户内容、助手文本与工具返回事实；随后同一会话中新产生的完整工具轮次仍正常产出原生 `ASSISTANT(toolCalls)` + `TOOL_RESULT`！
- **理由**：同时满足「不伪造任何调用 ID」、「旧会话历史完整可读可续接」、「旧会话续接后的新轮次享受原生工具配对」三大要求，并且严格承接 019 的工具对原子性约定。
- **被否方案**：
  - 按出现顺序把旧 `ASSISTANT.toolCalls.get(i).id()` 强行塞进旧 `TOOL` 条目 → 实质伪造配对；一旦历史曾因截断丢过某条工具结果，就会发生 ID 错位，直接违反 FR-003。
  - 发现一处旧记录不完整就把整条会话永久退回拍平单条 `UserMessage` → 老会话永无机会享受原生工具往返，且无法满足 TC-020-02 中续接新工具调用的预期。

## D-03 Spring AI 原生消息映射与三类既有 Provider 适配（强守宪法 III）

- **问题**：锁定依赖为 Spring AI `1.1.8`（`spring-ai-openai`、`spring-ai-model`）与 Spring AI Alibaba `1.1.2.4-security-fix`（`spring-ai-alibaba-starter-dashscope`）。需要确保 `ChatMessage` 在 `OpenAiChatModel`、`DashScopeChatModel` 与 `MockChatModel` 上都能准确产出角色、顺序与双工具调用配对，且不触发 Spring AI 自动工具执行。
- **选择**：
  - 在 `sableos-provider` 新增 `SpringAiMessageMapper`（无状态、线程安全）：
    - `ChatMessage.Role.SYSTEM` → `new SystemMessage(msg.content())`
    - `ChatMessage.Role.USER` → `new UserMessage(msg.content())`
    - `ChatMessage.Role.ASSISTANT` → 若 `toolCalls` 为空则 `new AssistantMessage(orEmpty(msg.content()))`；非空则 `AssistantMessage.builder().content(orEmpty(msg.content())).toolCalls(mapped).build()`，每条 `new AssistantMessage.ToolCall(tc.id(), "function", tc.name(), tc.argumentsJson())`。
    - `ChatMessage.Role.TOOL_RESULT` → 将紧邻的一批 `TOOL_RESULT`（或逐条）封装为 `ToolResponseMessage.builder().responses(List<ToolResponseMessage.ToolResponse>).build()`，每条 `new ToolResponseMessage.ToolResponse(msg.toolCallId(), msg.toolName(), orEmpty(msg.content()))`。经 `javap` 与源码契约核验：`OpenAiChatModel.createRequest` 与 `DashScopeChatModel.createRequest` 均将 `ToolResponseMessage.getResponses()` 按原序逐条展开为独立的 `role="tool"` + `tool_call_id` + `name` + `content` 协议消息。
    - 若 `request.hasStructuredMessages()` 为 `false`（旧两参调用），保持既有 `List.of(new UserMessage(request.content()))` 行为不变。
  - **三类 Provider 适配与双重防线**：
    - `openai`：`OpenAiChatOptions.builder().model(ref.model()).internalToolExecutionEnabled(false)`；流式调用同步设 `.streamUsage(true)`。
    - `dashscope`：`DashScopeChatOptions.builder().withModel(ref.model()).withInternalToolExecutionEnabled(false)`；流式调用支持时配 `.withIncrementalOutput(true)`。
    - `mock`：`MockChatModel` 增强为双模式识别——优先读取 `Prompt.getInstructions()` 中的结构化 `ToolResponseMessage`（按 `ToolResponse.name()` / `id()` 判定已执行结果）与最后一条 `UserMessage.getText()`；若输入是旧版拍平单 `UserMessage`，继续回落 `TOOL_RESULT_MARKER`（`"Tool[save_memory]:"`）与 `"User: "` 解析，保证 27 节既有用例零回归。同时支持构造确定性脚本（或测试专用双工具 ID 响应），且无实例可变状态、完全并发安全。
    - `ToolSchemaAdapter.TranslatingToolCallback.call(String)` 继续无条件抛 `IllegalStateException("Provider 只翻译工具、不执行工具")`——即使上层配置误改也能在单元测试与运行期立刻暴露。
- **理由**：直接复用 Spring AI 1.1.8 与 DashScope 1.1.2.4 已经过验证的协议序列化器，同时通过默认 options + 每次调用 options + `TranslatingToolCallback` 三道护栏守死宪法原则 III。
- **被否方案**：
  - 手写 HTTP JSON 拼装替代 `OpenAiChatModel` / `DashScopeChatModel` → 重复造轮子，违背宪法 III 对 Spring AI 协议转换层的合理复用。

## D-04 `ModelCapability` 描述符、`ModelCapabilityRegistry` 与首次调用前门禁

- **问题**：019 上下文预算依赖准确窗口大小，018 流式需要知晓是否支持真实正文增量，020 需要声明是否支持原生工具调用和缓存用量；且当所选模型不支持所需能力时，必须在**首次相关调用前**返回可诊断结果，不得盲目向远端发送注定报错或静默丢工具的请求（FR-004 / Edge Case / TC-020-02）。
- **选择**：
  - 在 `com.sableos.core.provider` 定义：
    - `CapabilitySource` 枚举：`CONFIGURED`（配置显式声明）、`BUILTIN_DEFAULT`（内置已知模型基线）、`CONSERVATIVE_FALLBACK`（未知模型保守兜底）。
    - `ModelCapability(int contextWindowTokens, int maxOutputTokens, boolean supportsStreamingText, boolean supportsNativeToolCalling, boolean supportsCacheUsage, CapabilitySource source)`（校验 `contextWindowTokens > 0`、`maxOutputTokens > 0`、`maxOutputTokens < contextWindowTokens`）。
    - `ModelCapabilityRegistry` 接口：`ModelCapability resolve(String providerName, String modelName)`、`Optional<ModelCapability> findConfigured(String providerName, String modelName)`。
    - `ModelCapabilityViolationException`（归 `com.sableos.core.provider`）：携带 `providerName`、`modelName`、`requiredCapability`（如 `"nativeToolCalling"`）与面向运维/用户的清晰诊断文案（不含密钥），Web 层 `GlobalExceptionHandler` 映射为 HTTP `400`（5 字段统一信封）。
  - **三层解析优先级**（`ConfiguredModelCapabilityRegistry`，只读不可变，无锁）：
    1. 读取 `sableos.providers[*].models.<modelName>` 显式声明；若仅覆写部分字段（例如只覆写 `context-window-tokens`），其余字段继承下层基线，最终 `source = CONFIGURED`。
    2. 查 `BuiltinModelCapabilities`（按 `(providerType, normalizedModelName)` 精确匹配及已知系列前缀匹配，覆盖常见 `deepseek-*`、`qwen-*`、`gpt-4o*`、`mock*` 等），`source = BUILTIN_DEFAULT`。
    3. 均未命中 → 返回保守基线：`contextWindowTokens = 8192`、`maxOutputTokens = 2048`、`supportsStreamingText = TYPE_OPENAI.equals(providerType)`、`supportsNativeToolCalling = true`、`supportsCacheUsage = false`、`source = CONSERVATIVE_FALLBACK`（遵循 019「未知模型用保守预算」的口径）。
  - **首次调用前能力门禁（Pre-call Gate）**：
    - `SpringAiProviderServiceImpl` 在显式路由查到 `ChatModel` 后、调用 `model.call(...)` / `model.stream(...)` **之前**执行：
      - 若 `!request.availableTools().isEmpty()` 且 `!capability.supportsNativeToolCalling()` → 立即抛 `ModelCapabilityViolationException`（指明 provider、model、缺失能力及如何在 `sableos.providers[].models` 调整），**远端调用次数 = 0**。
      - 若结构化 `messages` 中含 `TOOL_RESULT` 或带 `toolCalls` 的 `ASSISTANT` 且 `!capability.supportsNativeToolCalling()` → 同样在调用前拦截并抛 `ModelCapabilityViolationException`。
      - 流式入口 `chatStream(...)` 在 `!capability.supportsStreamingText()` 时，严格遵守 018 Edge Case：走同步 `chat(...)` 后一次性交付整段文本（不拆假增量），不误抛异常；若调用方需要显式预检，可直接查询 `ModelCapabilityRegistry.resolve(...)`。
    - 启动校验增强：`ProvidersProperties.validate()` 同时校验 `models.*` 的正整数边界（`contextWindowTokens > 0`、`maxOutputTokens > 0`、`maxOutputTokens < contextWindowTokens`），违规启动即失败。
- **理由**：能力信息统一收口在 `ModelCapabilityRegistry`，018/019/020/031 共用同一真相源；零远端探测保证无 key 与离线 CI 确定性；前置拦截让错误发生在发请求之前且可精准诊断。
- **被否方案**：
  - 启动时请求上游 `/v1/models` 动态发现模型能力 → 多数 OpenAI 兼容端点不返回 `context_window` / `supports_tools`，且破坏无 key 启动与健康探针「零模型/低扰动」原则。
  - 把能力字段写进 `AGENT.md` frontmatter → 同模型在多 Agent 间重复声明、极易漂移。

## D-05 `Usage` 缓存读取/写入三态语义与防重复累计口径

- **问题**：不同模型厂商对缓存 token 的统计口径不同（OpenAI 与 DashScope 的 `prompt_tokens` 已包含 `cached_tokens`；Anthropic 原生协议的 `input_tokens` 不包含缓存读写 token）。同时上游响应可能出现三种状态：返回正整数、明确返回 `0`、或完全缺失该字段。规格要求「已有计数兼容，逐项区分实测值、零与缺失，无重复累计」（FR-005 / SC-002 / TC-020-03）。
- **选择**：
  - 演进 `com.sableos.core.provider.Usage`：
    ```java
    public record Usage(
        Integer promptTokens,
        Integer completionTokens,
        Integer totalTokens,
        Integer cacheReadTokens,
        Integer cacheWriteTokens) {
      public Usage(Integer promptTokens, Integer completionTokens, Integer totalTokens) {
        this(promptTokens, completionTokens, totalTokens, null, null);
      }
    }
    ```
  - **三态不变量**：
    - `> 0`：上游返回了实际缓存命中/写入计数；
    - `0`（`Integer.valueOf(0)`）：上游明确返回了 `0`；
    - `null`：上游未返回该字段（不可用；数据库存 SQL `NULL`，JSON/展示明确表示为 `null` / 不可用，**严禁转成 `0`**）。
  - **防重复累计不变量**：
    - `promptTokens` = 本次请求总输入 token（包含缓存读取/写入部分）；
    - `completionTokens` = 本次请求总输出 token；
    - `totalTokens` = `promptTokens + completionTokens`（或上游返回的原 `total_tokens`）；
    - `cacheReadTokens` 与 `cacheWriteTokens` 是 `promptTokens` 的**子集/分解计数（breakdown）**，外部汇总与展示层**绝不可再将 `cacheReadTokens` 或 `cacheWriteTokens` 加回 `promptTokens` 或 `totalTokens`**。
  - **各协议提取规则（`UsageExtractor`，基于锁定版本 `javap` 实证）**：
    - **OpenAI 兼容**：从 `usage.getNativeUsage()` 检查 `org.springframework.ai.openai.api.OpenAiApi.Usage`：
      - `promptTokens` / `completionTokens` / `totalTokens` 保持上游原值；
      - `cacheReadTokens = (native.promptTokensDetails() == null) ? null : native.promptTokensDetails().cachedTokens()`；
      - `cacheWriteTokens = null`（除非 `nativeUsage` 为包含显式 `cache_creation_input_tokens` / `cache_write_tokens` 键的 `Map`）。
      - 不做任何加法（OpenAI `prompt_tokens` 已含 `cached_tokens`）。
    - **DashScope**：从 `usage.getNativeUsage()` 检查 `com.alibaba.cloud.ai.dashscope.spec.DashScopeApiSpec.TokenUsage`：
      - `promptTokens = native.inputTokens()`、`completionTokens = native.outputTokens()`、`totalTokens = native.totalTokens()`；
      - 若 `native.promptTokenDetailed() != null`：
        - `cacheReadTokens = detail.cachedTokens()`；
        - `cacheWriteTokens = (detail.cacheCreationInputTokens() != null) ? detail.cacheCreationInputTokens() : (detail.cacheCreation() != null ? detail.cacheCreation().ephemeral_5m_input_tokens() : null)`。
      - 不做任何加法（DashScope `input_tokens` 已含缓存部分）。
    - **Mock / 通用 `Map` 回退**：若 `nativeUsage` 为 `Map<?, ?>`（如测试桩或扩展协议），按标准键读取 `cache_read_tokens` / `cached_tokens` / `cache_read_input_tokens` 与 `cache_write_tokens` / `cache_creation_input_tokens`，缺键一律返回 `null`，值为 `0` 返回 `0`。
    - **未来 Anthropic Messages（条件接入时）**：协议归一化器将 `promptTokens = input_tokens + orZero(cacheRead) + orZero(cacheWrite)`、`totalTokens = promptTokens + output_tokens`，同时如实写入 `cacheReadTokens` / `cacheWriteTokens`，确保跨协议口径 100% 统一。
- **理由**：所有下游（`llm_calls` 表、019 真实用量校正、未来成本核算）面对单一无歧义语义，杜绝重复计费或把缺失误报成 0%。
- **被否方案**：
  - 用基本类型 `int` 或把缺失归一化为 `0` → 违反 TC-020-03「区分数值、零与缺失」。
  - 把 `promptTokens` 改成「仅非缓存输入」→ 破坏既有 `llm_calls.prompt_tokens` / `total_tokens` 语义，直接违反 FR-005「保留 prompt、completion、total 用量语义」。

## D-06 `FinishReason` 归一化与 `LlmCallAuditor` 扩展

- **问题**：各 Provider 返回的 `finish_reason` 命名不统一（如 `"stop"` vs `"STOP"` vs `"end_turn"`、`"tool_calls"` vs `"TOOL_CALL"`、`"length"` vs `"max_tokens"`、`"NULL"` 等）；且 032 故障恢复需要依据规范化的 `OUTPUT_TRUNCATED`（即 `FinishReason.LENGTH`）决定恢复动作，本规格也需把 `finish_reason` 随 V10 落入 `llm_calls`。
- **选择**：
  - 在 `com.sableos.core.provider` 定义 `FinishReason` 枚举：`STOP`、`TOOL_CALLS`、`LENGTH`、`CONTENT_FILTER`、`ERROR`、`UNKNOWN`。
  - 演进 `ProviderResponse(String content, List<ToolCallRequest> toolCalls, Usage usage, FinishReason finishReason)`，保留 3 参便利构造器（若 `toolCalls` 非空则默认 `TOOL_CALLS`，否则 `UNKNOWN`）。
  - `FinishReasonNormalizer`（`sableos-provider`）按大小写不敏感映射：
    - `stop` / `end_turn` / `stop_sequence` → `STOP`
    - `tool_calls` / `tool_call` / `tool_use` / `function_call` → `TOOL_CALLS`
    - `length` / `max_tokens` / `max_output_tokens` → `LENGTH`
    - `content_filter` / `safety` / `recitation` → `CONTENT_FILTER`
    - `error` / `failed` → `ERROR`
    - `null` / 空白 / `"null"` / 未知值 → 若响应带非空 `toolCalls` 则归 `TOOL_CALLS`，否则 `UNKNOWN`。
  - `LlmCallAuditor` 保留既有 7 参 `record(sessionId, provider, model, usage, success, errorMessage, durationMs)` 作为兼容入口，并新增带 `FinishReason`（及与 018 协同的 `runId`/`attemptIndex` 可空参数）的重载方法（提供 `default` 委派避免破坏测试替身），`JpaLlmCallAuditor` 将 `usage.cacheReadTokens()`、`usage.cacheWriteTokens()`、`finishReason == null ? null : finishReason.name()` 一并写入 `llm_calls`。
- **理由**：统一枚举消除厂商方言，同时让 V10 审计表一步就位，032 故障恢复无需再改 `ProviderResponse` 结构。
- **被否方案**：将上游原始字符串原样塞入 core 与数据库 → 不同 Provider 对同一截断事件产出不同字符串，后续 032 不得不重复做字符串匹配。

## D-07 流式接口协同与 018 增量输出回归保障

- **问题**：018 验收了现有 OpenAI 兼容适配器的真实正文增量交付（`TEXT_DELTA` 在上游后续分段到达前先送达），且约定无增量能力 Provider 整段交付不拆假增量。020 增强结构化消息、能力注册表、缓存用量与 `FinishReason` 后，绝不能让 018 的流式路径退化或与同步路径产生口径分叉。
- **选择**：
  - `ProviderService` 对齐 `chatStream(String sessionId, Profile profile, ProviderRequest request, Consumer<String> onTextDelta)`（默认方法委派 `chat(...)` 并在非空正文时回调一次 `onTextDelta`，供测试替身与非流式实现零改造复用）。
  - `SpringAiProviderServiceImpl.chatStream(...)` 与 `chat(...)` 共享同一条管道：
    1. 显式路由 → `ModelCapabilityRegistry.resolve` → 前置工具能力校验；
    2. 当 `capability.supportsStreamingText()` 为 `true` 时，走 `chatModel.stream(prompt)`（OpenAI 兼容强制 `streamUsage(true)` + `internalToolExecutionEnabled(false)`；DashScope 强制 `withIncrementalOutput(true)` + `withInternalToolExecutionEnabled(false)`）：
       - 每收到非空文本分片立即调用 `onTextDelta.accept(delta)`（绝不等待整段结束才回调）；
       - 累积完整文本、分片 `ToolCall`（按调用序/ID 聚合参数片段）、末帧 `Usage`（经 `UsageExtractor` 提取含缓存三态计数）与末帧 `FinishReason`；
       - 流正常结束或异常中断时各落唯一一条 `llm_calls` 审计记录，行为与 `chat(...)` 完全一致（失败路径原异常优先、成功路径 fail-open）。
    3. 当 `capability.supportsStreamingText()` 为 `false` 时，直接走 `chat(...)`，若返回正文非空则一次性调用 `onTextDelta.accept(response.content())`，严禁人为切块模拟增量。
- **理由**：流式与同步 100% 复用同一套消息翻译、能力校验、用量提取与审计写库逻辑，彻底避免双轨分叉。
- **被否方案**：只增强 `chat(...)` 而忽略 `chatStream(...)` → 会导致管理台流式对话丢失结构化工具配对或缓存用量审计。

## D-08 新协议（Anthropic Messages / OpenAI Responses）的条件准入机制

- **问题**：FR-006 明确「既有三类 Provider 先通过兼容验收。Anthropic Messages 或 OpenAI Responses 按明确接入需求选型，新增协议须通过显式配置、健康与审计、用量识别、工具往返验收」。若在无明确接入需求时提前引入 `spring-ai-anthropic` 或编写第二套 OpenAI Responses 客户端，既违反范围收敛（宪法 VIII），又会扩大 OWASP Dependency-Check 的 CVE 暴露面。
- **选择**：
  - **两阶段条件交付口径**：
    - **必验基线（默认启用）**：完整交付并验收 `mock`、`openai`、`dashscope` 三类既有协议（`TC-020-01`、`TC-020-02`、`TC-020-03` + `TC-020-04` 中的「既有三类验收 + 健康探测零模型调用 + 范围核对」）。**本阶段不新增任何第三方协议依赖**。
    - **条件扩展（按需触发）**：在 `sableos-provider` 内部定义包级接口 `ProviderProtocolAdapter` 与显式注册表（`Map<String, ProviderProtocolAdapter>` 按 `type` 查找，无 classpath 扫描），把协议相关动作收口为统一契约：
      1. `validateConfig(Provider)`（显式配置校验，拒绝空 key / 未展开 `${}` / 缺端点）
      2. `resolveHealthEndpoint(Provider)`（健康探测端点，强制零模型调用 `HEAD`）
      3. `createChatModel(Provider)`（显式构造，内嵌禁用自动工具执行）
      4. `buildOptions(Profile.ProviderRef, List<ToolCallback>, boolean streaming)`（单次调用选项，再次强关自动工具执行）
      5. `extractUsage(org.springframework.ai.chat.metadata.Usage)`（含缓存三态与归一化防双算）
      6. `defaultCapability(String modelName)`（内置模型能力基线）
    - **触发门槛**：仅当项目方书面确认新增 `anthropic`（Anthropic Messages）或 `openai-responses`（OpenAI Responses）接入需求、并登记于本规格范围评审记录时，才引入对应适配器并强制通过 `contracts/provider-config-and-onboarding.md` 的 6 项准入清单及 `TC-020-04` 全量测试。未触发时，验收报告如实记录「条件未触发：仅交付并验收既有三类协议」。
- **理由**：严格落实 `spec.md` Assumptions 与「状态流转」中的条件启用条款，保持当前依赖面最小、CVE 零新增，同时为后续接入新协议立好不可绕过的工程护栏。
- **被否方案**：
  - 预先把 `spring-ai-anthropic` 加进 `sableos-provider/pom.xml` → 无上游需求即扩大依赖树与安全审计负担。
  - 在 `ProvidersProperties.validate()` 预先放行 `type: anthropic` 但运行时抛 `UnsupportedOperationException` → 制造半成品配置陷阱，违背「启动失败快」原则。

---

## H3 锁定依赖版本核实记录（2026-12-03 `javap` 实证）

已针对本地 Maven 仓库中锁定版本 JAR 直接执行 `javap` 校验，确认以下 API 真实存在且可直接消费（零黑盒假设）：

| 锁定构件 | 核实类 / 方法 | 结论与用途 |
| --- | --- | --- |
| `org.springframework.ai:spring-ai-model:1.1.8` | `SystemMessage(String)`、`UserMessage(String)`、`AssistantMessage.builder().content(...).toolCalls(...)`、`ToolResponseMessage.builder().responses(List<ToolResponseMessage.ToolResponse>).build()`（`ToolResponse(id, name, responseData)`） | 原生四角色消息与工具结果配对构造完全就绪 |
| `org.springframework.ai:spring-ai-model:1.1.8` | `Usage.getNativeUsage()`、`DefaultUsage(Integer, Integer, Integer, Object)`、`ChatGenerationMetadata.getFinishReason()` | 缓存明细统一通过 `getNativeUsage()` 提取，`finishReason` 可直接从 `GenerationMetadata` 读取 |
| `org.springframework.ai:spring-ai-openai:1.1.8` | `OpenAiApi.Usage.promptTokensDetails()` → `PromptTokensDetails.cachedTokens()`；`OpenAiChatOptions.Builder.internalToolExecutionEnabled(Boolean)` & `.streamUsage(boolean)`；`OpenAiApi.ChatCompletionFinishReason`（`STOP`/`LENGTH`/`CONTENT_FILTER`/`TOOL_CALLS`/`TOOL_CALL`/`UNKNOWN`） | OpenAI 兼容端点支持 `cached_tokens` 提取与流式末帧用量采集 |
| `com.alibaba.cloud.ai:spring-ai-alibaba-dashscope:1.1.2.4-security-fix` | `DashScopeAiUsage.getNativeUsage()` → `DashScopeApiSpec.TokenUsage.promptTokenDetailed()` → `PromptTokenDetailed.cachedTokens()`、`cacheCreationInputTokens()`、`cacheCreation().ephemeral_5m_input_tokens()`；`DashScopeApiSpec.ChatCompletionMessage`（含 `role`/`name`/`toolCallId`/`toolCalls`）；`DashScopeChatOptions.DashScopeChatOptionsBuilder.withInternalToolExecutionEnabled(Boolean)` & `.withIncrementalOutput(Boolean)`；`DashScopeApiSpec.ChatCompletionFinishReason`（`NULL`/`STOP`/`LENGTH`/`CONTENT_FILTER`/`TOOL_CALLS`/`TOOL_CALL`） | DashScope 原生同时暴露缓存读（`cachedTokens`）与缓存写（`cacheCreationInputTokens` / `ephemeral_5m_input_tokens`），且原生支持 `toolCallId` 往返 |
