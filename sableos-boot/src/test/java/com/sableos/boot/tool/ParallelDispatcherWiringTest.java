package com.sableos.boot.tool;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.sableos.core.profile.Profile;
import com.sableos.core.prompt.PromptBuildResult;
import com.sableos.core.prompt.PromptBuilder;
import com.sableos.core.provider.ProviderRequest;
import com.sableos.core.provider.ProviderResponse;
import com.sableos.core.provider.ProviderService;
import com.sableos.core.provider.ToolCallRequest;
import com.sableos.core.react.ReActLoop;
import com.sableos.core.run.CancellationToken;
import com.sableos.core.run.RunContext;
import com.sableos.core.session.MessageRole;
import com.sableos.core.session.Session;
import com.sableos.core.session.SessionMessage;
import com.sableos.core.tool.ParallelToolDispatcher;
import com.sableos.core.tool.SableTool;
import com.sableos.core.tool.ToolCatalog;
import com.sableos.core.tool.ToolExecutionAttributes;
import com.sableos.core.tool.ToolExecutor;
import com.sableos.core.tool.ToolInvocationAuditor;
import com.sableos.core.tool.ToolResult;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/**
 * 021 TC-021-03：{@code ReActLoop} 经真实 {@link ParallelToolDispatcher} 执行本轮工具，并按原请求顺序带 {@code
 * tool_call_id} 精确回填进会话（020 原生消息配对）；运行取消后不得再发起下一轮模型调用，余下调用零启动。
 */
@ExtendWith(MockitoExtension.class)
class ParallelDispatcherWiringTest {

  @Mock PromptBuilder promptBuilder;
  @Mock ProviderService providerService;

  private final RecordingAuditor auditor = new RecordingAuditor();
  private final Catalog catalog = new Catalog();

  @Test
  @DisplayName("调度结果按原序回填 toolCallId 与结果，随后发起下一轮模型")
  void dispatcherResultsBackfilledInOriginalOrder() {
    stubPrompt();
    catalog.register(
        new EchoTool("read_1", ToolExecutionAttributes.READ_ONLY_PARALLEL, "r1", null));
    catalog.register(new EchoTool("write_2", ToolExecutionAttributes.WRITE_SERIAL, "r2", null));
    Session session = new Session("s-1", "ops", "cli", "u-1");
    List<ToolCallRequest> calls =
        List.of(
            new ToolCallRequest("c-1", "read_1", "{}"),
            new ToolCallRequest("c-2", "write_2", "{}"));
    when(providerService.chatStream(
            anyString(), any(), any(), any(), nullable(CancellationToken.class)))
        .thenReturn(new ProviderResponse("", calls, null))
        .thenReturn(new ProviderResponse("完成", List.of(), null));

    String reply = loop().run(session, "开始", profile());

    assertThat(reply).isEqualTo("完成");
    List<SessionMessage> toolMessages =
        session.messages().stream().filter(message -> message.role() == MessageRole.TOOL).toList();
    assertThat(toolMessages).hasSize(2);
    assertThat(toolMessages.get(0).toolCallId()).isEqualTo("c-1");
    assertThat(toolMessages.get(0).content()).isEqualTo("r1");
    assertThat(toolMessages.get(1).toolCallId()).isEqualTo("c-2");
    assertThat(toolMessages.get(1).content()).isEqualTo("r2");
    assertThat(auditor.executedTools).containsExactly("read_1", "write_2");
  }

  @Test
  @DisplayName("运行取消：第一个工具执行中取消令牌，后续调用零启动且不再发起下一轮模型")
  void cancellationStopsRemainingCallsAndNextTurn() {
    stubPrompt();
    CancellationToken token = new CancellationToken();
    // w_1 执行时触发取消：派发器在下一步前检查门禁 → w_2 / w_3 绝不启动。
    catalog.register(
        new EchoTool(
            "w_1",
            ToolExecutionAttributes.WRITE_SERIAL,
            "r1",
            () -> token.cancel(CancellationToken.Cause.USER_CANCELLED)));
    catalog.register(new EchoTool("w_2", ToolExecutionAttributes.WRITE_SERIAL, "r2", null));
    catalog.register(new EchoTool("w_3", ToolExecutionAttributes.WRITE_SERIAL, "r3", null));
    Session session = new Session("s-2", "ops", "cli", "u-1");
    List<ToolCallRequest> calls =
        List.of(
            new ToolCallRequest("c-1", "w_1", "{}"),
            new ToolCallRequest("c-2", "w_2", "{}"),
            new ToolCallRequest("c-3", "w_3", "{}"));
    when(providerService.chatStream(
            anyString(), any(), any(), any(), nullable(CancellationToken.class)))
        .thenReturn(new ProviderResponse("", calls, null));

    RunContext run = new RunContext("run-1", null, "s-2", "cli", null, null, token, null);
    String reply;
    try (RunContext.Scope ignored = RunContext.open(run)) {
      reply = loop().run(session, "开始", profile());
    }

    assertThat(reply).isEmpty();
    verify(providerService, times(1))
        .chatStream(anyString(), any(), any(), any(), nullable(CancellationToken.class));
    assertThat(auditor.executedTools).containsExactly("w_1");
    assertThat(session.messages().stream().filter(m -> m.role() == MessageRole.TOOL)).hasSize(1);
  }

