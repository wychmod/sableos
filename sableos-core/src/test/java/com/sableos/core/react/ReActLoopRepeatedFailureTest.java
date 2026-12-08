package com.sableos.core.react;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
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
import com.sableos.core.security.SensitiveDataSanitizer;
import com.sableos.core.session.MessageRole;
import com.sableos.core.session.Session;
import com.sableos.core.tool.ToolExecutor;
import com.sableos.core.tool.ToolResult;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/**
 * 035 US3：{@link ReActLoop} 上的「只读工具连续重复失败提前收尾」。
 *
 * <p>完整验收口径要求这些场景合起来才成立：同 {@code grep} 连续同类失败达到阈值即停且终态可回查最后一次失败、阈值前换搜索
 * 条件继续并重新计数、更换工具清零、中途一次成功清零、两个并发运行各自独立计数、默认关闭时行为与改动前一致。
 *
 * <p>并发独立性由「状态是方法局部变量」保证：本类用两个线程同时跑同一个 {@code ReActLoop} 实例（与容器里的单例同形），
 * 断言两者的停止/继续结论互不影响，而不只是断言「各有一个计数」。
 *
 * <p>只读性由 {@link ToolExecutor#isReadOnlyTool(String)} 判定（工具目录只由执行器持有），本类按用例桩该判定的返回值； 该判定自身的实现由
 * {@code ToolExecutorReadOnlyLookupTest} 覆盖。
 */
@ExtendWith(MockitoExtension.class)
class ReActLoopRepeatedFailureTest {

  private static final String SESSION_A = "s-a";
  private static final String SESSION_B = "s-b";
  private static final ProviderRequest ASSEMBLED = new ProviderRequest("assembled", List.of());
  private static final PromptBuildResult ASSEMBLED_RESULT =
      new PromptBuildResult(ASSEMBLED, null, 42, List.of(), null);

  @Mock PromptBuilder promptBuilder;

  @Mock ToolExecutor toolExecutor;

  @BeforeEach
  void stubPromptBuilder() {
    lenient().when(promptBuilder.buildWithBudget(any(), any())).thenReturn(ASSEMBLED_RESULT);
  }

  private void readOnlyTools(boolean readOnly) {
    lenient().when(toolExecutor.isReadOnlyTool(anyString())).thenReturn(readOnly);
  }

  @Test
  @DisplayName("同一 grep 连续同类失败达到阈值 → 提前停止，终态带最后一次调用的 ID 与脱敏摘要")
  void sameGrepFailingRepeatedlyStopsAtThreshold() {
    ScriptedProvider provider =
        new ScriptedProvider(
            wantsGrep("c-1", "TODO"), wantsGrep("c-2", "TODO"), wantsGrep("c-3", "TODO"));
    when(toolExecutor.execute(eq(SESSION_A), any())).thenReturn(failure("路径不存在: src/old"));
    readOnlyTools(true);
    Session session = session(SESSION_A);

    ReActLoop.ReActOutcome.Finished finished =
        loop(provider).runWithReason(session, "搜一下", profile(10, true, 3));

    assertThat(finished.stopReason()).isEqualTo(RunStopReason.REPEATED_FAILURE);
    assertThat(finished.stopReason().terminalReason()).isEqualTo("REPEATED_FAILURE");
    assertThat(finished.reply()).isEqualTo(ReActLoop.REPEATED_FAILURE_REPLY);
    assertThat(finished.detail()).contains("toolCallId=c-3").contains("tool=grep");
    assertThat(finished.detail()).contains("路径不存在");
    // 达到阈值当轮即止：不再发起第 4 轮模型调用。
    assertThat(provider.calls()).isEqualTo(3);
    // 三次失败结果都已回填会话（模型每轮都看得到失败），最后一次失败可回查。
    List<String> toolMessages =
        session.messages().stream()
            .filter(message -> message.role() == MessageRole.TOOL)
            .map(message -> message.content())
            .toList();
    assertThat(toolMessages).hasSize(3);
    assertThat(toolMessages).allMatch(content -> content.contains("路径不存在"));
  }

  @Test
  @DisplayName("阈值前换搜索条件 → 继续执行，计数从新条件重新开始")
  void changingSearchBeforeThresholdKeepsRunning() {
    ScriptedProvider provider =
        new ScriptedProvider(
            wantsGrep("c-1", "TODO"), wantsGrep("c-2", "FIXME"), wantsGrep("c-3", "FIXME"));
    when(toolExecutor.execute(eq(SESSION_A), any())).thenReturn(failure("路径不存在: src/old"));
    readOnlyTools(true);

    ReActLoop.ReActOutcome.Finished finished =
        loop(provider).runWithReason(session(SESSION_A), "搜一下", profile(3, true, 2));

    // 阈值 2：旧条件 1 次 + 新条件 2 次，恰好在新条件上触发；换条件本身没有让计数沿用旧条件的 1。
    assertThat(finished.stopReason()).isEqualTo(RunStopReason.REPEATED_FAILURE);
    assertThat(finished.detail()).contains("toolCallId=c-3");
    assertThat(provider.calls()).isEqualTo(3);
  }

