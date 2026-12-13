package com.sableos.core.checkpoint;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.profile.Profile;
import com.sableos.core.profile.ProfileRegistry;
import com.sableos.core.run.RunRecord;
import com.sableos.core.run.RunStatus;
import com.sableos.core.run.RunStore;
import com.sableos.core.run.SingleRunError;
import com.sableos.core.security.SensitiveDataSanitizer;
import com.sableos.core.session.Session;
import com.sableos.core.session.SessionManager;
import com.sableos.core.session.SessionMessage;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 057：恢复规划的检查项、预算继承与历史合并（不涉及运行受理）。 */
class RunResumePlannerTest {

  private static final String RUN_ID = "run_057";
  private static final String SESSION_ID = "sess_057";
  private static final String AGENT = "default";
  private static final Instant NOW = Instant.parse("2026-12-13T10:00:00Z");

  private InMemoryRunCheckpointStore store;
  private RunCheckpointService service;
  private SessionManager sessionManager;
  private ProfileRegistry registry;
  private RunResumePlanner planner;
  private Session session;

  @BeforeEach
  void setUp() {
    store = new InMemoryRunCheckpointStore();
    service =
        new RunCheckpointService(
            store,
            null,
            null,
            new SensitiveDataSanitizer(List.of()),
            Clock.fixed(NOW, ZoneOffset.UTC),
            null);
    session = new Session(SESSION_ID, AGENT, "web", "user-1");
    session.appendUserMessage("读文件，改文件，跑测试");
    session.appendToolResult(
        "call-1", "read_file", new com.sableos.core.tool.ToolResult(true, "内容", null, false));
    registry = new ProfileRegistry();
    registry.register(
        new Profile(
            AGENT,
            "默认 Agent",
            null,
            null,
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            null,
            null,
            null,
            null,
            null));
    sessionManager = new StubSessionManager(session);
    planner =
        new RunResumePlanner(
            registry,
            sessionManager,
            new StubRunStore(record(60_000L)),
            service,
            new DefaultResumePreflight(),
            new SensitiveDataSanitizer(List.of()),
            Clock.fixed(NOW, ZoneOffset.UTC));
  }

  @Test
  @DisplayName("可恢复的快照规划成计划，剩余预算取自快照而不是重新给满")
  void planCarriesSnapshotBudget() {
    service.taskStarted(RUN_ID, SESSION_ID, session, 12_500L);

    RunResumePlanner.Result result = planner.plan(RUN_ID);

    assertThat(result).isInstanceOf(RunResumePlanner.Planned.class);
    RunResumePlanner.Planned plan = (RunResumePlanner.Planned) result;
    assertThat(plan.remainingBudgetMs()).isEqualTo(12_500L);
    assertThat(plan.originalRunId()).isEqualTo(RUN_ID);
    assertThat(RunResumePlanner.lastUserMessage(plan.session())).contains("读文件，改文件，跑测试");
  }

  @Test
  @DisplayName("已有终态快照的运行拒绝恢复（重复执行等于重复副作用）")
  void completedRunIsRejected() {
    service.taskStarted(RUN_ID, SESSION_ID, session, 60_000L);
    service.finish(RUN_ID, CheckpointKind.TERMINAL, CheckpointTerminalPhase.COMPLETED);

    RunResumePlanner.Result result = planner.plan(RUN_ID);

    assertThat(result).isInstanceOf(RunResumePlanner.Rejected.class);
    assertThat(((RunResumePlanner.Rejected) result).code())
        .isEqualTo(DefaultResumePreflight.REASON_NOT_RESUMABLE);
  }

  @Test
  @DisplayName("没有快照的运行拒绝恢复")
  void runWithoutCheckpointIsRejected() {
    RunResumePlanner.Result result = planner.plan(RUN_ID);

    assertThat(result).isInstanceOf(RunResumePlanner.Rejected.class);
    assertThat(((RunResumePlanner.Rejected) result).code())
        .isEqualTo(DefaultResumePreflight.REASON_NO_CHECKPOINT);
  }