  @Test
  @DisplayName("截止时间在最后一个工具步骤执行期间到达：不再发起下一轮模型并标记 TIMED_OUT")
  void deadlineDuringLastToolStepStopsNextTurn() {
    stubPrompt();
    MutableClock clock = new MutableClock(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC);
    catalog.register(
        new EchoTool(
            "w_slow",
            ToolExecutionAttributes.WRITE_SERIAL,
            "r1",
            () -> clock.advance(Duration.ofSeconds(11))));
    Session session = new Session("s-3", "ops", "cli", "u-1");
    List<ToolCallRequest> calls = List.of(new ToolCallRequest("c-1", "w_slow", "{}"));
    when(providerService.chatStream(
            anyString(), any(), any(), any(), nullable(CancellationToken.class)))
        .thenReturn(new ProviderResponse("", calls, null));

    CancellationToken token = new CancellationToken();
    RunContext run =
        new RunContext(
            "run-3", null, "s-3", "cli", null, clock.instant().plusSeconds(10), token, null);
    String reply;
    try (RunContext.Scope ignored = RunContext.open(run)) {
      reply = loop(clock).run(session, "开始", profile());
    }

    assertThat(reply).isEmpty();
    assertThat(token.isCancelled()).isTrue();
    assertThat(token.cause()).isEqualTo(CancellationToken.Cause.TIMED_OUT);
    verify(providerService, times(1))
        .chatStream(anyString(), any(), any(), any(), nullable(CancellationToken.class));
    assertThat(session.messages().stream().filter(m -> m.role() == MessageRole.TOOL)).hasSize(1);
  }

  /** 可推进时钟：让「截止时间恰好落在最后一个工具 step 执行期间」成为确定性场景。 */
  private static final class MutableClock extends Clock {

    private final AtomicReference<Instant> now;
    private final ZoneId zone;

    private MutableClock(Instant start, ZoneId zone) {
      this.now = new AtomicReference<>(start);
      this.zone = zone;
    }

    private void advance(Duration duration) {
      now.updateAndGet(value -> value.plus(duration));
    }

    @Override
    public ZoneId getZone() {
      return zone;
    }

    @Override
    public Clock withZone(ZoneId newZone) {
      return new MutableClock(now.get(), newZone);
    }

    @Override
    public Instant instant() {
      return now.get();
    }
  }

  /** 真实执行器 + 真实调度器（无桩），验证循环接线与门禁收尾。 */
  private ReActLoop loop() {
    return loop(Clock.systemUTC());
  }

  private ReActLoop loop(Clock clock) {
    ToolExecutor executor = new ToolExecutor(catalog, auditor);
    ParallelToolDispatcher dispatcher = new ParallelToolDispatcher(executor, catalog, 2, clock);
    return new ReActLoop(providerService, promptBuilder, executor, dispatcher);
  }

  private void stubPrompt() {
    when(promptBuilder.buildWithBudget(any(), any()))
        .thenReturn(
            new PromptBuildResult(
                new ProviderRequest("assembled", List.of()), null, 10, List.of(), null));
  }

  private static Profile profile() {
    return new Profile(
        "ops",
        null,
        null,
        new Profile.ProviderRef("deepseek", "deepseek-chat", null),
        List.of("read_1", "write_2", "w_1", "w_2", "w_3"),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        new Profile.Settings(2, 20));
  }

  private static final class RecordingAuditor implements ToolInvocationAuditor {

    private final List<String> executedTools = new ArrayList<>();

    @Override
    public void record(
        String sessionId,
        String toolName,
        String inputJson,
        String resultJson,
        boolean success,
        String errorMessage,
        long durationMs) {
      executedTools.add(toolName);
    }
  }

  private static final class Catalog implements ToolCatalog {

    private final List<SableTool> tools = new ArrayList<>();

    void register(SableTool tool) {
      tools.add(tool);
    }

    @Override
    public List<SableTool> toolsFor(Profile profile) {
      return List.copyOf(tools);
    }

    @Override
    public SableTool find(String name) {
      return tools.stream().filter(tool -> tool.getName().equals(name)).findFirst().orElse(null);
    }
  }

  private static final class EchoTool implements SableTool {

    private final String name;
    private final ToolExecutionAttributes attributes;
    private final String output;
    private final Runnable sideEffect;

    private EchoTool(
        String name, ToolExecutionAttributes attributes, String output, Runnable sideEffect) {
      this.name = name;
      this.attributes = attributes;
      this.output = output;
      this.sideEffect = sideEffect;
    }

    @Override
    public String getName() {
      return name;
    }

    @Override
    public String getDescription() {
      return name;
    }

    @Override
    public String getInputSchema() {
      return "{\"type\":\"object\"}";
    }

    @Override
    public ToolExecutionAttributes executionAttributes() {
      return attributes;
    }

    @Override
    public ToolResult execute(JsonNode input) {
      if (sideEffect != null) {
        sideEffect.run();
      }
      return ToolResult.success(output);
    }
  }
}
