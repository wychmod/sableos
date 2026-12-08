package com.sableos.core.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.sableos.core.interaction.SuspendedRunState;
import com.sableos.core.profile.Profile;
import com.sableos.core.profile.ProfileRegistry;
import com.sableos.core.react.ReActLoop;
import com.sableos.core.run.CancellationToken;
import com.sableos.core.run.RunCancelledException;
import com.sableos.core.run.RunContext;
import com.sableos.core.run.RunCoordinator;
import com.sableos.core.run.RunEventBus;
import com.sableos.core.run.RunMode;
import com.sableos.core.run.RunRecord;
import com.sableos.core.run.RunStatus;
import com.sableos.core.run.RunStopReason;
import com.sableos.core.run.RunStore;
import com.sableos.core.security.SensitiveDataSanitizer;
import com.sableos.core.session.Session;
import com.sableos.core.session.SessionStore;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** 四条终态、取消后不写半成品，以及同一会话的下一条消息仍能按序保存。 */
class AgentServiceRunTest {

  private static final Instant START = Instant.parse("2026-12-03T00:00:00Z");
  private static final String PROFILE = "ops-agent";

  /**
   * 撞满轮数时 {@code ReActLoop} 交给调用方的答复文案。
   *
   * <p>生产常量 {@code ReActLoop.MAX_ITERATIONS_REPLY} 是包内可见的，本类在别的包，因此这里复述同一文案： 本用例断言的是「答复原样透传 + 原因写成
   * MAX_ITERATIONS」，不是文案本身，文案口径由 {@code ReActLoopStopReasonTest} 钉住。
   */
  private static final String MAX_ITERATIONS_REPLY = "达到最大轮数，已停止";

  @Test
  void completedRunIsSavedBeforeTheTerminalEvent() {
    Harness harness = harness();
    when(harness.loop.runWithReason(any(), any(), any()))
        .thenReturn(new ReActLoop.ReActOutcome.Finished("done", RunStopReason.NATURAL));
    Session session = session();

    String reply = run(harness, session, "你好");

    assertThat(reply).isEqualTo("done");
    assertThat(harness.store.only().status()).isEqualTo(RunStatus.COMPLETED);
    assertThat(harness.store.only().terminalReason()).isEqualTo("COMPLETED");
    verify(harness.sessions).save(session);
  }

  @Test
  void maxIterationsOutcomeIsWrittenToTerminalReason() {
    Harness harness = harness();
    when(harness.loop.runWithReason(any(), any(), any()))
        .thenReturn(
            new ReActLoop.ReActOutcome.Finished(
                MAX_ITERATIONS_REPLY, RunStopReason.MAX_ITERATIONS));

    String reply = run(harness, session(), "死循环");

    // 撞满轮数仍是 COMPLETED 终态，但原因必须可辨识（035 FR-001 / FR-002）。
    assertThat(reply).isEqualTo(MAX_ITERATIONS_REPLY);
    assertThat(harness.store.only().status()).isEqualTo(RunStatus.COMPLETED);
    assertThat(harness.store.only().terminalReason()).isEqualTo("MAX_ITERATIONS");
  }

  @Test
  void failureKeepsPartialOutputAndSkipsHistory() {
    Harness harness = harness();
    when(harness.loop.runWithReason(any(), any(), any()))
        .thenAnswer(
            invocation -> {
              RunContext.current().markTextEmitted();
              throw new IllegalStateException("boom");
            });

    assertThatThrownBy(() -> run(harness, session(), "你好"))
        .isInstanceOf(IllegalStateException.class);

    RunRecord record = harness.store.only();
    assertThat(record.status()).isEqualTo(RunStatus.FAILED);
    assertThat(record.terminalReason()).isEqualTo("INTERNAL_ERROR");
    assertThat(record.partialOutputIncomplete()).isTrue();
    verify(harness.sessions, times(0)).save(any());
  }

