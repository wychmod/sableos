# Contract: Provider 消息表达、能力描述符与用量审计（`com.sableos.core.provider`）

> 本文定义 `020-provider-message-capabilities` 在 `sableos-core` 中对外暴露的全部中立 Java 契约（零 Spring AI 依赖，受 `ArchitectureTest` 保护），以及 `sableos-core/session` 的兼容演进契约。所有签名兼容 Java 17 语法约束（PMD 6.55 `targetJdk=17`）。

## 1. `ChatMessage`（新增）

包：`com.sableos.core.provider`

```java
package com.sableos.core.provider;

import java.util.List;
import java.util.Objects;

public record ChatMessage(
    Role role,
    String content,
    List<ToolCallRequest> toolCalls,
    String toolCallId,
    String toolName) {

  public enum Role {
    SYSTEM,
    USER,
    ASSISTANT,
    TOOL_RESULT
  }

  public ChatMessage {
    Objects.requireNonNull(role, "role 不能为空");
    toolCalls = (toolCalls == null) ? List.of() : List.copyOf(toolCalls);
    // 角色字段不变量：
    // - SYSTEM / USER: toolCalls 必空，toolCallId / toolName 必为 null
    // - ASSISTANT: toolCallId / toolName 必为 null；toolCalls 允许空或非空
    // - TOOL_RESULT: toolCalls 必空，toolCallId / toolName 必非空白
  }

  public static ChatMessage system(String content) { ... }

  public static ChatMessage user(String content) { ... }

  public static ChatMessage assistant(String content, List<ToolCallRequest> toolCalls) { ... }

  public static ChatMessage toolResult(String toolCallId, String toolName, String content) { ... }
}
```

**不变量**：
- `ChatMessage.toolResult` 的 `toolCallId` 与 `toolName` 若为 `null` 或空白，构造即抛 `IllegalArgumentException`（杜绝无 ID 工具结果静默进入原生消息流）。
- 非 `ASSISTANT` 消息携带非空 `toolCalls`，或非 `TOOL_RESULT` 消息携带非空 `toolCallId`/`toolName`，构造即抛 `IllegalArgumentException`。

## 2. `ProviderRequest`（向后兼容演进）

包：`com.sableos.core.provider`

```java
package com.sableos.core.provider;

import com.sableos.core.tool.SableTool;
import java.util.List;

public record ProviderRequest(
    String content,
    List<ChatMessage> messages,
    List<SableTool> availableTools) {

  public ProviderRequest {
    messages = (messages == null) ? List.of() : List.copyOf(messages);
    availableTools = (availableTools == null) ? List.of() : List.copyOf(availableTools);
  }

  /** 向后兼容既有 16/17/26/27/30 节两参调用方：单条纯文本输入。 */
  public ProviderRequest(String content, List<SableTool> availableTools) {
    this(content, List.of(), availableTools);
  }

  /** 结构化多角色消息工厂（PromptBuilder 020 起默认使用）。 */
  public static ProviderRequest structured(
      List<ChatMessage> messages, List<SableTool> availableTools) {
    return new ProviderRequest(null, messages, availableTools);
  }

  public boolean hasStructuredMessages() {
    return !messages.isEmpty();
  }
}
```

**语义**：
- `hasStructuredMessages() == true` 时，`ProviderService` 必须按 `messages` 的顺序和角色发送给模型（通过 `SpringAiMessageMapper` 转为 `SystemMessage` / `UserMessage` / `AssistantMessage(toolCalls)` / `ToolResponseMessage`）。
- `hasStructuredMessages() == false` 时，回退为单条 `UserMessage(content)`，保持 16 节契约 100% 兼容。

## 3. `FinishReason`（新增）

包：`com.sableos.core.provider`

```java
package com.sableos.core.provider;

/** 跨协议归一化模型终止原因（020 审计落库 + 032 故障恢复复用）。 */
public enum FinishReason {
  STOP,
  TOOL_CALLS,
  LENGTH,
  CONTENT_FILTER,
  ERROR,
  UNKNOWN
}
```

## 4. `Usage`（向后兼容演进，三态语义）

包：`com.sableos.core.provider`

```java
package com.sableos.core.provider;

public record Usage(
    Integer promptTokens,
    Integer completionTokens,
    Integer totalTokens,
    Integer cacheReadTokens,
    Integer cacheWriteTokens) {

  /** 向后兼容 16 节三参构造器：缓存读写计数置 null（不可用）。 */
  public Usage(Integer promptTokens, Integer completionTokens, Integer totalTokens) {
    this(promptTokens, completionTokens, totalTokens, null, null);
  }
}
```

