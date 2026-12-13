package com.sableos.channel.cli;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.sableos.core.agent.AgentService;
import com.sableos.core.context.ContextLoader;
import com.sableos.core.run.RunContext;
import com.sableos.core.run.RunCoordinator;
import com.sableos.core.run.RunEventBus;
import com.sableos.core.run.RunRecord;
import com.sableos.core.run.RunStatus;
import com.sableos.core.run.RunStore;
import com.sableos.core.security.Principal;
import com.sableos.core.session.Session;
import com.sableos.core.session.SessionManager;
import com.sableos.core.session.SessionManager.OpenIntent;
import com.sableos.core.terminal.SequentialTerminalInputArbiter;
import com.sableos.core.terminal.TerminalRenderMode;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 051：交互 chat 的 `--skill`。
 *
 * <p>覆盖三件事：启动前校验（未绑定即退出、不建会话）、只对第一轮生效（第二轮回到自动选择）、空行不消费点名。
 */
class CliChannelSkillSelectionTest {

  @TempDir Path root;

  private Path agentsDir;
  private Path skillsRoot;
  private Path agentDir;

  private AgentService agentService;
  private SessionManager sessionManager;
  private RunEventBus bus;
  private InMemoryRunStore store;
  private RunCoordinator coordinator;
  private Session session;

  @BeforeEach
  void setUp() throws IOException {
    agentsDir = root.resolve("agents");
    skillsRoot = root.resolve("skills");
    agentDir = Files.createDirectories(agentsDir.resolve("agent-alpha"));
    Files.createDirectories(skillsRoot);
    Files.writeString(
        agentDir.resolve("AGENT.md"),
        "---\nname: agent-alpha\n---\n\n你是助手。\n",
        StandardCharsets.UTF_8);

    agentService = mock(AgentService.class);
    sessionManager = mock(SessionManager.class);
    bus = new RunEventBus(256);
    store = new InMemoryRunStore();
    coordinator =
        new RunCoordinator(store, bus, Clock.systemUTC(), Duration.ofMinutes(5), null, false);
    session = new Session("cli:user-a:agent-alpha:current", "agent-alpha", "cli", "user-a");
  }

  private ContextLoader loader() {
    return new ContextLoader(agentsDir, root, skillsRoot);
  }

  private void bind(String skillName) throws IOException {
    Path dir = Files.createDirectories(skillsRoot.resolve(skillName));
    Files.writeString(
        dir.resolve("SKILL.md"),
        "---\nname: " + skillName + "\ndescription: 规则\n---\n\n正文\n",
        StandardCharsets.UTF_8);
    Path link = agentDir.resolve("skills").resolve(skillName);
    Files.createDirectories(link.getParent());
    try {
      Files.createSymbolicLink(link, dir);
    } catch (UnsupportedOperationException | IOException e) {
      assumeTrue(false, "当前文件系统不支持创建符号链接");
    }
  }

  private CliChannel channel() {
    return new CliChannel(
        agentService,
        sessionManager,
        new CliChannelDependencies(
            coordinator, bus, null, null, null, null, Principal.ANONYMOUS, loader()));
  }

  private static CliChatOptions options(String sessionId, List<String> skills) {
    return new CliChatOptions(
        "agent-alpha",
        "user-a",
        false,
        sessionId,
        false,
        null,
        null,
        null,
        TerminalRenderMode.PLAIN,
        20,
        skills);
  }

  private static SequentialTerminalInputArbiter arbiter(String script, PrintStream out) {
    return new SequentialTerminalInputArbiter(new BufferedReader(new StringReader(script)), out);
  }

  /** agentService.process 里读取本轮 RunContext 的点名集合，并推进运行终态。 */
  private void recordSelectionsInto(List<List<String>> seen) {
    when(agentService.process(eq(session), anyString()))
        .thenAnswer(
            invocation -> {
              RunContext context = RunContext.current();
              seen.add(context == null ? List.of() : context.selectedSkills());
              coordinator.complete(context.runId());
              return "回复";
            });
  }

  @Test
  @DisplayName("第一轮带点名、第二轮不含（选择只对当前任务有效）")
  void skillAppliesToFirstTurnOnly() throws IOException {
    bind("report-format");
    when(sessionManager.open("cli", "user-a", "agent-alpha", OpenIntent.USAGE)).thenReturn(session);
    List<List<String>> seen = new ArrayList<>();
    recordSelectionsInto(seen);

    ByteArrayOutputStream buf = new ByteArrayOutputStream();
    PrintStream out = new PrintStream(buf, true, StandardCharsets.UTF_8);
    channel().run(options(null, List.of("report-format")), arbiter("第一句\n第二句\n/quit\n", out), out);

    assertThat(seen).hasSize(2);
    assertThat(seen.get(0)).containsExactly("report-format");
    assertThat(seen.get(1)).as("下一轮普通提问恢复自动选择").isEmpty();
    assertThat(buf.toString(StandardCharsets.UTF_8))
        .contains("本轮点名 Skill：report-format")
        .contains("仅对启动后的第一轮输入生效");
  }

  @Test
  @DisplayName("未绑定的 Skill：启动即退出，不建会话、不调模型")
  void unboundSkillStopsBeforeConversation() {
    List<List<String>> seen = new ArrayList<>();
    recordSelectionsInto(seen);

    ByteArrayOutputStream buf = new ByteArrayOutputStream();
    PrintStream out = new PrintStream(buf, true, StandardCharsets.UTF_8);
    channel().run(options(null, List.of("unknown-skill")), arbiter("第一句\n/quit\n", out), out);

    String printed = buf.toString(StandardCharsets.UTF_8);
    assertThat(printed).contains("Skill 未绑定").contains("unknown-skill").contains("已绑定的 Skill 有：");
    assertThat(printed).doesNotContain("已连接 Agent");
    verify(sessionManager, never()).open(anyString(), anyString(), anyString(), any());
    verify(agentService, never()).process(any(), anyString());
  }

