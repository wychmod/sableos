package com.sableos.provider;

import com.alibaba.cloud.ai.dashscope.chat.DashScopeChatOptions;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sableos.core.profile.Profile;
import com.sableos.core.provider.LlmCallAuditEntry;
import com.sableos.core.provider.LlmCallAuditor;
import com.sableos.core.provider.ProviderFailureException;
import com.sableos.core.provider.ProviderRequest;
import com.sableos.core.provider.ProviderResponse;
import com.sableos.core.provider.ProviderService;
import com.sableos.core.provider.StreamDeltaConsumer;
import com.sableos.core.provider.ToolCallRequest;
import com.sableos.core.provider.Usage;
import com.sableos.core.run.CancellationToken;
import com.sableos.core.run.RunCancelledException;
import com.sableos.core.run.RunContext;
import com.sableos.core.run.RunTimedOutException;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.tool.ToolCallback;

/**
 * ProviderService 的 Spring AI 实现：显式路由 → 工具翻译（只翻译不执行）→ 单次调用 → 审计（成败两态）→ 原样返回。
 *
 * <p>审计编排：失败路径先落 {@code success=false} 再抛异常（审计写失败不遮蔽原异常，addSuppressed）； 成功路径
 * fail-open（审计写失败仅记日志，不改变业务结果）。
 *
 * <p>26 节起，模型调用失败统一包装为 core 的 {@link ProviderFailureException}：Web 层据此映射 503，同时保留原异常作为 {@code
 * cause} 供日志排查；对外的通用话术由 Web 层决定，本层不假定。
 */
public class SpringAiProviderServiceImpl implements ProviderService {

  private static final Logger LOG = LoggerFactory.getLogger(SpringAiProviderServiceImpl.class);
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final int HTTP_ERROR_STATUS = 400;

  private final Map<String, ChatModel> models;
  private final ProvidersProperties properties;
  private final ToolSchemaAdapter toolSchemaAdapter;
  private final LlmCallAuditor auditor;

  public SpringAiProviderServiceImpl(
      Map<String, ChatModel> models,
      ProvidersProperties properties,
      ToolSchemaAdapter toolSchemaAdapter,
      LlmCallAuditor auditor) {
    this.models = Map.copyOf(models);
    this.properties = properties;
    this.toolSchemaAdapter = toolSchemaAdapter;
    this.auditor = auditor;
  }

  @Override
  public ProviderResponse chat(String sessionId, Profile profile, ProviderRequest request) {
    Profile.ProviderRef ref = profile.provider();
    ChatModel model = models.get(ref.name());
    if (model == null) {
      throw new ProviderNotFoundException(ref.name());
    }

    long startedAtNanos = System.nanoTime();
    List<ToolCallback> tools = toolSchemaAdapter.toSpringAiTools(request.availableTools());
    ChatOptions options = buildOptions(ref, tools);

    ChatResponse response;
    try {
      response = model.call(new Prompt(List.of(new UserMessage(request.content())), options));
    } catch (RuntimeException callError) {
      long durationMs = elapsedMs(startedAtNanos);
      try {
        auditor.record(
            sessionId, ref.name(), ref.model(), null, false, callError.getMessage(), durationMs);
      } catch (RuntimeException auditError) {
        LOG.error(
            "失败路径审计写入失败：sessionId={} error={}", safe(sessionId), safe(auditError.getMessage()));
        callError.addSuppressed(auditError);
      }
      // 包装而非原样上抛：Web 层不能依赖 provider 模块，core 异常是唯一可跨模块识别的 503 信号
      throw new ProviderFailureException("模型提供方调用失败: " + callError.getMessage(), callError);
    }

    long durationMs = elapsedMs(startedAtNanos);
    Usage usage = mapUsage(response);
    try {
      auditor.record(sessionId, ref.name(), ref.model(), usage, true, null, durationMs);
    } catch (RuntimeException auditError) {
      LOG.error(
          "成功路径审计写入失败（fail-open，不影响业务结果）：sessionId={} error={}",
          safe(sessionId),
          safe(auditError.getMessage()));
    }
    return mapResponse(response, usage);
  }

