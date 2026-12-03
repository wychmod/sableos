package com.sableos.core.react;

import com.sableos.core.profile.Profile;
import com.sableos.core.prompt.PromptBuilder;
import com.sableos.core.provider.ProviderRequest;
import com.sableos.core.provider.ProviderResponse;
import com.sableos.core.provider.ProviderService;
import com.sableos.core.provider.ToolCallRequest;
import com.sableos.core.run.RunContext;
import com.sableos.core.run.RunEventType;
import com.sableos.core.session.Session;
import com.sableos.core.tool.ToolExecutor;
import com.sableos.core.tool.ToolResult;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 自实现的 ReAct 循环引擎（宪法原则 II）：反复「组装上下文 → 调 Provider → 判断有无工具调用」，有则逐个执行并回填，无则以该轮
 * 输出收尾；转满最大轮数强制收尾并返回固定终止文案。
 *
 * <p>迭代上限取 {@code profile.settings().maxIterations()}（默认 10）；工具调用的执行权唯一在 {@link ToolExecutor}；本循环不做
 * 上下文压缩（仅靠 {@code PromptBuilder} 的「最近 N 条」截断）、不做并行工具调用、不做流式输出。
 *
 * <p>循环本身不开链路作用域、无 {@code synchronized}（阻塞调用不得进锁，AGENTS.md §5.2）；traceId 由 {@code AgentService}
 * 或更外层入口统一开。
 */
public final class ReActLoop {

  /** 转满最大轮数后的固定终止文案（FR-004；不拼接最后一条模型输出，research D-14）。 */
  static final String MAX_ITERATIONS_REPLY = "达到最大轮数，已停止";

  private static final Logger LOG = LoggerFactory.getLogger(ReActLoop.class);

  private final ProviderService providerService;
  private final PromptBuilder promptBuilder;
  private final ToolExecutor toolExecutor;

  public ReActLoop(
      ProviderService providerService, PromptBuilder promptBuilder, ToolExecutor toolExecutor) {
    this.providerService = providerService;
    this.promptBuilder = promptBuilder;
    this.toolExecutor = toolExecutor;
  }

  /**
   * 跑一轮完整的处理。
   *
   * @param session 本次会话（每轮响应与工具结果就地累积进它）
   * @param userMessage 本条用户消息（进入循环前先 append 进会话）
   * @param profile 本次处理的 Agent 运行配置（提供迭代上限）
   * @return 最终答复文本，或转满上限的固定终止文案
   */
  public String run(Session session, String userMessage, Profile profile) {
    session.appendUserMessage(userMessage);
    int maxIterations = profile.settings().maxIterations();
    for (int i = 0; i < maxIterations; i++) {
      checkpoint();
      int turn = i + 1;
      ProviderRequest request = promptBuilder.build(session, profile);
      ProviderResponse response =
          providerService.chatStream(
              session.id(),
              profile,
              request,
              (text, streaming) -> emitText(turn, text, streaming),
              token());
      session.appendAssistantMessage(response);
      if (response.toolCalls().isEmpty()) {
        LOG.info("ReAct 收尾：profile={} 第 {} 轮无工具调用", safe(profile.name()), turn);
        return (response.content() == null) ? "" : response.content();
      }
      LOG.info(
          "ReAct 轮次：profile={} 第 {} 轮请求 {} 个工具",
          safe(profile.name()),
          turn,
          response.toolCalls().size());
      int index = 0;
      for (ToolCallRequest call : response.toolCalls()) {
        checkpoint();
        RunContext turnContext = RunContext.current();
        if (turnContext != null) {
          turnContext.turn(turn);
        }
        ToolCallRequest identified = identify(call, turn, index);
        index++;
        ToolResult result = toolExecutor.execute(session.id(), identified);
        session.appendToolResult(identified.name(), result);
      }
    }
    LOG.warn("ReAct 转满最大轮数强制收尾：profile={} 上限={}", safe(profile.name()), maxIterations);
    return MAX_ITERATIONS_REPLY;
  }

  /** CRLF 净化：Agent 名来自受信工作区文件，但仍按 AGENTS §5.3 的形态处理（Shape 固定，findsecbugs 只认 replaceAll 字面量）。 */
  private static String safe(String value) {
    return (value == null) ? null : value.replaceAll("[\r\n]", "_");
  }

  private static void checkpoint() {
    RunContext context = RunContext.current();
    if (context != null && context.cancellationToken() != null) {
      context.cancellationToken().throwIfCancelled();
    }
  }

  private static com.sableos.core.run.CancellationToken token() {
    RunContext context = RunContext.current();
    return context == null ? null : context.cancellationToken();
  }

  private static void emitText(int turn, String text, boolean streaming) {
    RunContext context = RunContext.current();
    if (context == null || context.eventSink() == null || text == null || text.isEmpty()) {
      return;
    }
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("text", text);
    payload.put("turn", turn);
    payload.put("streaming", streaming);
    context.eventSink().emit(RunEventType.TEXT_DELTA, payload);
  }

  private static ToolCallRequest identify(ToolCallRequest call, int turn, int index) {
    if (call.id() != null && !call.id().isBlank()) {
      return call;
    }
    String runId = RunContext.currentRunId();
    String prefix = (runId == null || runId.isBlank()) ? "local" : runId;
    return new ToolCallRequest(
        "call-" + prefix + "-" + turn + "-" + index, call.name(), call.argumentsJson());
  }
}
