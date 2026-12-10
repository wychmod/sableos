package com.sableos.core.interaction;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sableos.core.run.RunCoordinator;
import com.sableos.core.run.RunEventBus;
import com.sableos.core.run.RunMode;
import com.sableos.core.run.RunRecord;
import com.sableos.core.run.RunStatus;
import com.sableos.core.run.RunStore;
import com.sableos.core.security.AccessAuthorizer;
import com.sableos.core.security.DefaultAccessAuthorizer;
import com.sableos.core.security.Principal;
import com.sableos.core.security.PrincipalType;
import com.sableos.core.security.SensitiveDataSanitizer;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 022：同决定幂等、不同决定冲突、到期惰性收敛。 */
class DefaultInteractionServiceTest {

  private static final String SESSION_ID = "cli:u:a";
  private static final Principal USER = new Principal("u", PrincipalType.USER, Set.of(), Set.of());

  private final MutableClock clock = new MutableClock(Instant.parse("2026-01-01T00:00:00Z"));
  private final MemoryInteractionStore interactions = new MemoryInteractionStore();
  private final MemoryRunStore runs = new MemoryRunStore();
  private String runId;
  private final RunCoordinator coordinator =
      new RunCoordinator(
          runs,
          new RunEventBus(32),
          clock,
          Duration.ofSeconds(60),
          new SensitiveDataSanitizer(List.of()),
          false);
  private final AccessAuthorizer authorizer = new DefaultAccessAuthorizer(false);
  private final List<String> resumed = new ArrayList<>();
  private final DefaultInteractionServiceImpl service =
      new DefaultInteractionServiceImpl(
          interactions,
          runs,
          coordinator,
          authorizer,
          InteractionPolicy.defaults(),
          (runId, requestId, stateJson) -> resumed.add(requestId),
          null,
          clock);

  @Test
  @DisplayName("答复后进入 ANSWERED 并恢复运行；同决定重复提交幂等")
  void answerIsIdempotent() {
    prepareWaiting("req-1");
    RunInteraction pending = newQuestion("req-1", clock.instant().plus(Duration.ofMinutes(10)));
    interactions.insert(pending);

    InteractionRespondResult first =
        service.respond(
            "req-1",
            new InteractionDecision(InteractionDecisionType.ANSWER, "A", null, null),
            USER);

    assertThat(first.interaction().status()).isEqualTo(InteractionStatus.ANSWERED);
    assertThat(first.idempotentReplay()).isFalse();
    assertThat(first.runStatus()).isEqualTo(RunStatus.RUNNING);
    assertThat(resumed).containsExactly("req-1");

    InteractionRespondResult replay =
        service.respond(
            "req-1",
            new InteractionDecision(InteractionDecisionType.ANSWER, "A", null, null),
            USER);
    assertThat(replay.idempotentReplay()).isTrue();

    assertThatThrownBy(
            () ->
                service.respond(
                    "req-1",
                    new InteractionDecision(InteractionDecisionType.ANSWER, "B", null, null),
                    USER))
        .isInstanceOf(InteractionConflictException.class);
    coordinator.close();
  }

  @Test
  @DisplayName("到期请求被惰性收敛为 EXPIRED，运行进入 TIMED_OUT")
  void expiredInteractionClosesRun() {
    prepareWaiting("req-2");
    interactions.insert(newQuestion("req-2", clock.instant().minusSeconds(1)));

    assertThatThrownBy(
            () ->
                service.respond(
                    "req-2",
                    new InteractionDecision(InteractionDecisionType.ANSWER, "A", null, null),
                    USER))
        .isInstanceOf(InteractionConflictException.class);

    assertThat(interactions.findById("req-2").orElseThrow().status())
        .isEqualTo(InteractionStatus.EXPIRED);
    assertThat(runs.findById(runId).orElseThrow().status()).isEqualTo(RunStatus.TIMED_OUT);
    coordinator.close();
  }

  private void prepareWaiting(String requestId) {
    runId =
        coordinator.accept(
            new RunCoordinator.Request(
                SESSION_ID, "a", "web_stream", RunMode.NORMAL, "u", "trace", null, null));
    coordinator.publishAccepted(runId);
    coordinator.markRunning(runId);
    assertThat(coordinator.markWaiting(runId, requestId, "{\"schemaVersion\":1}", Map.of()))
        .isTrue();
  }

  private RunInteraction newQuestion(String requestId, Instant expiresAt) {
    Instant now = Instant.parse("2026-01-01T00:00:00Z");
    return new RunInteraction(
        requestId,
        runId,
        SESSION_ID,
        "trace",
        InteractionType.QUESTION,
        InteractionStatus.PENDING,
        "u",
        Set.of("u"),
        Set.of(),
        "call-1",
        "ask_user",
        null,
        null,
        null,
        null,
        null,
        "{\"prompt\":\"请选择\",\"options\":[\"A\",\"B\"],\"allowNote\":true}",
        null,
        null,
        null,
        null,
        ExecutionPhase.NONE,
        ExecutionOutcome.NONE,
        null,
        null,
        0L,
        expiresAt,
        now,
        now);
  }

