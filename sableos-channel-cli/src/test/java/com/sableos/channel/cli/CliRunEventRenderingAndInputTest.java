package com.sableos.channel.cli;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.sableos.core.agent.AgentService;
import com.sableos.core.run.RunContext;
import com.sableos.core.run.RunCoordinator;
import com.sableos.core.run.RunEvent;
import com.sableos.core.run.RunEventBus;
import com.sableos.core.run.RunEventType;
import com.sableos.core.run.RunRecord;
import com.sableos.core.run.RunStatus;
import com.sableos.core.run.RunStore;
import com.sableos.core.security.Principal;
import com.sableos.core.session.Session;
import com.sableos.core.session.SessionManager;
import com.sableos.core.session.SessionManager.OpenIntent;
import com.sableos.core.terminal.InputRole;
import com.sableos.core.terminal.SequentialTerminalInputArbiter;
import com.sableos.core.terminal.TerminalInputArbiter;
import com.sableos.core.terminal.TerminalRenderMode;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 026：事件渲染无 ANSI 泄漏，且 ask_user 与对话循环共享单读端、答案只消费一次。 */
class CliRunEventRenderingAndInputTest {

  @Test
  @DisplayName("纯文本模式渲染事件、共享 arbiter 回答 ask_user，答案不会被当作下一轮输入")
  void rendersEventsAndSharesInput() throws Exception {
    ByteArrayOutputStream buf = new ByteArrayOutputStream();
    PrintStream out = new PrintStream(buf, true, StandardCharsets.UTF_8);
    SequentialTerminalInputArbiter arbiter =
        new SequentialTerminalInputArbiter(
            new BufferedReader(new StringReader("第一句\nstaging\n/quit\n")), out);

    RunEventBus bus = new RunEventBus(256);
    InMemoryRunStore store = new InMemoryRunStore();
    RunCoordinator coordinator =
        new RunCoordinator(store, bus, Clock.systemUTC(), Duration.ofMinutes(5), null, false);
    AgentService agentService = mock(AgentService.class);
    SessionManager sessionManager = mock(SessionManager.class);
    Session session = new Session("cli:user-a:agent-alpha:current", "agent-alpha", "cli", "user-a");
    when(sessionManager.open("cli", "user-a", "agent-alpha", OpenIntent.USAGE)).thenReturn(session);
    when(agentService.process(eq(session), anyString()))
        .thenAnswer(
            invocation -> {
              RunContext context = RunContext.current();
              context
                  .eventSink()
                  .emit(RunEventType.TEXT_DELTA, Map.of("text", "## 进度\n第一段 **高亮**\n"));
              context.eventSink().emit(RunEventType.TOOL_STARTED, Map.of("toolName", "ask_user"));
              String answer = ask(arbiter, "请确认部署环境?");
              context
                  .eventSink()
                  .emit(
                      RunEventType.TOOL_FINISHED,
                      Map.of("toolName", "ask_user", "success", true, "durationMs", 5));
              context
                  .eventSink()
                  .emit(RunEventType.TEXT_DELTA, Map.of("text", "回答已收到：" + answer + "\n"));
              coordinator.complete(context.runId());
              return "最终回复";
            });

    CliChannel channel =
        new CliChannel(
            agentService,
            sessionManager,
            new CliChannelDependencies(
                coordinator, bus, null, null, null, null, Principal.ANONYMOUS));
    CliChatOptions options =
        new CliChatOptions(
            "agent-alpha",
            "user-a",
            false,
            null,
            false,
            null,
            null,
            null,
            TerminalRenderMode.PLAIN,
            20);

    channel.run(options, arbiter, out);

    String printed = buf.toString(StandardCharsets.UTF_8);
    assertThat(printed).contains("进度").contains("第一段 高亮").contains("回答已收到：staging");
    assertThat(printed).contains("[工具] ask_user 执行中...").contains("[工具] ask_user 成功");
    assertThat(printed).doesNotContain("\u001B");
    verify(agentService, times(1)).process(session, "第一句");
    verify(agentService, never()).process(eq(session), eq("staging"));
    assertThat(store.findById(store.lastRunId()))
        .get()
        .extracting(RunRecord::status)
        .isEqualTo(RunStatus.COMPLETED);
  }