**强约束（FR-005 / SC-002 / TC-020-03）**：
1. **三态严格区分**：`null` 表示上游未返回（不可用）；`0` 表示上游明确返回 0；正整数表示实测值。禁止任何层将 `null` 静默改为 `0`。
2. **禁止重复累计**：`promptTokens` / `completionTokens` / `totalTokens` 保持总输入 / 总输出 / 总计原口径；`cacheReadTokens` 与 `cacheWriteTokens` 是 `promptTokens` 的分解子口径，严禁再与 `promptTokens` 或 `totalTokens` 相加。

## 5. `ProviderResponse`（向后兼容演进）

包：`com.sableos.core.provider`

```java
package com.sableos.core.provider;

import java.util.List;

public record ProviderResponse(
    String content,
    List<ToolCallRequest> toolCalls,
    Usage usage,
    FinishReason finishReason) {

  public ProviderResponse {
    toolCalls = (toolCalls == null) ? List.of() : List.copyOf(toolCalls);
    finishReason =
        (finishReason != null)
            ? finishReason
            : (toolCalls.isEmpty() ? FinishReason.UNKNOWN : FinishReason.TOOL_CALLS);
  }

  /** 向后兼容 16 节三参构造器。 */
  public ProviderResponse(String content, List<ToolCallRequest> toolCalls, Usage usage) {
    this(content, toolCalls, usage, null);
  }
}
```

## 6. `ModelCapability`、`ModelCapabilityRegistry` 与 `ModelCapabilityViolationException`（新增）

包：`com.sableos.core.provider`

```java
package com.sableos.core.provider;

import java.util.Objects;
import java.util.Optional;

public record ModelCapability(
    int contextWindowTokens,
    int maxOutputTokens,
    boolean supportsStreamingText,
    boolean supportsNativeToolCalling,
    boolean supportsCacheUsage,
    CapabilitySource source) {

  public enum CapabilitySource {
    /** 来自 sableos.providers[*].models.* 显式配置（含部分字段覆写）。 */
    CONFIGURED,
    /** 来自 sableos-provider 内置已知模型基线表。 */
    BUILTIN_DEFAULT,
    /** 未知模型的保守兜底（8192 / 2048）。 */
    CONSERVATIVE_FALLBACK
  }

  public ModelCapability {
    if (contextWindowTokens <= 0) {
      throw new IllegalArgumentException("contextWindowTokens 必须大于 0");
    }
    if (maxOutputTokens <= 0 || maxOutputTokens >= contextWindowTokens) {
      throw new IllegalArgumentException("maxOutputTokens 必须大于 0 且小于 contextWindowTokens");
    }
    Objects.requireNonNull(source, "source 不能为空");
  }
}
```

```java
package com.sableos.core.provider;

import java.util.Optional;

/**
 * 模型能力注册表（core 接口，实现位于 sableos-provider，供 018 流式、019 预算、020 前置校验、031 诊断共享）。
 */
public interface ModelCapabilityRegistry {

  /**
   * 按「显式配置 > 内置已知模型基线 > 保守兜底」解析模型能力，恒返回非 null。
   *
   * @param providerName sableos.providers[].name
   * @param modelName Profile.ProviderRef.model()
   */
  ModelCapability resolve(String providerName, String modelName);

  /** 仅返回显式配置声明的能力，未显式配置时返回 empty。 */
  Optional<ModelCapability> findConfigured(String providerName, String modelName);
}
```

```java
package com.sableos.core.provider;

/**
 * 所选模型不支持本次调用必需能力（如原生工具调用）时，在首次发往上游前抛出的可诊断异常。
 *
 * <p>message 由系统构造、不含密钥或用户输入，Web 层 GlobalExceptionHandler 映射为 HTTP 400（5 字段信封）。
 */
public class ModelCapabilityViolationException extends RuntimeException {

  private final String providerName;
  private final String modelName;
  private final String requiredCapability;

  public ModelCapabilityViolationException(
      String providerName, String modelName, String requiredCapability, String message) {
    super(message);
    this.providerName = providerName;
    this.modelName = modelName;
    this.requiredCapability = requiredCapability;
  }

  public String providerName() { return providerName; }
  public String modelName() { return modelName; }
  public String requiredCapability() { return requiredCapability; }
}
```

**前置门禁规则（TC-020-02）**：
- 在 `SpringAiProviderServiceImpl.chat` 与 `chatStream` 中，路由命中 `ChatModel` 后、发起任何远端请求前检查：
  1. 若 `!request.availableTools().isEmpty()` 且 `!capability.supportsNativeToolCalling()` → 抛 `ModelCapabilityViolationException(ref.name(), ref.model(), "nativeToolCalling", ...)`，上游调用次数 = **0**。
  2. 若 `request.messages()` 中存在 `TOOL_RESULT` 或带 `toolCalls` 的 `ASSISTANT`，且 `!capability.supportsNativeToolCalling()` → 抛 `ModelCapabilityViolationException(ref.name(), ref.model(), "nativeToolCalling", ...)`，上游调用次数 = **0**。