  private static final class MutableClock extends Clock {
    private Instant now;

    private MutableClock(Instant now) {
      this.now = now;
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

  private static final class MemoryInteractionStore implements InteractionStore {
    private final ConcurrentMap<String, RunInteraction> rows = new ConcurrentHashMap<>();

    @Override
    public void insert(RunInteraction interaction) {
      rows.put(interaction.requestId(), interaction);
    }

    @Override
    public Optional<RunInteraction> findById(String requestId) {
      return Optional.ofNullable(rows.get(requestId));
    }

    @Override
    public List<RunInteraction> findByRunIdOrderByCreatedAtAsc(String runId) {
      return rows.values().stream().filter(row -> row.runId().equals(runId)).toList();
    }

    @Override
    public Optional<RunInteraction> findPendingByRunId(String runId) {
      return rows.values().stream()
          .filter(row -> row.runId().equals(runId))
          .filter(row -> row.status() == InteractionStatus.PENDING)
          .findFirst();
    }

    @Override
    public List<RunInteraction> findExpiredPending(Instant now, int limit) {
      return rows.values().stream()
          .filter(row -> row.status() == InteractionStatus.PENDING)
          .filter(row -> !now.isBefore(row.expiresAt()))
          .limit(limit)
          .toList();
    }

    @Override
    public List<RunInteraction> findDispatchingUnknown() {
      return List.of();
    }

    @Override
    public List<RunInteraction> findApprovedPreExecByRunId(String runId) {
      return List.of();
    }

    @Override
    public List<RunInteraction> findExpiredApprovedPreExec(Instant now, int limit) {
      return List.of();
    }

    @Override
    public boolean casTransitionFromPending(
        String requestId,
        long expectedVersion,
        InteractionStatus targetStatus,
        String decidedByPrincipalId,
        String decisionPayloadJson,
        String decisionNote,
        ExecutionPhase initialExecutionPhase,
        String invalidationReason,
        Instant now) {
      RunInteraction current = rows.get(requestId);
      if (current == null
          || current.status() != InteractionStatus.PENDING
          || current.version() != expectedVersion) {
        return false;
      }
      rows.put(
          requestId,
          new RunInteraction(
              current.requestId(),
              current.runId(),
              current.sessionId(),
              current.traceId(),
              current.type(),
              targetStatus,
              current.initiatorPrincipalId(),
              current.eligiblePrincipals(),
              current.eligibleRoles(),
              current.toolCallId(),
              current.toolName(),
              current.logicalTarget(),
              current.resolvedTarget(),
              current.targetVersion(),
              current.paramsHash(),
              current.paramsSummary(),
              current.promptPayloadJson(),
              decidedByPrincipalId,
              decisionPayloadJson,
              decisionNote,
              now,
              initialExecutionPhase,
              current.executionOutcome(),
              current.executionToolInvocationId(),
              invalidationReason,
              current.version() + 1,
              current.expiresAt(),
              current.createdAt(),
              now));
      return true;
    }

    @Override
    public boolean casMarkDispatching(String requestId, long expectedVersion, Instant now) {
      return false;
    }

    @Override
    public boolean markExecutionConfirmed(
        String requestId, Long toolInvocationId, ExecutionPhase finalPhase, Instant now) {
      return false;
    }

    @Override
    public boolean markExecutionClosed(
        String requestId,
        ExecutionPhase finalPhase,
        ExecutionOutcome finalOutcome,
        String invalidationReason,
        Instant now) {
      return false;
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
      update(runId, RunStatus.RUNNING, startedAt);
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
      // 测试不断言 seq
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
        long lastSeq,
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
              lastSeq,
              current.acceptedAt(),
              current.startedAt(),
              Instant.MAX,
              current.finishedAt(),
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
      if (current == null || current.status() != RunStatus.WAITING_INPUT) {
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
              current.finishedAt(),
              updatedAt,
              null,
              null));
      return true;
    }

    private void update(String runId, RunStatus status, Instant startedAt) {
      RunRecord current = records.get(runId);
      if (current == null) {
        return;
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
              status,
              current.terminalReason(),
              current.errorMessage(),
              current.partialOutputIncomplete(),
              current.lastSeq(),
              current.acceptedAt(),
              startedAt,
              current.deadlineAt(),
              current.finishedAt(),
              current.updatedAt(),
              current.waitingRequestId(),
              current.suspendedStateJson()));
    }
  }
}
