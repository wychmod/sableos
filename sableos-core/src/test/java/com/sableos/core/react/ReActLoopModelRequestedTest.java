package com.sableos.core.react;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

import com.sableos.core.profile.Profile;
import com.sableos.core.prompt.BudgetExceededException;
import com.sableos.core.prompt.PromptBuildResult;
import com.sableos.core.prompt.PromptBuilder;
import com.sableos.core.provider.ProviderRequest;
import com.sableos.core.provider.ProviderResponse;
import com.sableos.core.provider.ProviderService;
import com.sableos.core.provider.StreamDeltaConsumer;
import com.sableos.core.provider.ToolCallRequest;
import com.sableos.core.run.CancellationToken;
import com.sableos.core.run.RunContext;
import com.sableos.core.run.RunEvent;
import com.sableos.core.run.RunEventSink;
import com.sableos.core.run.RunEventType;
import com.sableos.core.run.RunMode;
import com.sableos.core.session.Session;
import com.sableos.core.tool.ToolExecutor;
import com.sableos.core.tool.ToolResult;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/**
 * 041 US1：{@code MODEL_REQUESTED} 的发布时机。
 *
 * <p>这个事件存在的唯一理由是「首段文本还没到」的窗口：它必须早于本轮任何 {@code TEXT_DELTA}，
 * 并且只在真正发起模型调用前发出——预算超限（零调用）时先宣告「正在请求模型」再失败会误导用户。
 */
@ExtendWith(MockitoExtension.class)
class ReActLoopModelRequestedTest {

  private static final String SESSION_ID = "s-1";
  private static final ProviderRequest ASSEMBLED = new ProviderRequest("assembled", List.of());
  private static final PromptBuildResult ASSEMBLED_RESULT =
      new PromptBuildResult(ASSEMBLED, null, 42, List.of(), null);

  @Mock PromptBuilder promptBuilder;

  @Mock ToolExecutor toolExecutor;

  @BeforeEach
  void stubPromptBuilder() {
    lenient().when(promptBuilder.buildWithBudget(any(), any())).thenReturn(ASSEMBLED_RESULT);
  }

  @Test
  @DisplayName("流式 Provider：请求前发 MODEL_REQUESTED，且早于本轮 TEXT_DELTA")
  void emitsBeforeFirstDelta() {
    List<RunEventType> emitted = new ArrayList<>();
    StreamingProvider provider = new StreamingProvider("流式答复");

    try (RunContext.Scope ignored = RunContext.open(context(emitted))) {
      new ReActLoop(provider, promptBuilder, toolExecutor)
          .runWithReason(session(), "你好", profile());
    }

    assertThat(emitted).containsExactly(RunEventType.MODEL_REQUESTED, RunEventType.TEXT_DELTA);
  }

  @Test
  @DisplayName("非流式 Provider（默认 chatStream 整段交付）同样在正文前发一条")
  void emitsForNonStreamingProvider() {
    List<RunEventType> emitted = new ArrayList<>();
    SyncProvider provider = new SyncProvider("同步答复");

    try (RunContext.Scope ignored = RunContext.open(context(emitted))) {
      new ReActLoop(provider, promptBuilder, toolExecutor)
          .runWithReason(session(), "你好", profile());
    }

    assertThat(emitted).containsExactly(RunEventType.MODEL_REQUESTED, RunEventType.TEXT_DELTA);
  }

  @Test
  @DisplayName("多轮：每轮模型调用前各发一条，顺序与轮次一致")
  void emitsOncePerTurn() {
    List<RunEventType> emitted = new ArrayList<>();
    TwoTurnProvider provider = new TwoTurnProvider();

    try (RunContext.Scope ignored = RunContext.open(context(emitted))) {
      when(toolExecutor.execute(any(), any())).thenReturn(ToolResult.success("ok"));
      new ReActLoop(provider, promptBuilder, toolExecutor).runWithReason(session(), "q", profile());
    }

    assertThat(emitted.stream().filter(type -> type == RunEventType.MODEL_REQUESTED).toList())
        .hasSize(2);
    assertThat(emitted.get(0)).isEqualTo(RunEventType.MODEL_REQUESTED);
  }