- 流式调用 `chatStream` 遇到 `!capability.supportsStreamingText()` 时：遵循 018 Edge Case 约定，不抛错，退回同步 `chat(...)` 并在完成后一次性交付完整文本（禁止伪造分片增量）。

## 7. `ProviderService`（流式重载对齐）

包：`com.sableos.core.provider`

```java
package com.sableos.core.provider;

import com.sableos.core.profile.Profile;
import java.util.function.Consumer;

public interface ProviderService {

  ProviderResponse chat(String sessionId, Profile profile, ProviderRequest request);

  /**
   * 支持正文增量的流式调用（与 018 协同）。
   *
   * <p>默认实现委派给同步 {@link #chat}：当响应正文非空时一次性回调 {@code onTextDelta}，
   * 绝不把整段正文拆成模拟增量。支持流式的实现（如 OpenAI 兼容端点）收到分片即刻回调，
   * 结束后返回聚合的完整 {@link ProviderResponse}（含 toolCalls、三态 Usage 与 FinishReason）。
   */
  default ProviderResponse chatStream(
      String sessionId,
      Profile profile,
      ProviderRequest request,
      Consumer<String> onTextDelta) {
    ProviderResponse response = chat(sessionId, profile, request);
    if (onTextDelta != null && response.content() != null && !response.content().isEmpty()) {
      onTextDelta.accept(response.content());
    }
    return response;
  }
}
```

## 8. `LlmCallAuditor`（审计扩展，向后兼容）

包：`com.sableos.core.provider`

```java
package com.sableos.core.provider;

public interface LlmCallAuditor {

  /** 既有 7 参签名（保留以兼容既有单测与 16 节契约）。 */
  void record(
      String sessionId,
      String provider,
      String model,
      Usage usage,
      boolean success,
      String errorMessage,
      long durationMs);

  /**
   * 020 扩展签名：落库缓存三态用量（经 Usage 携带）与归一化 FinishReason。
   * 与 018 的 runId / attemptIndex（以及 032 的 failureCategory / recoveryAction）协同兼容：
   * 若 018 已提供带 runId/attemptIndex 的重载，本实现从 RunContext 或扩展参数一并落库。
   */
  default void record(
      String sessionId,
      String provider,
      String model,
      Usage usage,
      FinishReason finishReason,
      boolean success,
      String errorMessage,
      long durationMs) {
    record(sessionId, provider, model, usage, success, errorMessage, durationMs);
  }
}
```

**审计编排不变量（与 16 节一致）**：
- 失败路径：先落 `llm_calls(success=false, usage=null, finish_reason=ERROR)`，再抛 `ProviderFailureException`；审计写库异常通过 `addSuppressed` 挂载，绝不遮蔽原异常。
- 成功路径：写 `llm_calls(success=true, prompt/completion/total/cache_read/cache_write/finish_reason)`，写库异常仅净化后记 `ERROR` 日志（fail-open），不改变业务返回值。
- 路由未命中（`ProviderNotFoundException`）与前置能力拦截（`ModelCapabilityViolationException`）均未触发模型调用，上游请求数为 0，不写 `llm_calls`。

## 9. `SessionMessage` & `Session` 兼容契约

包：`com.sableos.core.session`

```java
// SessionMessage（在既有 5 参末尾追加可选 toolCallId）
public record SessionMessage(
    MessageRole role,
    String content,
    List<ToolCallRequest> toolCalls,
    String toolName,
    Boolean success,
    String toolCallId) {

  /** 兼容旧 5 参构造器（toolCallId = null）。 */
  public SessionMessage(
      MessageRole role,
      String content,
      List<ToolCallRequest> toolCalls,
      String toolName,
      Boolean success) {
    this(role, content, toolCalls, toolName, success, null);
  }

  public static SessionMessage user(String content) { ... }

  public static SessionMessage assistant(ProviderResponse response) { ... }

  /** 旧工厂保留（toolCallId = null）。 */
  public static SessionMessage tool(String toolName, ToolResult result) {
    return tool(null, toolName, result);
  }

  /** 020 起 ReActLoop 使用的新工厂，显式保存 call.id()。 */
  public static SessionMessage tool(String toolCallId, String toolName, ToolResult result) { ... }
}
```

- `Session` 同步新增 `public void appendToolResult(String toolCallId, String toolName, ToolResult result)`，既有两参 `appendToolResult(String toolName, ToolResult result)` 委派传入 `null`。
- `ReActLoop` 执行每个 `ToolCallRequest call` 后调用 `session.appendToolResult(call.id(), call.name(), result)`，单次调度语义不变（宪法 II & III）。