  @Override
  public ProviderResponse chatStream(
      String sessionId,
      Profile profile,
      ProviderRequest request,
      StreamDeltaConsumer deltaConsumer,
      CancellationToken cancellationToken) {
    if (cancellationToken != null) {
      cancellationToken.throwIfCancelled();
    }
    Profile.ProviderRef ref = profile.provider();
    if (!ProvidersProperties.TYPE_OPENAI.equals(providerType(ref.name()))) {
      return ProviderService.super.chatStream(
          sessionId, profile, request, deltaConsumer, cancellationToken);
    }
    ChatModel model = models.get(ref.name());
    if (model == null) {
      throw new ProviderNotFoundException(ref.name());
    }
    if (!(model instanceof OpenAiChatModel)) {
      return ProviderService.super.chatStream(
          sessionId, profile, request, deltaConsumer, cancellationToken);
    }
    return streamOpenAi(sessionId, ref, request, deltaConsumer, cancellationToken);
  }

  /**
   * 用 JDK {@code HttpClient} 读上游 SSE。Spring 6.2 的 {@code JdkClientHttpConnector} 走 {@code
   * BodyHandlers.ofPublisher()}，对分块 SSE 会在第一段之后报 chunked EOF，所以这里不经过 {@code model.stream}。
   */
  private ProviderResponse streamOpenAi(
      String sessionId,
      Profile.ProviderRef ref,
      ProviderRequest request,
      StreamDeltaConsumer deltaConsumer,
      CancellationToken cancellationToken) {
    long startedAtNanos = System.nanoTime();
    ProvidersProperties.Provider config = providerConfig(ref.name());
    String baseUrl = ProviderChatModelFactory.normalizeBaseUrl(config.baseUrl());
    List<ToolCallback> tools = toolSchemaAdapter.toSpringAiTools(request.availableTools());
    HttpRequest httpRequest =
        HttpRequest.newBuilder(URI.create(baseUrl + "/v1/chat/completions"))
            .version(HttpClient.Version.HTTP_1_1)
            .timeout(Duration.ofSeconds(120))
            .header("Authorization", "Bearer " + config.apiKey())
            .header("Content-Type", "application/json")
            .header("Accept", "text/event-stream")
            .POST(HttpRequest.BodyPublishers.ofString(streamBody(ref, request, tools)))
            .build();
    HttpClient client =
        HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(Duration.ofSeconds(10))
            .build();
    HttpResponse<InputStream> httpResponse;
    try {
      httpResponse = client.send(httpRequest, HttpResponse.BodyHandlers.ofInputStream());
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw cancelledOrTimedOut(cancellationToken);
    } catch (java.io.IOException ioError) {
      audit(sessionId, ref, null, false, ioError.getMessage(), startedAtNanos);
      throw new ProviderFailureException("模型提供方调用失败: " + ioError.getMessage(), ioError);
    }
    if (httpResponse.statusCode() >= HTTP_ERROR_STATUS) {
      String message = "HTTP " + httpResponse.statusCode();
      audit(sessionId, ref, null, false, message, startedAtNanos);
      throw new ProviderFailureException("模型提供方调用失败: " + message, null);
    }
    AutoCloseable cancelHook = null;
    if (cancellationToken != null) {
      cancelHook =
          cancellationToken.onCancel(
              () -> {
                try {
                  httpResponse.body().close();
                } catch (java.io.IOException ignored) {
                  // 关闭上游流即可让读取端退出
                }
              });
    }
    StringBuilder text = new StringBuilder();
    Map<Integer, AssistantMessage.ToolCall> toolCalls = new LinkedHashMap<>();
    Usage[] usage = new Usage[1];
    try (BufferedReader reader =
        new BufferedReader(new InputStreamReader(httpResponse.body(), StandardCharsets.UTF_8))) {
      readSse(reader, deltaConsumer, cancellationToken, text, toolCalls, usage);
    } catch (RunCancelledException | RunTimedOutException stopped) {
      audit(sessionId, ref, null, false, stopped.getMessage(), startedAtNanos);
      throw stopped;
    } catch (java.io.IOException ioError) {
      if (cancellationToken != null && cancellationToken.isCancelled()) {
        RuntimeException stopped = cancelledOrTimedOut(cancellationToken);
        audit(sessionId, ref, null, false, stopped.getMessage(), startedAtNanos);
        throw stopped;
      }
      audit(sessionId, ref, null, false, ioError.getMessage(), startedAtNanos);
      throw new ProviderFailureException("模型提供方调用失败: " + ioError.getMessage(), ioError);
    } finally {
      if (cancelHook != null) {
        try {
          cancelHook.close();
        } catch (Exception closeError) {
          LOG.debug("取消钩子关闭失败");
        }
      }
    }
    audit(sessionId, ref, usage[0], true, null, startedAtNanos);
    return new ProviderResponse(text.toString(), toToolCalls(toolCalls), usage[0]);
  }