  @Test
  @DisplayName("事件按 seq 有序渲染、未知非终态事件静默跳过，第二轮对话继续且 /quit 干净退出")
  void rendersInSeqOrderSkipsUnknownEventsAndContinuesSecondTurn() {
    ByteArrayOutputStream buf = new ByteArrayOutputStream();
    PrintStream out = new PrintStream(buf, true, StandardCharsets.UTF_8);
    SequentialTerminalInputArbiter arbiter =
        new SequentialTerminalInputArbiter(
            new BufferedReader(new StringReader("第一句\nstaging\n继续下一步\n/quit\n")), out);

    RunEventBus bus = new RunEventBus(256);
    InMemoryRunStore store = new InMemoryRunStore();
    RunCoordinator coordinator =
        new RunCoordinator(store, bus, Clock.systemUTC(), Duration.ofMinutes(5), null, false);
    AgentService agentService = mock(AgentService.class);
    SessionManager sessionManager = mock(SessionManager.class);
    Session session = new Session("cli:user-a:agent-alpha:current", "agent-alpha", "cli", "user-a");
    when(sessionManager.open("cli", "user-a", "agent-alpha", OpenIntent.USAGE)).thenReturn(session);
    AtomicInteger turn = new AtomicInteger();
    when(agentService.process(eq(session), anyString()))
        .thenAnswer(
            invocation -> {
              String message = invocation.getArgument(1, String.class);
              RunContext context = RunContext.current();
              if (turn.getAndIncrement() == 0) {
                context.eventSink().emit(RunEventType.TEXT_DELTA, Map.of("text", "第一段进度\n"));
                context.eventSink().emit(RunEventType.TOOL_STARTED, Map.of("toolName", "ask_user"));
                String answer = ask(arbiter, "请确认部署环境?");
                context
                    .eventSink()
                    .emit(
                        RunEventType.TOOL_FINISHED,
                        Map.of("toolName", "ask_user", "success", true, "durationMs", 5));
                // 渲染器不认识的前向扩展事件：必须静默跳过，既不抛错也不打断后续事件。
                context
                    .eventSink()
                    .emit(
                        RunEventType.RECOVERY_STAGE, Map.of("stage", "unknown-forward-extension"));
                context
                    .eventSink()
                    .emit(RunEventType.TEXT_DELTA, Map.of("text", "回答已收到：" + answer + "\n"));
              } else {
                context
                    .eventSink()
                    .emit(RunEventType.TEXT_DELTA, Map.of("text", "第二轮回复：" + message + "\n"));
              }
              coordinator.complete(context.runId());
              return "最终回复";
            });

    CliChannel channel =
        new CliChannel(
            agentService,
            sessionManager,
            new CliChannelDependencies(
                coordinator, bus, null, null, null, null, Principal.ANONYMOUS));
    channel.run(
        new CliChatOptions(
            "agent-alpha",
            "user-a",
            false,
            null,
            false,
            null,
            null,
            null,
            TerminalRenderMode.PLAIN,
            20),
        arbiter,
        out);

    String printed = buf.toString(StandardCharsets.UTF_8);
    int firstText = printed.indexOf("第一段进度");
    int toolStarted = printed.indexOf("[工具] ask_user 执行中...");
    int askPrompt = printed.indexOf("[Agent 提问]");
    int toolFinished = printed.indexOf("[工具] ask_user 成功");
    int secondText = printed.indexOf("回答已收到：staging");
    int secondTurn = printed.indexOf("第二轮回复：继续下一步");
    assertThat(firstText).isGreaterThanOrEqualTo(0);
    assertThat(toolStarted).isGreaterThan(firstText);
    assertThat(askPrompt).isGreaterThan(toolStarted);
    assertThat(toolFinished).isGreaterThan(askPrompt);
    assertThat(secondText).isGreaterThan(toolFinished);
    assertThat(secondTurn).isGreaterThan(secondText);
    assertThat(printed)
        .doesNotContain("unknown-forward-extension")
        .doesNotContain("\u001B")
        .doesNotContain("[运行结束:")
        .contains("再见。");
    verify(agentService, times(1)).process(session, "第一句");
    verify(agentService, times(1)).process(session, "继续下一步");
    verify(agentService, never()).process(eq(session), eq("staging"));
    assertThat(store.all())
        .hasSize(2)
        .allSatisfy(record -> assertThat(record.status()).isEqualTo(RunStatus.COMPLETED));
  }