  @Test
  void cancelThenNextMessageKeepsOrder() {
    Harness harness = harness();
    when(harness.loop.runWithReason(any(), any(), any()))
        .thenAnswer(
            invocation -> {
              RunContext.current().markTextEmitted();
              harness.coordinator.cancel(RunContext.current().runId());
              return new ReActLoop.ReActOutcome.Finished("partial", RunStopReason.NATURAL);
            })
        .thenReturn(new ReActLoop.ReActOutcome.Finished("second", RunStopReason.NATURAL));
    Session session = session();

    String first = run(harness, session, "先取消");
    Thread.interrupted();
    String second = run(harness, session, "继续");

    assertThat(first).isEqualTo("partial");
    assertThat(second).isEqualTo("second");
    assertThat(harness.store.terminalCount(RunStatus.CANCELLED)).isEqualTo(1);
    assertThat(harness.store.terminalCount(RunStatus.COMPLETED)).isEqualTo(1);
    assertThat(harness.store.latest(RunStatus.CANCELLED).partialOutputIncomplete()).isTrue();
    verify(harness.sessions, times(1)).save(session);
  }

  @Test
  void queuedTimeExpiresAtTheOriginalDeadline() {
    Harness harness = harness();
    String runId =
        harness.coordinator.accept(
            new RunCoordinator.Request(
                "s-1", PROFILE, "web_stream", RunMode.NORMAL, "u-1", "trace", null, null));
    harness.coordinator.publishAccepted(runId);
    harness.clock.advance(Duration.ofSeconds(60));

    String reply;
    try (RunContext.Scope ignored = RunContext.open(harness.coordinator.context(runId))) {
      reply = harness.service.process(session(), "排队超时");
    }

    assertThat(reply).isEmpty();
    assertThat(harness.store.only().status()).isEqualTo(RunStatus.TIMED_OUT);
    assertThat(harness.store.only().terminalReason()).isEqualTo("DEADLINE_EXCEEDED");
    verify(harness.sessions, times(0)).save(any());
  }

  @Test
  void unregisteredAgentFailsImmediatelyInsteadOfWaitingForTheDeadline() {
    Harness harness = harness();
    harness.registry.remove(PROFILE);
    Session session = session();
    String runId =
        harness.coordinator.accept(
            new RunCoordinator.Request(
                session.id(), PROFILE, "web_stream", RunMode.NORMAL, "u-1", "trace", null, null));
    harness.coordinator.publishAccepted(runId);

    try (RunContext.Scope ignored = RunContext.open(harness.coordinator.context(runId))) {
      assertThatThrownBy(() -> harness.service.process(session, "已注销的 Agent"))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("未注册的 Agent");
    }

    // 关键：不能停在 ACCEPTED/RUNNING 等 60 秒看门狗，必须立刻收成 FAILED 并保留可读原因。
    RunRecord record = harness.store.only();
    assertThat(record.status()).isEqualTo(RunStatus.FAILED);
    assertThat(record.terminalReason()).isEqualTo("INTERNAL_ERROR");
    assertThat(record.errorMessage()).contains("未注册的 Agent");
    verify(harness.sessions, times(0)).save(any());
  }

  @Test
  void resumeKeepsCancellationInsteadOfFailing() {
    Harness harness = harness();
    Session session = session();
    String runId =
        harness.coordinator.accept(
            new RunCoordinator.Request(
                session.id(), PROFILE, "web_stream", RunMode.NORMAL, "u-1", "trace", null, null));
    harness.coordinator.publishAccepted(runId);
    harness.coordinator.markRunning(runId);
    when(harness.loop.resume(any(), any(), any(), any()))
        .thenAnswer(
            invocation -> {
              RunContext.current()
                  .cancellationToken()
                  .cancel(CancellationToken.Cause.USER_CANCELLED);
              throw new RunCancelledException("运行已取消");
            });
    SuspendedRunState state =
        new SuspendedRunState(
            1,
            1,
            4,
            true,
            List.of(),
            0,
            List.of(),
            null,
            0L,
            60_000L,
            10_000L,
            0L,
            new SuspendedRunState.ToolGrantSnapshot(Set.of(), Set.of(), Set.of(), Set.of()));

    String reply;
    try (RunContext.Scope ignored = RunContext.open(harness.coordinator.context(runId))) {
      reply = harness.service.resume(session, state, null);
    }

    assertThat(reply).isEmpty();
    assertThat(harness.store.only().status()).isEqualTo(RunStatus.CANCELLED);
    assertThat(harness.store.only().terminalReason()).isEqualTo("USER_CANCELLED");
  }