  private static void readSse(
      BufferedReader reader,
      StreamDeltaConsumer deltaConsumer,
      CancellationToken cancellationToken,
      StringBuilder text,
      Map<Integer, AssistantMessage.ToolCall> toolCalls,
      Usage[] usage)
      throws java.io.IOException {
    String line;
    while ((line = reader.readLine()) != null) {
      if (cancellationToken != null) {
        cancellationToken.throwIfCancelled();
      }
      if (!line.startsWith("data:")) {
        continue;
      }
      String data = line.substring("data:".length()).trim();
      if ("[DONE]".equals(data)) {
        return;
      }
      JsonNode chunk = JSON.readTree(data);
      JsonNode choice =
          chunk.path("choices").isArray() && !chunk.path("choices").isEmpty()
              ? chunk.path("choices").get(0)
              : null;
      if (choice != null) {
        JsonNode delta = choice.path("delta");
        String piece = delta.path("content").asText("");
        if (!piece.isEmpty()) {
          text.append(piece);
          if (deltaConsumer != null) {
            deltaConsumer.onTextDelta(piece, true);
          }
        }
        mergeToolCallNodes(toolCalls, delta.path("tool_calls"));
      }
      usage[0] = usageFrom(chunk, usage[0]);
    }
  }

  private String streamBody(
      Profile.ProviderRef ref, ProviderRequest request, List<ToolCallback> tools) {
    ObjectNode root = JSON.createObjectNode();
    root.put("model", ref.model());
    root.put("stream", true);
    root.putObject("stream_options").put("include_usage", true);
    if (ref.temperature() != null) {
      root.put("temperature", ref.temperature());
    }
    ArrayNode messages = root.putArray("messages");
    messages.addObject().put("role", "user").put("content", request.content());
    if (!tools.isEmpty()) {
      ArrayNode toolNodes = root.putArray("tools");
      for (ToolCallback tool : tools) {
        ObjectNode function = toolNodes.addObject().put("type", "function").putObject("function");
        function.put("name", tool.getToolDefinition().name());
        function.put("description", tool.getToolDefinition().description());
        try {
          function.set("parameters", JSON.readTree(tool.getToolDefinition().inputSchema()));
        } catch (java.io.IOException ignored) {
          function.putObject("parameters").put("type", "object");
        }
      }
    }
    return root.toString();
  }

  private ProvidersProperties.Provider providerConfig(String name) {
    for (ProvidersProperties.Provider provider : properties.providers()) {
      if (provider.name().equals(name)) {
        return provider;
      }
    }
    throw new ProviderNotFoundException(name);
  }

  private static void mergeToolCallNodes(
      Map<Integer, AssistantMessage.ToolCall> merged, JsonNode calls) {
    if (calls == null || !calls.isArray()) {
      return;
    }
    for (JsonNode call : calls) {
      int index = call.path("index").asInt(merged.size());
      AssistantMessage.ToolCall existing = merged.get(index);
      JsonNode function = call.path("function");
      String id = textOrEmpty(call, "id");
      String name = textOrEmpty(function, "name");
      String arguments = textOrEmpty(function, "arguments");
      if (existing == null) {
        merged.put(index, new AssistantMessage.ToolCall(id, "function", name, arguments));
        continue;
      }
      merged.put(
          index,
          new AssistantMessage.ToolCall(
              firstText(id, existing.id()),
              firstText("function", existing.type()),
              firstText(name, existing.name()),
              mergeArguments(existing.arguments(), arguments)));
    }
  }

  private static String textOrEmpty(JsonNode node, String field) {
    if (node == null || node.isMissingNode() || !node.hasNonNull(field)) {
      return "";
    }
    return node.path(field).asText("");
  }

  private static Usage usageFrom(JsonNode chunk, Usage current) {
    JsonNode usage = chunk.path("usage");
    if (usage.isMissingNode() || usage.isNull()) {
      return current;
    }
    return new Usage(
        usage.path("prompt_tokens").isNumber() ? usage.path("prompt_tokens").asInt() : null,
        usage.path("completion_tokens").isNumber() ? usage.path("completion_tokens").asInt() : null,
        usage.path("total_tokens").isNumber() ? usage.path("total_tokens").asInt() : null);
  }

  private void audit(
      String sessionId,
      Profile.ProviderRef ref,
      Usage usage,
      boolean success,
      String errorMessage,
      long startedAtNanos) {
    long durationMs = elapsedMs(startedAtNanos);
    String runId = RunContext.currentRunId();
    try {
      auditor.record(
          new LlmCallAuditEntry(
              sessionId,
              runId,
              1,
              ref.name(),
              ref.model(),
              usage,
              success,
              errorMessage,
              durationMs));
    } catch (RuntimeException auditError) {
      if (!success) {
        LOG.error(
            "失败路径审计写入失败：sessionId={} error={}", safe(sessionId), safe(auditError.getMessage()));
      } else {
        LOG.error(
            "成功路径审计写入失败（fail-open，不影响业务结果）：sessionId={} error={}",
            safe(sessionId),
            safe(auditError.getMessage()));
      }
    }
  }