  @Test
  @DisplayName("换条件后未再复现 → 自然收尾，不因旧条件失败被判重复")
  void changingConditionsOnlyOnceDoesNotStop() {
    ScriptedProvider provider =
        new ScriptedProvider(wantsGrep("c-1", "TODO"), wantsGrep("c-2", "FIXME"), reply("查完了"));
    when(toolExecutor.execute(eq(SESSION_A), any())).thenReturn(failure("路径不存在: src/old"));
    readOnlyTools(true);

    ReActLoop.ReActOutcome.Finished finished =
        loop(provider).runWithReason(session(SESSION_A), "搜一下", profile(5, true, 2));

    assertThat(finished.stopReason()).isEqualTo(RunStopReason.NATURAL);
    assertThat(finished.reply()).isEqualTo("查完了");
  }

  @Test
  @DisplayName("更换工具 → 计数重置")
  void switchingToolResetsCount() {
    ScriptedProvider provider =
        new ScriptedProvider(
            wants(new ToolCallRequest("c-1", "grep", args("TODO"))),
            wants(new ToolCallRequest("c-2", "glob", args("TODO"))),
            reply("结束"));
    when(toolExecutor.execute(eq(SESSION_A), any())).thenReturn(failure("路径不存在"));
    readOnlyTools(true);

    ReActLoop.ReActOutcome.Finished finished =
        loop(provider).runWithReason(session(SESSION_A), "q", profile(5, true, 2));

    assertThat(finished.stopReason()).isEqualTo(RunStopReason.NATURAL);
  }

  @Test
  @DisplayName("中途一次成功 → 计数清零，之后的单次失败不判重复")
  void successInTheMiddleResetsCount() {
    ScriptedProvider provider =
        new ScriptedProvider(
            wantsGrep("c-1", "TODO"),
            wantsGrep("c-2", "TODO"),
            wantsGrep("c-3", "TODO"),
            reply("查完了"));
    when(toolExecutor.execute(eq(SESSION_A), any()))
        .thenReturn(failure("路径不存在"))
        .thenReturn(ToolResult.success("命中了"))
        .thenReturn(failure("路径不存在"));
    readOnlyTools(true);

    ReActLoop.ReActOutcome.Finished finished =
        loop(provider).runWithReason(session(SESSION_A), "q", profile(5, true, 2));

    // 若成功没有清零，第 3 次失败会凑满阈值 2；清零后它只是新的一轮计数，模型得以继续并正常收尾。
    assertThat(finished.stopReason()).isEqualTo(RunStopReason.NATURAL);
    assertThat(finished.reply()).isEqualTo("查完了");
    assertThat(provider.calls()).isEqualTo(4);
  }

  @Test
  @DisplayName("默认关闭时行为与改动前完全一致：同一 grep 连续失败仍转满轮数")
  void disabledByDefaultKeepsLegacyBehaviour() {
    ScriptedProvider provider =
        new ScriptedProvider(wantsGrep("c-1", "TODO"), wantsGrep("c-2", "TODO"));
    when(toolExecutor.execute(eq(SESSION_A), any())).thenReturn(failure("路径不存在"));

    ReActLoop.ReActOutcome.Finished finished =
        loop(provider).runWithReason(session(SESSION_A), "q", profile(2, false, 2));

    assertThat(finished.stopReason()).isEqualTo(RunStopReason.MAX_ITERATIONS);
    assertThat(finished.reply()).isEqualTo(ReActLoop.MAX_ITERATIONS_REPLY);
    assertThat(finished.detail()).isNull();
    assertThat(provider.calls()).isEqualTo(2);
  }

  @Test
  @DisplayName("写工具的连续失败不触发提前收尾")
  void writeToolsNeverTriggerStop() {
    ScriptedProvider provider =
        new ScriptedProvider(
            wantsGrep("c-1", "TODO"), wantsGrep("c-2", "TODO"), wantsGrep("c-3", "TODO"));
    when(toolExecutor.execute(eq(SESSION_A), any())).thenReturn(failure("磁盘只读"));
    readOnlyTools(false);

    ReActLoop.ReActOutcome.Finished finished =
        loop(provider).runWithReason(session(SESSION_A), "q", profile(3, true, 2));

    assertThat(finished.stopReason()).isEqualTo(RunStopReason.MAX_ITERATIONS);
  }