  @Test
  @DisplayName("TTY 模式输出 ANSI 样式，DETAIL 视图展示工具参数摘要")
  void ttyRenderingAndViewMode() {
    ByteArrayOutputStream buf = new ByteArrayOutputStream();
    RunEventRenderer renderer =
        new RunEventRenderer(
            new PrintStream(buf, true, StandardCharsets.UTF_8), TerminalRenderMode.TTY_RICH);

    renderer.onEvent(textEvent(2, "## 标题\n**加粗**\n"));
    renderer.switchView(com.sableos.core.terminal.TerminalViewMode.DETAIL);
    renderer.onEvent(
        new RunEvent(
            "e3",
            "run-1",
            "session-1",
            "trace-1",
            3,
            RunEventType.TOOL_STARTED,
            Instant.now(),
            Map.of("toolName", "read_file", "argumentPreview", "path=a.md")));

    String printed = buf.toString(StandardCharsets.UTF_8);
    assertThat(printed).contains("\u001B[1;36m").contains("\u001B[1m").contains("path=a.md");
  }

  /** 模拟 ConsoleUserInteraction 的读行能力：与对话循环共享同一个仲裁器。 */
  private static String ask(TerminalInputArbiter arbiter, String question) {
    return arbiter.readLine(InputRole.ASK_USER, "[Agent 提问] " + question + "\n> ");
  }

  @Test
  @DisplayName("035：撞满轮数的 COMPLETED 终态在终端提示「达到最大轮数」，自然答完不提示")
  void rendersMaxIterationsTerminalDistinctFromNaturalCompletion() {
    ByteArrayOutputStream buf = new ByteArrayOutputStream();
    RunEventRenderer renderer =
        new RunEventRenderer(
            new PrintStream(buf, true, StandardCharsets.UTF_8), TerminalRenderMode.PLAIN);

    renderer.onEvent(terminalEvent(2, "COMPLETED", "MAX_ITERATIONS"));

    String printed = buf.toString(StandardCharsets.UTF_8);
    assertThat(printed).contains("达到最大轮数").doesNotContain("[运行结束:");

    buf.reset();
    renderer.onEvent(terminalEvent(4, "COMPLETED", "COMPLETED"));
    assertThat(buf.toString(StandardCharsets.UTF_8)).isEmpty();
  }

  @Test
  @DisplayName("035 US3：连续重复失败被提前收尾时终端提示原因与脱敏明细")
  void rendersRepeatedFailureTerminalWithDetail() {
    ByteArrayOutputStream buf = new ByteArrayOutputStream();
    RunEventRenderer renderer =
        new RunEventRenderer(
            new PrintStream(buf, true, StandardCharsets.UTF_8), TerminalRenderMode.PLAIN);

    renderer.onEvent(
        terminalEventWithError(
            2, "COMPLETED", "REPEATED_FAILURE", "toolCallId=call-9 grep 连续 3 次失败"));

    String printed = buf.toString(StandardCharsets.UTF_8);
    assertThat(printed)
        .contains("同一工具连续失败，已停止")
        .contains("toolCallId=call-9")
        .doesNotContain("[运行结束:");
  }