  @Test
  @DisplayName("--session 的绑定按会话所属 Agent 校验，不按 --profile")
  void sessionAgentWinsOverProfile() throws IOException {
    bind("report-format");
    Session other = new Session("cli:user-a:agent-beta:x", "agent-beta", "cli", "user-a");
    when(sessionManager.get("cli:user-a:agent-beta:x")).thenReturn(Optional.of(other));

    ByteArrayOutputStream buf = new ByteArrayOutputStream();
    PrintStream out = new PrintStream(buf, true, StandardCharsets.UTF_8);
    // options 的 profile 是 agent-alpha（绑了 report-format），但会话属于 agent-beta（没绑）。
    channel()
        .run(
            options("cli:user-a:agent-beta:x", List.of("report-format")),
            arbiter("/quit\n", out),
            out);

    String printed = buf.toString(StandardCharsets.UTF_8);
    assertThat(printed).contains("Skill 未绑定").contains("agent-beta").doesNotContain("已连接 Agent");
    verify(sessionManager, never()).get(eq("closed"));
  }

  @Test
  @DisplayName("--session 不存在时按「会话不存在」退出，不新建会话")
  void missingSessionIsReportedAndNothingIsCreated() {
    when(sessionManager.get("missing")).thenReturn(Optional.empty());

    ByteArrayOutputStream buf = new ByteArrayOutputStream();
    PrintStream out = new PrintStream(buf, true, StandardCharsets.UTF_8);
    channel().run(options("missing", List.of("report-format")), arbiter("/quit\n", out), out);

    assertThat(buf.toString(StandardCharsets.UTF_8)).contains("会话不存在: missing");
    verify(sessionManager, never()).open(anyString(), anyString(), anyString(), any());
  }

  @Test
  @DisplayName("启动后第一次输入是空行时不消费点名，留给下一条真实输入")
  void blankLineDoesNotConsumeSelection() throws IOException {
    bind("report-format");
    when(sessionManager.open("cli", "user-a", "agent-alpha", OpenIntent.USAGE)).thenReturn(session);
    List<List<String>> seen = new ArrayList<>();
    recordSelectionsInto(seen);

    ByteArrayOutputStream buf = new ByteArrayOutputStream();
    PrintStream out = new PrintStream(buf, true, StandardCharsets.UTF_8);
    channel()
        .run(options(null, List.of("report-format")), arbiter("\n\n真正的第一句\n/quit\n", out), out);

    assertThat(seen).hasSize(1);
    assertThat(seen.get(0)).containsExactly("report-format");
  }

  @Test
  @DisplayName("不传 --skill 时行为与改动前一致（零点名、提示不含注入段）")
  void withoutSkillNoSelectionAndNoBanner() throws IOException {
    when(sessionManager.open("cli", "user-a", "agent-alpha", OpenIntent.USAGE)).thenReturn(session);
    List<List<String>> seen = new ArrayList<>();
    recordSelectionsInto(seen);

    ByteArrayOutputStream buf = new ByteArrayOutputStream();
    PrintStream out = new PrintStream(buf, true, StandardCharsets.UTF_8);
    channel().run(options(null, List.of()), arbiter("第一句\n/quit\n", out), out);

    assertThat(seen).hasSize(1);
    assertThat(seen.get(0)).isEmpty();
    assertThat(buf.toString(StandardCharsets.UTF_8)).doesNotContain("本轮点名 Skill");
  }

  @Test
  @DisplayName("缺运行协调器却点名 Skill：本轮拒绝发送，不静默忽略")
  void withoutCoordinatorFailsClosed() throws IOException {
    bind("report-format");
    CliChannel bare =
        new CliChannel(
            agentService,
            sessionManager,
            new CliChannelDependencies(
                null, null, null, null, null, null, Principal.ANONYMOUS, loader()));
    when(sessionManager.open("cli", "user-a", "agent-alpha", OpenIntent.USAGE)).thenReturn(session);

    ByteArrayOutputStream buf = new ByteArrayOutputStream();
    PrintStream out = new PrintStream(buf, true, StandardCharsets.UTF_8);
    bare.run(options(null, List.of("report-format")), arbiter("第一句\n/quit\n", out), out);

    assertThat(buf.toString(StandardCharsets.UTF_8)).contains("无法承载本轮 Skill 点名");
    verify(agentService, never()).process(any(), anyString());
  }

  @Test
  @DisplayName("--select 与 --skill 组合被 CliChatOptions 拒绝")
  void selectAndSkillAreMutuallyExclusive() {
    org.assertj.core.api.Assertions.assertThatThrownBy(
            () ->
                new CliChatOptions(
                    "agent-alpha",
                    "user-a",
                    false,
                    null,
                    true,
                    null,
                    null,
                    null,
                    TerminalRenderMode.PLAIN,
                    20,
                    List.of("report-format")))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("--skill 不能与 --select");
  }

  /** 进程内运行仓库（与 CliRunEventRenderingAndInputTest 同形）。 */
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
      // 测试不关心进度水位。
    }

    @Override
    public int reconcileOrphanedRuns(Instant now, String terminalReason, String errorMessage) {
      return 0;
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
