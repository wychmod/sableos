package com.sableos.core.react;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

import com.sableos.core.profile.Profile;
import com.sableos.core.prompt.PromptBuildResult;
import com.sableos.core.prompt.PromptBuilder;
import com.sableos.core.provider.ProviderRequest;
import com.sableos.core.provider.ProviderResponse;
import com.sableos.core.provider.ProviderService;
import com.sableos.core.provider.ToolCallRequest;
import com.sableos.core.run.RunStopReason;
import com.sableos.core.session.Session;
import com.sableos.core.tool.ToolExecutor;
import com.sableos.core.tool.ToolResult;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/**
 * 035 US1：{@link ReActLoop} 的收尾判定。
 *
 * <p>最要紧的一条是「最后一轮恰好自然收尾仍算 {@link RunStopReason#NATURAL}」：轮数上限只描述 {@code maxIterations}
 * 次模型调用用完，不描述「第 N 轮是否还在请求工具」。把上限当成『第 N 轮一律判停』会让一次正常答复 在用户眼里变成「被轮数截断」。
 */
@ExtendWith(MockitoExtension.class)
class ReActLoopStopReasonTest {

  private static final String SESSION_ID = "s-1";
  private static final ProviderRequest ASSEMBLED = new ProviderRequest("assembled", List.of());
  private static final PromptBuildResult ASSEMBLED_RESULT =
      new PromptBuildResult(ASSEMBLED, null, 42, List.of(), null);

  @Mock PromptBuilder promptBuilder;

  @Mock ToolExecutor toolExecutor;

  @BeforeEach
  void stubPromptBuilder() {
    // 只对真正驱动循环的用例生效：纯构造器用例不经过 PromptBuilder，宽松桩避免"无必要桩"误报。
    lenient().when(promptBuilder.buildWithBudget(any(), any())).thenReturn(ASSEMBLED_RESULT);
  }

  private static Profile profile(Integer maxIterations) {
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
        new Profile.Settings(maxIterations, null));
  }

  private static Session session() {
    return new Session(SESSION_ID, "ops-agent", "cli", "u-1");
  }

  private static ProviderResponse reply(String content) {
    return new ProviderResponse(content, List.of(), null);
  }

  private static ProviderResponse wantsTools(ToolCallRequest... calls) {
    return new ProviderResponse(null, List.of(calls), null);
  }

  private ReActLoop loop(ProviderService provider) {
    return new ReActLoop(provider, promptBuilder, toolExecutor);
  }

  @Test
  @DisplayName("第一轮即无工具调用 → NATURAL")
  void stopsNaturallyWhenModelStopsRequestingTools() {
    ScriptedProvider provider = new ScriptedProvider(reply("最终答复"));

    ReActLoop.ReActOutcome.Finished finished =
        loop(provider).runWithReason(session(), "你好", profile(null));

    assertThat(finished.stopReason()).isEqualTo(RunStopReason.NATURAL);
    assertThat(finished.reply()).isEqualTo("最终答复");
    assertThat(finished.stopReason().terminalReason()).isEqualTo("COMPLETED");
  }

  @Test
  @DisplayName("最后一轮恰好给出回复且不请求工具 → NATURAL，不算 MAX_ITERATIONS")
  void naturalReplyOnFinalAllowedIterationIsNotTreatedAsMaxIterations() {
    // 上限 3：前两轮要求调工具，第 3 轮（最后一个允许的轮次）直接答复。
    ScriptedProvider provider =
        new ScriptedProvider(
            wantsTools(new ToolCallRequest("c-1", "http_get", "{}")),
            wantsTools(new ToolCallRequest("c-2", "http_get", "{}")),
            reply("第三次就答完了"));
    when(toolExecutor.execute(eq(SESSION_ID), any())).thenReturn(ToolResult.success("ok"));

    ReActLoop.ReActOutcome.Finished finished =
        loop(provider).runWithReason(session(), "q", profile(3));

    assertThat(provider.calls()).isEqualTo(3);
    assertThat(finished.reply()).isEqualTo("第三次就答完了");
    assertThat(finished.stopReason()).isEqualTo(RunStopReason.NATURAL);
    assertThat(finished.stopReason().terminalReason()).isEqualTo("COMPLETED");
  }

  @Test
  @DisplayName("用完最后一轮仍在请求工具 → MAX_ITERATIONS 与固定终止文案")
  void exhaustedFinalIterationStillRequestingToolsIsMaxIterations() {
    ScriptedProvider provider =
        new ScriptedProvider(wantsTools(new ToolCallRequest("c-1", "http_get", "{}")));
    when(toolExecutor.execute(eq(SESSION_ID), any())).thenReturn(ToolResult.success("ok"));

    ReActLoop.ReActOutcome.Finished finished =
        loop(provider).runWithReason(session(), "q", profile(2));

    assertThat(provider.calls()).isEqualTo(2);
    assertThat(finished.reply()).isEqualTo(ReActLoop.MAX_ITERATIONS_REPLY);
    assertThat(finished.stopReason()).isEqualTo(RunStopReason.MAX_ITERATIONS);
    assertThat(finished.stopReason().terminalReason()).isEqualTo("MAX_ITERATIONS");
  }

  @Test
  @DisplayName("兼容构造器默认 NATURAL，既有调用方不受影响")
  void legacyConstructorDefaultsToNatural() {
    ReActLoop.ReActOutcome.Finished finished = new ReActLoop.ReActOutcome.Finished("老调用方的答复");

    assertThat(finished.stopReason()).isEqualTo(RunStopReason.NATURAL);
    assertThat(finished.reply()).isEqualTo("老调用方的答复");
  }

  @Test
  @DisplayName("run() 的返回值仍是纯答复文本，行为与 035 之前一致")
  void runKeepsReturningReplyText() {
    ScriptedProvider provider = new ScriptedProvider(reply("答复"));

    assertThat(loop(provider).run(session(), "你好", profile(null))).isEqualTo("答复");
  }

  /** 按脚本依次返回响应；超出脚本后重复最后一条（配合「每轮都要求调工具」）。 */
  private static final class ScriptedProvider implements ProviderService {

    private final List<ProviderResponse> script;
    private int calls;

    private ScriptedProvider(ProviderResponse... responses) {
      this.script = List.of(responses);
    }

    @Override
    public ProviderResponse chat(String sessionId, Profile profile, ProviderRequest request) {
      ProviderResponse response = script.get(Math.min(calls, script.size() - 1));
      calls++;
      return response;
    }

    private int calls() {
      return calls;
    }
  }
}