  @Test
  @DisplayName("035：非完成态仍按原样渲染状态行，原因不覆盖错误文案")
  void keepsExistingTerminalRenderingForUnchangedReasons() {
    ByteArrayOutputStream buf = new ByteArrayOutputStream();
    RunEventRenderer renderer =
        new RunEventRenderer(
            new PrintStream(buf, true, StandardCharsets.UTF_8), TerminalRenderMode.PLAIN);

    renderer.onEvent(terminalEvent(2, "TIMED_OUT", "DEADLINE_EXCEEDED"));

    assertThat(buf.toString(StandardCharsets.UTF_8))
        .contains("[运行结束:TIMED_OUT]")
        .doesNotContain("达到最大轮数");
  }

  @Test
  @DisplayName("041：DETAIL 视图显示「正在请求模型」与「正在处理工具请求」，同阶段连续事件不重复")
  void detailRendersModelRequestedAndToolStage() {
    ByteArrayOutputStream buf = new ByteArrayOutputStream();
    RunEventRenderer renderer =
        new RunEventRenderer(
            new PrintStream(buf, true, StandardCharsets.UTF_8), TerminalRenderMode.PLAIN);
    renderer.switchView(com.sableos.core.terminal.TerminalViewMode.DETAIL);

    // 032 的多次物理尝试会连发多条 MODEL_REQUESTED；同一阶段只提示一次。
    renderer.onEvent(modelRequested(1, 1));
    renderer.onEvent(modelRequested(2, 1));
    renderer.onEvent(
        toolEvent(
            3,
            RunEventType.TOOL_STARTED,
            Map.of("toolName", "read_file", "argumentPreview", "path=a.md")));

    String printed = buf.toString(StandardCharsets.UTF_8);
    assertThat(countOf(printed, "[正在请求模型]")).isEqualTo(1);
    assertThat(printed).contains("[工具] read_file 正在处理工具请求 (path=a.md)");
    assertThat(printed).doesNotContain("\u001B");
  }

  @Test
  @DisplayName("041：COMPACT 视图不新增阶段行，工具提示保持既有文案")
  void compactKeepsExistingToolLine() {
    ByteArrayOutputStream buf = new ByteArrayOutputStream();
    RunEventRenderer renderer =
        new RunEventRenderer(
            new PrintStream(buf, true, StandardCharsets.UTF_8), TerminalRenderMode.PLAIN);

    renderer.onEvent(modelRequested(1, 1));
    renderer.onEvent(
        toolEvent(
            2, RunEventType.TOOL_STARTED, Map.of("toolName", "read_file", "argumentPreview", "x")));

    String printed = buf.toString(StandardCharsets.UTF_8);
    assertThat(printed)
        .doesNotContain("正在请求模型")
        .contains("[工具] read_file 执行中...")
        .doesNotContain("正在处理工具请求");
  }

  @Test
  @DisplayName("041：DETAIL 按交互类型与审批结论区分等待审批 / 已批准执行 / 已拒绝")
  void detailRendersApprovalStages() {
    ByteArrayOutputStream buf = new ByteArrayOutputStream();
    RunEventRenderer renderer =
        new RunEventRenderer(
            new PrintStream(buf, true, StandardCharsets.UTF_8), TerminalRenderMode.PLAIN);
    renderer.switchView(com.sableos.core.terminal.TerminalViewMode.DETAIL);

    renderer.onEvent(
        toolEvent(
            2,
            RunEventType.RUN_WAITING,
            Map.of("interactionType", "APPROVAL", "toolName", "shell", "paramsSummary", "ls")));
    renderer.onEvent(
        toolEvent(
            3,
            RunEventType.RUN_RESUMED,
            Map.of("interactionType", "APPROVAL", "decisionStatus", "APPROVED")));
    // 被拒绝时紧跟着的 TOOL_STARTED 不得再说「正在处理工具请求」——该调用不会进入 execute()。
    renderer.onEvent(
        toolEvent(
            4,
            RunEventType.RUN_WAITING,
            Map.of("interactionType", "APPROVAL", "toolName", "shell")));
    renderer.onEvent(
        toolEvent(
            5,
            RunEventType.RUN_RESUMED,
            Map.of("interactionType", "APPROVAL", "decisionStatus", "DENIED")));
    renderer.onEvent(toolEvent(6, RunEventType.TOOL_STARTED, Map.of("toolName", "shell")));
    renderer.onEvent(
        toolEvent(
            7,
            RunEventType.TOOL_FINISHED,
            Map.of("toolName", "shell", "success", false, "durationMs", 1, "summary", "审批已拒绝")));

    String printed = buf.toString(StandardCharsets.UTF_8);
    assertThat(printed)
        .contains("[等待审批] shell (ls)")
        .contains("[已批准执行]")
        .contains("[已拒绝]")
        .contains("[工具] shell 失败 (1ms): 审批已拒绝")
        .doesNotContain("正在处理工具请求");
  }

