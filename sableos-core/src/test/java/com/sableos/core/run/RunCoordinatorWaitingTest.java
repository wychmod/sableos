package com.sableos.core.run;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.security.SensitiveDataSanitizer;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 022：等待期不计入活动预算；恢复后按剩余预算继续。 */
class RunCoordinatorWaitingTest {

  private final MutableClock clock = new MutableClock(Instant.parse("2026-01-01T00:00:00Z"));
  private final MemoryRunStore store = new MemoryRunStore();
  private final RunEventBus bus = new RunEventBus(32);
  private final RunCoordinator coordinator =
      new RunCoordinator(
          store, bus, clock, Duration.ofSeconds(60), new SensitiveDataSanitizer(List.of()), false);

  @Test
  @DisplayName("等待期暂停 60 秒活动预算，恢复后按剩余时间继续计时")
  void waitingPausesActiveBudget() {
    String runId =
        coordinator.accept(
            new RunCoordinator.Request(
                "cli:u:a", "a", "web_stream", RunMode.NORMAL, "u", "trace", null, null));
    coordinator.publishAccepted(runId);
    clock.advance(Duration.ofSeconds(10));
    assertThat(coordinator.markRunning(runId)).isTrue();

    assertThat(coordinator.markWaiting(runId, "req-1", "{\"schemaVersion\":1}", Map.of())).isTrue();
    clock.advance(Duration.ofSeconds(120));
    coordinator.sweepExpiredRuns();
    assertThat(coordinator.find(runId).orElseThrow().status()).isEqualTo(RunStatus.WAITING_INPUT);

    assertThat(coordinator.waitingForSession("cli:u:a").orElseThrow().requestId())
        .isEqualTo("req-1");
    assertThat(coordinator.resumeFromWaiting(runId, "req-1", Map.of())).isTrue();
    clock.advance(Duration.ofSeconds(49));
    coordinator.sweepExpiredRuns();
    assertThat(coordinator.find(runId).orElseThrow().status()).isEqualTo(RunStatus.RUNNING);

    clock.advance(Duration.ofSeconds(2));
    coordinator.sweepExpiredRuns();
    assertThat(coordinator.find(runId).orElseThrow().status()).isEqualTo(RunStatus.TIMED_OUT);
    coordinator.close();
  }

  @Test
  @DisplayName("重启后按挂起快照的剩余预算恢复，不重新给满 60 秒")
  void restartResumeKeepsRemainingBudget() throws Exception {
    String runId = "run-restart-budget";
    String suspended =
        "{\"schemaVersion\":1,\"iterationIndex\":1,\"maxIterations\":4,"
            + "\"pendingUserMessageAppended\":true,\"pendingToolCalls\":[],"
            + "\"currentToolCallIndex\":0,\"completedToolResults\":[],"
            + "\"waitingRequestId\":\"req-9\",\"expectedSessionHistoryVersion\":0,"
            + "\"activeBudgetMs\":60000,\"activeElapsedMs\":50000,\"suspendedAtEpochMs\":0,"
            + "\"toolGrant\":{\"directTools\":[],\"delegatableTools\":[],"
            + "\"discoverableCatalog\":[],\"revokedTools\":[]}}";
    store.insert(
        new RunRecord(
            runId,
            "cli:u:a",
            null,
            "a",
            "web_stream",
            RunMode.NORMAL,
            "u",
            "trace",
            RunStatus.WAITING_INPUT,
            null,
            null,
            false,
            3,
            clock.instant().minusSeconds(50),
            clock.instant().minusSeconds(50),
            clock.instant().plusSeconds(10),
            null,
            clock.instant(),
            "req-9",
            suspended));
    List<RunEvent> events = new ArrayList<>();
    bus.subscribe(
        runId,
        new RunEventSubscriber() {
          @Override
          public boolean offer(RunEvent event) {
            events.add(event);
            return true;
          }

          @Override
          public void closeOnOverflow() {}

          @Override
          public void close() {}
        });

    assertThat(coordinator.resumeFromWaiting(runId, "req-9", new LinkedHashMap<>())).isTrue();

    assertThat(coordinator.find(runId).orElseThrow().deadlineAt())
        .isEqualTo(clock.instant().plusMillis(10_000));
    assertThat(coordinator.context(runId).activeElapsedMs()).isEqualTo(50_000L);
    assertThat(coordinator.context(runId).interactionPolicy().approvalRequiredTools())
        .contains("notify");
    assertThat(events).hasSize(1);
    assertThat(events.get(0).type()).isEqualTo(RunEventType.RUN_RESUMED);
    assertThat(events.get(0).payload())
        .containsEntry("activeElapsedMs", 50_000L)
        .containsEntry("remainingActiveBudgetMs", 10_000L)
        .containsEntry("segmentDeadlineAt", clock.instant().plusMillis(10_000).toString());

    clock.advance(Duration.ofSeconds(9));
    coordinator.sweepExpiredRuns();
    assertThat(coordinator.find(runId).orElseThrow().status()).isEqualTo(RunStatus.RUNNING);
    clock.advance(Duration.ofSeconds(2));
    coordinator.sweepExpiredRuns();
    assertThat(coordinator.find(runId).orElseThrow().status()).isEqualTo(RunStatus.TIMED_OUT);
    coordinator.close();
  }