  @Test
  @DisplayName("并发两个运行各自独立计数：A 一直失败而提前停止，B 中途成功且轮数更多，互不影响")
  void concurrentRunsKeepIndependentCounters() throws Exception {
    ReActLoop loop = loop(new MapProvider());
    when(toolExecutor.execute(eq(SESSION_A), any())).thenReturn(failure("路径不存在"));
    // B：失败 → 成功 → 失败 → 成功…，同样的阈值 2 下永远不会凑满连续两次失败。
    when(toolExecutor.execute(eq(SESSION_B), any()))
        .thenReturn(failure("路径不存在"))
        .thenReturn(ToolResult.success("命中了"))
        .thenReturn(failure("路径不存在"))
        .thenReturn(ToolResult.success("命中了"));
    readOnlyTools(true);

    ReActLoop.ReActOutcome.Finished[] results = new ReActLoop.ReActOutcome.Finished[2];
    Thread first =
        new Thread(
            () -> results[0] = loop.runWithReason(session(SESSION_A), "q", profile(5, true, 2)));
    Thread second =
        new Thread(
            () -> results[1] = loop.runWithReason(session(SESSION_B), "q", profile(5, true, 2)));
    first.start();
    second.start();
    first.join(10_000);
    second.join(10_000);

    assertThat(results[0].stopReason()).isEqualTo(RunStopReason.REPEATED_FAILURE);
    assertThat(results[0].detail()).contains("toolCallId=");
    // 若计数在运行之间串台，A 的连续失败会让 B 也被判重复；B 的实际结论是转满 5 轮。
    assertThat(results[1].stopReason()).isEqualTo(RunStopReason.MAX_ITERATIONS);
  }

  @Test
  @DisplayName("交互运行（runInterruptible）同样按整轮回填后判定")
  void interactiveRunAlsoStopsOnRepeatedFailure() {
    ScriptedProvider provider =
        new ScriptedProvider(wantsGrep("c-1", "TODO"), wantsGrep("c-2", "TODO"));
    when(toolExecutor.executeInteractive(eq(SESSION_A), any()))
        .thenReturn(failure("路径不存在"), failure("路径不存在"));
    readOnlyTools(true);

    ReActLoop.ReActOutcome outcome =
        loop(provider).runInterruptible(session(SESSION_A), "q", profile(10, true, 2));

    assertThat(outcome).isInstanceOf(ReActLoop.ReActOutcome.Finished.class);
    ReActLoop.ReActOutcome.Finished finished = (ReActLoop.ReActOutcome.Finished) outcome;
    assertThat(finished.stopReason()).isEqualTo(RunStopReason.REPEATED_FAILURE);
    assertThat(finished.detail()).contains("toolCallId=c-2");
  }

  // ---------------------------------------------------------------- fixtures

  private ReActLoop loop(ProviderService provider) {
    return new ReActLoop(
        provider,
        promptBuilder,
        toolExecutor,
        null,
        null,
        new SensitiveDataSanitizer(List.of("sk-live-secret")));
  }

  private static Profile profile(int maxIterations, boolean enabled, int threshold) {
    return new Profile(
        "ops-agent",
        "测试 Agent",
        new Profile.Identity("ops-agent", "你是运维助手。"),
        new Profile.ProviderRef("deepseek", "deepseek-chat", null),
        List.of("grep"),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        new Profile.Settings(maxIterations, null),
        Profile.ToolDiscoveryConfig.DISABLED,
        Profile.DelegationConfig.DISABLED,
        null,
        new Profile.RepeatedFailureConfig(enabled, threshold));
  }

  private static Session session(String id) {
    return new Session(id, "ops-agent", "cli", "u-1");
  }

  private static String args(String pattern) {
    return "{\"pattern\":\"" + pattern + "\",\"path\":\"src\"}";
  }

  private static ProviderResponse wantsGrep(String id, String pattern) {
    return wants(new ToolCallRequest(id, "grep", args(pattern)));
  }

  private static ProviderResponse wants(ToolCallRequest... calls) {
    return new ProviderResponse(null, List.of(calls), null);
  }

  private static ProviderResponse reply(String content) {
    return new ProviderResponse(content, List.of(), null);
  }

  private static ToolResult failure(String message) {
    return ToolResult.failure(message, false);
  }

  /** 按脚本返回；超出脚本后重复最后一条（「每轮都请求工具」的用例需要）。 */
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

  /** 并发用例：每个会话各自无限请求 grep，用于区分「按运行隔离」与「全局计数」。 */
  private static final class MapProvider implements ProviderService {

    private final Map<String, Integer> calls = new ConcurrentHashMap<>();

    @Override
    public ProviderResponse chat(String sessionId, Profile profile, ProviderRequest request) {
      int index = calls.merge(sessionId, 1, Integer::sum);
      return wantsGrep("c-" + index, "TODO");
    }
  }
}