  @Test
  @DisplayName("041：ask_user 的等待仍显示「等待输入」")
  void questionWaitingKeepsInputLabel() {
    ByteArrayOutputStream buf = new ByteArrayOutputStream();
    RunEventRenderer renderer =
        new RunEventRenderer(
            new PrintStream(buf, true, StandardCharsets.UTF_8), TerminalRenderMode.PLAIN);
    renderer.switchView(com.sableos.core.terminal.TerminalViewMode.DETAIL);

    renderer.onEvent(toolEvent(2, RunEventType.RUN_WAITING, Map.of("interactionType", "QUESTION")));

    assertThat(buf.toString(StandardCharsets.UTF_8)).contains("[等待输入]").doesNotContain("[等待审批]");
  }

  @Test
  @DisplayName("041：DETAIL 只在 truncated=true 时追加「预览已截断」")
  void detailMarksTruncatedPreviewOnlyWhenTruncated() {
    ByteArrayOutputStream buf = new ByteArrayOutputStream();
    RunEventRenderer renderer =
        new RunEventRenderer(
            new PrintStream(buf, true, StandardCharsets.UTF_8), TerminalRenderMode.PLAIN);
    renderer.switchView(com.sableos.core.terminal.TerminalViewMode.DETAIL);

    renderer.onEvent(
        toolEvent(
            2,
            RunEventType.TOOL_FINISHED,
            Map.of(
                "toolName",
                "read_file",
                "success",
                true,
                "durationMs",
                3,
                "summary",
                "短结果",
                "truncated",
                false)));
    String shortResult = buf.toString(StandardCharsets.UTF_8);
    assertThat(shortResult).doesNotContain("预览已截断");

    buf.reset();
    renderer.onEvent(
        toolEvent(
            3,
            RunEventType.TOOL_FINISHED,
            Map.of(
                "toolName",
                "read_file",
                "success",
                true,
                "durationMs",
                3,
                "summary",
                "长结果…",
                "truncated",
                true)));
    String longResult = buf.toString(StandardCharsets.UTF_8);
    assertThat(longResult).contains("预览已截断").contains("[工具] read_file 成功");
  }

  @Test
  @DisplayName("041：COMPACT 视图不显示截断标记，避免挤占一行工具提示")
  void compactSkipsTruncatedMarker() {
    ByteArrayOutputStream buf = new ByteArrayOutputStream();
    RunEventRenderer renderer =
        new RunEventRenderer(
            new PrintStream(buf, true, StandardCharsets.UTF_8), TerminalRenderMode.PLAIN);

    renderer.onEvent(
        toolEvent(
            2,
            RunEventType.TOOL_FINISHED,
            Map.of("toolName", "read_file", "success", true, "durationMs", 3, "truncated", true)));

    assertThat(buf.toString(StandardCharsets.UTF_8)).doesNotContain("预览已截断");
  }

  private static RunEvent modelRequested(long seq, int turn) {
    return toolEvent(seq, RunEventType.MODEL_REQUESTED, Map.of("turn", turn));
  }

  private static RunEvent toolEvent(long seq, RunEventType type, Map<String, Object> payload) {
    return new RunEvent(
        "e" + seq, "run-1", "session-1", "trace-1", seq, type, Instant.now(), payload);
  }