  @Test
  @DisplayName("等待中的会话拒绝新运行（409 语义）")
  void waitingSessionRejectsNewRun() {
    String runId =
        coordinator.accept(
            new RunCoordinator.Request(
                "cli:u:a", "a", "web_stream", RunMode.NORMAL, "u", "trace", null, null));
    coordinator.publishAccepted(runId);
    coordinator.markRunning(runId);
    coordinator.markWaiting(runId, "req-2", "{}", Map.of());

    org.assertj.core.api.Assertions.assertThatThrownBy(
            () ->
                coordinator.accept(
                    new RunCoordinator.Request(
                        "cli:u:a", "a", "web_stream", RunMode.NORMAL, "u", "trace", null, null)))
        .isInstanceOf(com.sableos.core.interaction.SessionBusyException.class);
    coordinator.close();
  }

  private static final class MutableClock extends Clock {
    private Instant now;

    private MutableClock(Instant now) {
      this.now = now;
    }

    void advance(Duration duration) {
      now = now.plus(duration);
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return now;
    }
  }

  private static final class MemoryRunStore implements RunStore {
    private final ConcurrentMap<String, RunRecord> records = new ConcurrentHashMap<>();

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
      RunRecord current = records.get(runId);
      if (current == null || current.status() != RunStatus.ACCEPTED) {
        return false;
      }
      records.put(
          runId,
          copy(
              current,
              RunStatus.RUNNING,
              current.terminalReason(),
              startedAt,
              null,
              current.lastSeq(),
              current.partialOutputIncomplete()));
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
      RunRecord current = records.get(runId);
      if (current == null || current.status().isTerminal()) {
        return false;
      }
      records.put(
          runId,
          new RunRecord(
              current.runId(),
              current.sessionId(),
              current.parentRunId(),
              current.profileName(),
              current.entryPoint(),
              current.mode(),
              current.ownerPrincipalId(),
              current.traceId(),
              terminalStatus,
              terminalReason,
              errorMessage,
              partialOutputIncomplete,
              lastSeq,
              current.acceptedAt(),
              current.startedAt(),
              current.deadlineAt(),
              finishedAt,
              finishedAt,
              current.waitingRequestId(),
              current.suspendedStateJson()));
      return true;
    }

    @Override
    public void noteProgress(String runId, long lastSeq, boolean partialOutputIncomplete) {
      RunRecord current = records.get(runId);
      if (current != null) {
        records.put(
            runId,
            copy(
                current,
                current.status(),
                current.terminalReason(),
                current.startedAt(),
                current.finishedAt(),
                lastSeq,
                partialOutputIncomplete));
      }
    }

    @Override
    public int reconcileOrphanedRuns(Instant now, String terminalReason, String errorMessage) {
      return 0;
    }

    @Override
    public boolean markWaiting(
        String runId,
        String waitingRequestId,
        String suspendedStateJson,
        long seq,
        Instant updatedAt) {
      RunRecord current = records.get(runId);
      if (current == null || current.status() != RunStatus.RUNNING) {
        return false;
      }
      records.put(
          runId,
          new RunRecord(
              current.runId(),
              current.sessionId(),
              current.parentRunId(),
              current.profileName(),
              current.entryPoint(),
              current.mode(),
              current.ownerPrincipalId(),
              current.traceId(),
              RunStatus.WAITING_INPUT,
              current.terminalReason(),
              current.errorMessage(),
              current.partialOutputIncomplete(),
              seq,
              current.acceptedAt(),
              current.startedAt(),
              Instant.MAX,
              null,
              updatedAt,
              waitingRequestId,
              suspendedStateJson));
      return true;
    }

    @Override
    public boolean resumeFromWaiting(
        String runId,
        String expectedWaitingRequestId,
        Instant newSegmentDeadlineAt,
        Instant updatedAt) {
      RunRecord current = records.get(runId);
      if (current == null
          || current.status() != RunStatus.WAITING_INPUT
          || !expectedWaitingRequestId.equals(current.waitingRequestId())) {
        return false;
      }
      records.put(
          runId,
          new RunRecord(
              current.runId(),
              current.sessionId(),
              current.parentRunId(),
              current.profileName(),
              current.entryPoint(),
              current.mode(),
              current.ownerPrincipalId(),
              current.traceId(),
              RunStatus.RUNNING,
              current.terminalReason(),
              current.errorMessage(),
              current.partialOutputIncomplete(),
              current.lastSeq(),
              current.acceptedAt(),
              current.startedAt(),
              newSegmentDeadlineAt,
              null,
              updatedAt,
              null,
              null));
      return true;
    }

    @Override
    public Optional<RunRecord> findWaitingBySessionId(String sessionId) {
      return records.values().stream()
          .filter(record -> record.sessionId().equals(sessionId))
          .filter(record -> record.status() == RunStatus.WAITING_INPUT)
          .findFirst();
    }

    @Override
    public List<RunRecord> findAllWaiting() {
      return records.values().stream()
          .filter(record -> record.status() == RunStatus.WAITING_INPUT)
          .toList();
    }

    private static RunRecord copy(
        RunRecord current,
        RunStatus status,
        String reason,
        Instant startedAt,
        Instant finishedAt,
        long lastSeq,
        boolean partial) {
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
          current.errorMessage(),
          partial,
          lastSeq,
          current.acceptedAt(),
          startedAt,
          current.deadlineAt(),
          finishedAt,
          current.updatedAt(),
          current.waitingRequestId(),
          current.suspendedStateJson());
    }
  }
}