  @Test
  @DisplayName("运行不存在返回稳定错误码，不抛异常")
  void unknownRunIsRejected() {
    RunResumePlanner.Result result = planner.plan("run_missing");

    assertThat(result).isInstanceOf(RunResumePlanner.Rejected.class);
    assertThat(((RunResumePlanner.Rejected) result).code()).isEqualTo(SingleRunError.RUN_NOT_FOUND);
  }

  @Test
  @DisplayName("快照预算为 0 时按原截止时间回落，绝不给满额")
  void budgetFallsBackToDeadlineWithoutRefill() {
    service.taskStarted(RUN_ID, SESSION_ID, session, 0L);

    RunResumePlanner.Planned plan = (RunResumePlanner.Planned) planner.plan(RUN_ID);

    // 截止时间 = 受理时刻 + 60s，时钟固定在同一时刻，因此回落到 60s；
    // 关键是它来自原截止时间而不是「重新给满」——快照里 0 与默认预算的巧合在这里无法区分，
    // 所以另断言「截止时间已过时不会凭空补足」，见 below。
    assertThat(plan.remainingBudgetMs()).isEqualTo(60_000L);
  }

  @Test
  @DisplayName("截止时间已过且快照预算为 0 时不补足预算（0 表示无从得知）")
  void expiredDeadlineYieldsNoBudget() {
    service.taskStarted(RUN_ID, SESSION_ID, session, 0L);
    RunResumePlanner expired =
        new RunResumePlanner(
            registry,
            sessionManager,
            new StubRunStore(record(-1_000L)),
            service,
            new DefaultResumePreflight(),
            new SensitiveDataSanitizer(List.of()),
            Clock.fixed(NOW, ZoneOffset.UTC));

    RunResumePlanner.Planned plan = (RunResumePlanner.Planned) expired.plan(RUN_ID);

    assertThat(plan.remainingBudgetMs()).isZero();
  }

  @Test
  @DisplayName("历史尾部并入后，已回填的工具结果对模型可见")
  void historyTailIsMergedIntoSession() {
    session.appendUserMessage("继续");
    service.taskStarted(RUN_ID, SESSION_ID, session, 30_000L);

    RunResumePlanner.Planned plan = (RunResumePlanner.Planned) planner.plan(RUN_ID);

    assertThat(plan.session().messages()).extracting(SessionMessage::content).contains("内容", "继续");
  }

  private static RunRecord record(long budgetMs) {
    Instant accepted = NOW;
    return new RunRecord(
        RUN_ID,
        SESSION_ID,
        null,
        AGENT,
        "cli_run",
        com.sableos.core.run.RunMode.NORMAL,
        "local:operator",
        "trace-1",
        RunStatus.FAILED,
        "INTERRUPTED",
        "进程重启",
        false,
        0L,
        accepted,
        accepted,
        accepted.plus(Duration.ofMillis(budgetMs)),
        accepted.plusSeconds(1),
        accepted);
  }

  private static final class StubRunStore implements RunStore {
    private final RunRecord record;

    private StubRunStore(RunRecord record) {
      this.record = record;
    }

    @Override
    public void insert(RunRecord row) {}

    @Override
    public Optional<RunRecord> findById(String runId) {
      return record.runId().equals(runId) ? Optional.of(record) : Optional.empty();
    }

    @Override
    public boolean markRunning(String runId, Instant startedAt) {
      return false;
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
      return false;
    }

    @Override
    public void noteProgress(String runId, long lastSeq, boolean partialOutputIncomplete) {}

    @Override
    public int reconcileOrphanedRuns(Instant now, String terminalReason, String errorMessage) {
      return 0;
    }
  }

  private static final class StubSessionManager implements SessionManager {
    private final Session session;

    private StubSessionManager(Session session) {
      this.session = session;
    }

    @Override
    public Optional<Session> get(String id) {
      return session.id().equals(id) ? Optional.of(session) : Optional.empty();
    }

    @Override
    public Session getOrCreate(String channel, String userId, String profileName) {
      return session;
    }

    @Override
    public boolean archive(String id) {
      return false;
    }

    @Override
    public List<Session> listRecent(int limit, String status) {
      return List.of(session);
    }

    @Override
    public void save(Session target) {}
  }
}