  private static int countOf(String text, String needle) {
    int count = 0;
    int from = 0;
    while (true) {
      int index = text.indexOf(needle, from);
      if (index < 0) {
        return count;
      }
      count++;
      from = index + needle.length();
    }
  }

  private static RunEvent terminalEvent(long seq, String status, String terminalReason) {
    return terminalEventWithError(seq, status, terminalReason, null);
  }

  private static RunEvent terminalEventWithError(
      long seq, String status, String terminalReason, String errorMessage) {
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("status", status);
    payload.put("terminalReason", terminalReason);
    payload.put("errorMessage", errorMessage);
    payload.put("partialOutputIncomplete", false);
    return new RunEvent(
        "e" + seq,
        "run-1",
        "session-1",
        "trace-1",
        seq,
        RunEventType.RUN_TERMINAL,
        Instant.now(),
        payload);
  }

  private static RunEvent textEvent(long seq, String text) {
    return new RunEvent(
        "e" + seq,
        "run-1",
        "session-1",
        "trace-1",
        seq,
        RunEventType.TEXT_DELTA,
        Instant.now(),
        Map.of("text", text));
  }

  /** 测试用内存运行存储：只满足协调器的最小子集。 */
  private static final class InMemoryRunStore implements RunStore {

    private final Map<String, RunRecord> records = new ConcurrentHashMap<>();

    @Override
    public void insert(RunRecord record) {
      records.put(record.runId(), record);
    }

    @Override
    public Optional<RunRecord> findById(String runId) {
      return Optional.ofNullable(records.get(runId));
    }

    @Override
    public boolean markRunning(String runId, Instant startedAt) {
      RunRecord record = records.get(runId);
      if (record == null || record.status() != RunStatus.ACCEPTED) {
        return false;
      }
      records.put(
          runId,
          copy(
              record,
              RunStatus.RUNNING,
              record.terminalReason(),
              record.errorMessage(),
              record.partialOutputIncomplete(),
              record.lastSeq(),
              record.finishedAt(),
              startedAt));
      return true;
    }

    @Override
    public boolean transitionToTerminal(
        String runId,
        RunStatus terminalStatus,
        String terminalReason,
        String errorMessage,
        boolean partialOutputIncomplete,
        long lastSeq,
        Instant finishedAt) {
      RunRecord record = records.get(runId);
      if (record == null || record.status().isTerminal()) {
        return false;
      }
      records.put(
          runId,
          copy(
              record,
              terminalStatus,
              terminalReason,
              errorMessage,
              partialOutputIncomplete,
              Math.max(lastSeq, record.lastSeq()),
              finishedAt,
              finishedAt));
      return true;
    }

    @Override
    public void noteProgress(String runId, long lastSeq, boolean partialOutputIncomplete) {
      RunRecord record = records.get(runId);
      if (record == null || record.status().isTerminal()) {
        return;
      }
      records.put(
          runId,
          copy(
              record,
              record.status(),
              record.terminalReason(),
              record.errorMessage(),
              partialOutputIncomplete,
              Math.max(lastSeq, record.lastSeq()),
              record.finishedAt(),
              record.updatedAt()));
    }

    @Override
    public int reconcileOrphanedRuns(Instant now, String terminalReason, String errorMessage) {
      return 0;
    }

    String lastRunId() {
      return records.keySet().stream().reduce((first, second) -> second).orElseThrow();
    }

    List<RunRecord> all() {
      return List.copyOf(records.values());
    }

    private static RunRecord copy(
        RunRecord source,
        RunStatus status,
        String terminalReason,
        String errorMessage,
        boolean partial,
        long lastSeq,
        Instant finishedAt,
        Instant updatedAt) {
      return new RunRecord(
          source.runId(),
          source.sessionId(),
          source.parentRunId(),
          source.profileName(),
          source.entryPoint(),
          source.mode(),
          source.ownerPrincipalId(),
          source.traceId(),
          status,
          terminalReason,
          errorMessage,
          partial,
          lastSeq,
          source.acceptedAt(),
          source.startedAt(),
          source.deadlineAt(),
          finishedAt,
          updatedAt);
    }
  }
}