  @Test
  @DisplayName("上下文超预算（零模型调用）时零 MODEL_REQUESTED")
  void budgetFailureEmitsNothing() {
    List<RunEventType> emitted = new ArrayList<>();
    when(promptBuilder.buildWithBudget(any(), any()))
        .thenThrow(new BudgetExceededException(null, List.of(), "上下文超预算"));
    StreamingProvider provider = new StreamingProvider("不该用到");

    try (RunContext.Scope ignored = RunContext.open(context(emitted))) {
      assertThatThrownBy(
              () ->
                  new ReActLoop(provider, promptBuilder, toolExecutor)
                      .runWithReason(session(), "你好", profile()))
          .isInstanceOf(BudgetExceededException.class);
    }

    assertThat(emitted).isEmpty();
    assertThat(provider.calls()).isZero();
  }

  @Test
  @DisplayName("无运行上下文时静默跳过，不抛错也不影响答复")
  void skipsWithoutContext() {
    StreamingProvider provider = new StreamingProvider("答复");

    String reply =
        new ReActLoop(provider, promptBuilder, toolExecutor).run(session(), "你好", profile());

    assertThat(reply).isEqualTo("答复");
  }

  @Test
  @DisplayName("负载只带 turn，不带模型 / provider 细节")
  void payloadCarriesOnlyTurn() {
    List<RunEvent> events = new ArrayList<>();
    RunEventSink sink =
        (type, payload) -> {
          events.add(
              new RunEvent(
                  "e-" + events.size(),
                  "run-1",
                  SESSION_ID,
                  "trace",
                  events.size() + 1,
                  type,
                  Instant.now(),
                  payload));
          return null;
        };
    RunContext context =
        new RunContext(
            "run-1",
            null,
            SESSION_ID,
            "web_stream",
            RunMode.NORMAL,
            Instant.now().plusSeconds(60),
            new CancellationToken(),
            sink);

    try (RunContext.Scope ignored = RunContext.open(context)) {
      new ReActLoop(new StreamingProvider("x"), promptBuilder, toolExecutor)
          .runWithReason(session(), "你好", profile());
    }

    RunEvent requested =
        events.stream()
            .filter(event -> event.type() == RunEventType.MODEL_REQUESTED)
            .findFirst()
            .orElseThrow();
    assertThat(requested.payload()).containsOnlyKeys("turn").containsEntry("turn", 1);
  }

  private static RunContext context(List<RunEventType> emitted) {
    RunEventSink sink =
        (type, payload) -> {
          emitted.add(type);
          return null;
        };
    return new RunContext(
        "run-1",
        null,
        SESSION_ID,
        "web_stream",
        RunMode.NORMAL,
        Instant.now().plusSeconds(60),
        new CancellationToken(),
        sink);
  }

  private static Profile profile() {
    return new Profile(
        "ops-agent",
        "测试 Agent",
        new Profile.Identity("ops-agent", "你是运维助手。"),
        new Profile.ProviderRef("deepseek", "deepseek-chat", null),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        new Profile.Settings(null, null));
  }

  private static Session session() {
    return new Session(SESSION_ID, "ops-agent", "cli", "u-1");
  }

  /** 真流式：回调一次增量，用于验证事件早于正文。 */
  private static final class StreamingProvider implements ProviderService {

    private final String content;
    private int calls;

    private StreamingProvider(String content) {
      this.content = content;
    }

    @Override
    public ProviderResponse chat(String sessionId, Profile profile, ProviderRequest request) {
      throw new UnsupportedOperationException("本用例只走流式入口");
    }

    @Override
    public ProviderResponse chatStream(
        String sessionId,
        Profile profile,
        ProviderRequest request,
        StreamDeltaConsumer deltaConsumer,
        CancellationToken cancellationToken) {
      calls++;
      if (deltaConsumer != null) {
        deltaConsumer.onTextDelta(content, true);
      }
      return new ProviderResponse(content, List.of(), null);
    }

    private int calls() {
      return calls;
    }
  }

  /** 非流式：不重写 chatStream，走接口默认实现（整段交付）。 */
  private static final class SyncProvider implements ProviderService {

    private final String content;

    private SyncProvider(String content) {
      this.content = content;
    }

    @Override
    public ProviderResponse chat(String sessionId, Profile profile, ProviderRequest request) {
      return new ProviderResponse(content, List.of(), null);
    }
  }

  /** 第一轮要一个工具，第二轮收尾。 */
  private static final class TwoTurnProvider implements ProviderService {

    private int turn;

    @Override
    public ProviderResponse chat(String sessionId, Profile profile, ProviderRequest request) {
      if (turn++ == 0) {
        return new ProviderResponse(
            null, List.of(new ToolCallRequest("c-1", "http_get", "{}")), null);
      }
      return new ProviderResponse("答完了", List.of(), null);
    }
  }
}