  private static String mergeArguments(String current, String incoming) {
    if (incoming == null || incoming.isEmpty()) {
      return current == null ? "" : current;
    }
    if (current == null || current.isEmpty() || incoming.startsWith(current)) {
      return incoming;
    }
    if (current.startsWith(incoming)) {
      return current;
    }
    return current + incoming;
  }

  private static String firstText(String preferred, String fallback) {
    if (preferred != null && !preferred.isBlank()) {
      return preferred;
    }
    return fallback == null ? "" : fallback;
  }

  private static List<ToolCallRequest> toToolCalls(Map<Integer, AssistantMessage.ToolCall> calls) {
    List<ToolCallRequest> requests = new ArrayList<>();
    int index = 0;
    String runId = RunContext.currentRunId();
    int turn = 1;
    RunContext context = RunContext.current();
    if (context != null) {
      turn = context.turn();
    }
    for (AssistantMessage.ToolCall call : calls.values()) {
      String id = call.id();
      if (id.isBlank()) {
        String prefix = runId == null ? "local" : runId;
        id = "call-" + prefix + "-" + turn + "-" + index;
      }
      requests.add(new ToolCallRequest(id, call.name(), call.arguments()));
      index++;
    }
    return requests;
  }

  private static RuntimeException cancelledOrTimedOut(CancellationToken token) {
    if (token != null && token.cause() == CancellationToken.Cause.TIMED_OUT) {
      return new RunTimedOutException("运行超过受理时限");
    }
    return new RunCancelledException("运行已取消");
  }

  private ChatOptions buildOptions(Profile.ProviderRef ref, List<ToolCallback> tools) {
    return buildOptions(ref, tools, false);
  }

  private ChatOptions buildOptions(
      Profile.ProviderRef ref, List<ToolCallback> tools, boolean stream) {
    if (ProvidersProperties.TYPE_DASHSCOPE.equals(providerType(ref.name()))) {
      DashScopeChatOptions.DashScopeChatOptionsBuilder builder =
          DashScopeChatOptions.builder()
              .withModel(ref.model())
              .withInternalToolExecutionEnabled(false);
      if (ref.temperature() != null) {
        builder.withTemperature(ref.temperature());
      }
      if (!tools.isEmpty()) {
        builder.withToolCallbacks(tools);
      }
      return builder.build();
    }
    OpenAiChatOptions.Builder builder =
        OpenAiChatOptions.builder().model(ref.model()).internalToolExecutionEnabled(false);
    if (stream) {
      builder.streamUsage(true);
    }
    if (ref.temperature() != null) {
      builder.temperature(ref.temperature());
    }
    if (!tools.isEmpty()) {
      builder.toolCallbacks(tools);
    }
    return builder.build();
  }

  private String providerType(String providerName) {
    for (ProvidersProperties.Provider provider : properties.providers()) {
      if (provider.name().equals(providerName)) {
        return provider.effectiveType();
      }
    }
    return ProvidersProperties.TYPE_OPENAI;
  }

  private static Usage mapUsage(ChatResponse response) {
    if (response == null) {
      return null;
    }
    org.springframework.ai.chat.metadata.Usage usage = response.getMetadata().getUsage();
    if (usage == null) {
      return null;
    }
    return new Usage(usage.getPromptTokens(), usage.getCompletionTokens(), usage.getTotalTokens());
  }

  private static ProviderResponse mapResponse(ChatResponse response, Usage usage) {
    AssistantMessage message = response.getResult().getOutput();
    List<ToolCallRequest> toolCalls =
        message.getToolCalls().stream()
            .map(
                toolCall ->
                    new ToolCallRequest(toolCall.id(), toolCall.name(), toolCall.arguments()))
            .toList();
    return new ProviderResponse(message.getText(), toolCalls, usage);
  }

  private static long elapsedMs(long startedAtNanos) {
    return (System.nanoTime() - startedAtNanos) / 1_000_000L;
  }

  /** CRLF 净化（保持 replaceAll 字面形态，findsecbugs 只认这种写法）。 */
  private static String safe(String value) {
    return (value == null) ? null : value.replaceAll("[\r\n]", "_");
  }
}