  private static String run(Harness harness, Session session, String message) {
    String runId =
        harness.coordinator.accept(
            new RunCoordinator.Request(
                session.id(), PROFILE, "web_stream", RunMode.NORMAL, "u-1", "trace", null, null));
    harness.coordinator.publishAccepted(runId);
    try (RunContext.Scope ignored = RunContext.open(harness.coordinator.context(runId))) {
      return harness.service.process(session, message);
    }
  }

  private static Harness harness() {
    MapStore store = new MapStore();
    com.sableos.core.run.MutableClock clock = new com.sableos.core.run.MutableClock(START);
    RunCoordinator coordinator =
        new RunCoordinator(
            store,
            new RunEventBus(8),
            clock,
            Duration.ofSeconds(60),
            new SensitiveDataSanitizer(List.of()),
            false);
    ProfileRegistry registry = new ProfileRegistry();
    registry.register(profile());
    ReActLoop loop = mock(ReActLoop.class);
    SessionStore sessions = mock(SessionStore.class);
    AgentService service = new AgentService(registry, loop, sessions, coordinator);
    return new Harness(store, clock, coordinator, registry, loop, sessions, service);
  }

  private static Session session() {
    return new Session("s-1", PROFILE, "web", "u-1");
  }

  private static Profile profile() {
    return new Profile(
        PROFILE,
        "测试 Agent",
        new Profile.Identity(PROFILE, "你是运维助手。"),
        new Profile.ProviderRef("deepseek", "deepseek-chat", null),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        new Profile.Settings(null, null));
  }

  private record Harness(
      MapStore store,
      com.sableos.core.run.MutableClock clock,
      RunCoordinator coordinator,
      ProfileRegistry registry,
      ReActLoop loop,
      SessionStore sessions,
      AgentService service) {}

  private static final class MapStore implements RunStore {
    private final Map<String, RunRecord> rows = new HashMap<>();

    @Override
    public void insert(RunRecord record) {
      rows.put(record.runId(), record);
    }

    @Override
    public Optional<RunRecord> findById(String runId) {
      return Optional.ofNullable(rows.get(runId));
    }

    @Override
    public boolean markRunning(String runId, Instant startedAt) {
      RunRecord current = rows.get(runId);
      if (current == null || current.status() != RunStatus.ACCEPTED) {
        return false;
      }
      rows.put(
          runId, copy(current, RunStatus.RUNNING, null, current.errorMessage(), false, startedAt));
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
      RunRecord current = rows.get(runId);
      if (current == null || current.status().isTerminal()) {
        return false;
      }
      rows.put(
          runId,
          copy(
              current,
              terminalStatus,
              terminalReason,
              errorMessage,
              partialOutputIncomplete,
              finishedAt));
      return true;
    }

    @Override
    public void noteProgress(String runId, long lastSeq, boolean partialOutputIncomplete) {
      RunRecord current = rows.get(runId);
      if (current != null && !current.status().isTerminal()) {
        rows.put(
            runId,
            copy(
                current,
                current.status(),
                current.terminalReason(),
                current.errorMessage(),
                partialOutputIncomplete,
                current.finishedAt()));
      }
    }

    @Override
    public int reconcileOrphanedRuns(Instant now, String terminalReason, String errorMessage) {
      return 0;
    }

    private RunRecord only() {
      assertThat(rows).hasSize(1);
      return rows.values().iterator().next();
    }

    private RunRecord latest(RunStatus status) {
      return rows.values().stream()
          .filter(row -> row.status() == status)
          .reduce((first, second) -> second)
          .orElseThrow();
    }

    private long terminalCount(RunStatus status) {
      return rows.values().stream().filter(row -> row.status() == status).count();
    }

    private static RunRecord copy(
        RunRecord current,
        RunStatus status,
        String reason,
        String error,
        boolean partial,
        Instant finishedAt) {
      Instant started = status == RunStatus.RUNNING ? finishedAt : current.startedAt();
      Instant finished = status.isTerminal() ? finishedAt : null;
      return new RunRecord(
          current.runId(),
          current.sessionId(),
          current.parentRunId(),
          current.profileName(),
          current.entryPoint(),
          current.mode(),
          current.ownerPrincipalId(),
          current.traceId(),
          status,
          reason,
          error,
          partial,
          current.lastSeq(),
          current.acceptedAt(),
          started,
          current.deadlineAt(),
          finished,
          current.updatedAt());
    }
  }
}
