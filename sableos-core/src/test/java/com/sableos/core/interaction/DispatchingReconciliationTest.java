package com.sableos.core.interaction;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.run.RunCoordinator;
import com.sableos.core.run.RunEventBus;
import com.sableos.core.run.RunMode;
import com.sableos.core.run.RunRecord;
import com.sableos.core.run.RunStatus;
import com.sableos.core.run.RunStore;
import com.sableos.core.security.DefaultAccessAuthorizer;
import com.sableos.core.security.SensitiveDataSanitizer;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 022：启动对账把 DISPATCHING/UNKNOWN 收成已确认或结果未知，且未知结果不再重放。 */
class DispatchingReconciliationTest {

  private static final Instant NOW = Instant.parse("2026-12-03T00:00:00Z");

  @Test
  @DisplayName("有审计证据时记 CONFIRMED 并绑定 tool_invocation id")
  void confirmedEvidenceBindsInvocationId() {
    Harness harness = harness();
    harness.runs.insert(running("run-1"));
    harness.interactions.insert(dispatching("req-1", "run-1"));

    harness
        .service(
            new ActionReconciliationProbe.ReconciliationResult(
                ExecutionOutcome.CONFIRMED, 77L, "TOOL_INVOCATION"))
        .reconcileOnStartup();

    RunInteraction updated = harness.interactions.findById("req-1").orElseThrow();
    assertThat(updated.executionPhase()).isEqualTo(ExecutionPhase.RECONCILED);
    assertThat(updated.executionOutcome()).isEqualTo(ExecutionOutcome.CONFIRMED);
    assertThat(updated.executionToolInvocationId()).isEqualTo(77L);
    assertThat(harness.runs.findById("run-1").orElseThrow().status()).isEqualTo(RunStatus.RUNNING);
  }

  @Test
  @DisplayName("没有证据时记 UNKNOWN，并把运行收成 EXTERNAL_ACTION_OUTCOME_UNKNOWN")
  void unknownEvidenceFailsRunWithoutReplay() {
    Harness harness = harness();
    harness.runs.insert(running("run-2"));
    harness.interactions.insert(dispatching("req-2", "run-2"));

    harness
        .service(
            new ActionReconciliationProbe.ReconciliationResult(
                ExecutionOutcome.UNKNOWN, null, "NO_TOOL_INVOCATION"))
        .reconcileOnStartup();

    RunInteraction updated = harness.interactions.findById("req-2").orElseThrow();
    assertThat(updated.executionPhase()).isEqualTo(ExecutionPhase.RECONCILED_UNKNOWN);
    assertThat(updated.executionOutcome()).isEqualTo(ExecutionOutcome.UNKNOWN);
    RunRecord run = harness.runs.findById("run-2").orElseThrow();
    assertThat(run.status()).isEqualTo(RunStatus.FAILED);
    assertThat(run.terminalReason()).isEqualTo("EXTERNAL_ACTION_OUTCOME_UNKNOWN");
  }

  @Test
  @DisplayName("取消联动收口已批准但未执行的请求：APPROVED+PRE_EXEC 不再永久悬空")
  void cancelClosesApprovedPreExecRows() {
    Harness harness = harness();
    harness.runs.insert(running("run-3"));
    harness.interactions.insert(approvedPreExec("req-3", "run-3", NOW.plusSeconds(900)));

    harness.service(NO_EVIDENCE).onRunCancelled("run-3", "user-1");

    RunInteraction updated = harness.interactions.findById("req-3").orElseThrow();
    assertThat(updated.executionPhase()).isEqualTo(ExecutionPhase.NONE);
    assertThat(updated.executionOutcome()).isEqualTo(ExecutionOutcome.NONE);
    assertThat(updated.invalidationReason()).isEqualTo("RUN_CANCELLED");
    // 运行本身不受影响：取消联动只管交互行，终态归 RunCoordinator。
    assertThat(harness.runs.findById("run-3").orElseThrow().status()).isEqualTo(RunStatus.RUNNING);
  }

  @Test
  @DisplayName("启动对账收口已过期的批准请求：未执行的批准动作不得再执行")
  void startupReconcileClosesExpiredApprovedPreExec() {
    Harness harness = harness();
    harness.runs.insert(running("run-4"));
    // 已过期（expiresAt 早于固定时钟 NOW）→ 应被收口。
    harness.interactions.insert(approvedPreExec("req-4", "run-4", NOW.minusSeconds(1)));

    harness.service(NO_EVIDENCE).reconcileOnStartup();

    RunInteraction updated = harness.interactions.findById("req-4").orElseThrow();
    assertThat(updated.executionPhase()).isEqualTo(ExecutionPhase.NONE);
    assertThat(updated.invalidationReason()).isEqualTo("APPROVAL_EXPIRED_BEFORE_EXEC");
  }

  @Test
  @DisplayName("启动对账不碰未过期的批准请求：仍在有效期内就留给正常执行路径")
  void startupReconcileLeavesUnexpiredApprovedRows() {
    Harness harness = harness();
    harness.runs.insert(running("run-5"));
    harness.interactions.insert(approvedPreExec("req-5", "run-5", NOW.plusSeconds(900)));

    harness.service(NO_EVIDENCE).reconcileOnStartup();

    RunInteraction untouched = harness.interactions.findById("req-5").orElseThrow();
    assertThat(untouched.executionPhase()).isEqualTo(ExecutionPhase.PRE_EXEC);
    assertThat(untouched.invalidationReason()).isNull();
  }

  /** 已批准、尚未派发的一行：status=APPROVED + executionPhase=PRE_EXEC。 */
  private static RunInteraction approvedPreExec(String requestId, String runId, Instant expiresAt) {
    return new RunInteraction(
        requestId,
        runId,
        "s",
        "trace",
        InteractionType.APPROVAL,
        InteractionStatus.APPROVED,
        "u",
        Set.of(),
        Set.of("ADMIN"),
        "call-1",
        "notify",
        "ops",
        "https://hooks.example/a",
        "v1",
        "hash",
        "channel=ops",
        "{}",
        "approver",
        null,
        null,
        NOW,
        ExecutionPhase.PRE_EXEC,
        ExecutionOutcome.NONE,
        null,
        null,
        2L,
        expiresAt,
        NOW,
        NOW);
  }

  private static final ActionReconciliationProbe.ReconciliationResult NO_EVIDENCE =
      new ActionReconciliationProbe.ReconciliationResult(ExecutionOutcome.UNKNOWN, null, "NONE");

  private static Harness harness() {
    return new Harness(new MemoryRuns(), new MemoryInteractions());
  }

  private static RunRecord running(String runId) {
    return new RunRecord(
        runId,
        "s",
        null,
        "a",
        "web_stream",
        RunMode.NORMAL,
        "u",
        "trace",
        RunStatus.RUNNING,
        null,
        null,
        false,
        2,
        NOW,
        NOW,
        NOW.plusSeconds(60),
        null,
        NOW);
  }

  private static RunInteraction dispatching(String requestId, String runId) {
    return new RunInteraction(
        requestId,
        runId,
        "s",
        "trace",
        InteractionType.APPROVAL,
        InteractionStatus.APPROVED,
        "u",
        Set.of(),
        Set.of("ADMIN"),
        "call-1",
        "notify",
        "ops",
        "https://hooks.example/a",
        "v1",
        "hash",
        "channel=ops",
        "{}",
        "approver",
        null,
        null,
        NOW,
        ExecutionPhase.DISPATCHING,
        ExecutionOutcome.UNKNOWN,
        null,
        null,
        2L,
        NOW.plusSeconds(900),
        NOW,
        NOW);
  }

  private record Harness(MemoryRuns runs, MemoryInteractions interactions) {
    DefaultInteractionServiceImpl service(ActionReconciliationProbe.ReconciliationResult result) {
      Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
      RunCoordinator coordinator =
          new RunCoordinator(
              runs,
              new RunEventBus(4),
              clock,
              Duration.ofSeconds(60),
              new SensitiveDataSanitizer(List.of()),
              false);
      return new DefaultInteractionServiceImpl(
          interactions,
          runs,
          coordinator,
          new DefaultAccessAuthorizer(true),
          InteractionPolicy.defaults(),
          null,
          (run, interaction) -> result,
          clock);
    }
  }

  private static final class MemoryRuns implements RunStore {
    private final ConcurrentMap<String, RunRecord> rows = new ConcurrentHashMap<>();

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
      RunRecord current = rows.get(runId);
      if (current == null || current.status().isTerminal()) {
        return false;
      }
      rows.put(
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
              finishedAt));
      return true;
    }

    @Override
    public void noteProgress(String runId, long lastSeq, boolean partialOutputIncomplete) {}

    @Override
    public int reconcileOrphanedRuns(Instant now, String terminalReason, String errorMessage) {
      return 0;
    }
  }

  private static final class MemoryInteractions implements InteractionStore {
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
      return List.of();
    }

    @Override
    public Optional<RunInteraction> findPendingByRunId(String runId) {
      return Optional.empty();
    }

    @Override
    public List<RunInteraction> findExpiredPending(Instant now, int limit) {
      return List.of();
    }

    @Override
    public List<RunInteraction> findDispatchingUnknown() {
      List<RunInteraction> found = new ArrayList<>();
      for (RunInteraction row : rows.values()) {
        if (row.executionPhase() == ExecutionPhase.DISPATCHING
            && row.executionOutcome() == ExecutionOutcome.UNKNOWN) {
          found.add(row);
        }
      }
      return found;
    }

    @Override
    public List<RunInteraction> findApprovedPreExecByRunId(String runId) {
      List<RunInteraction> found = new ArrayList<>();
      for (RunInteraction row : rows.values()) {
        if (runId.equals(row.runId())
            && row.status() == InteractionStatus.APPROVED
            && row.executionPhase() == ExecutionPhase.PRE_EXEC) {
          found.add(row);
        }
      }
      return found;
    }

    @Override
    public List<RunInteraction> findExpiredApprovedPreExec(Instant now, int limit) {
      // 启动对账的收口顺序依赖它先于 DISPATCHING/UNKNOWN 扫描；这里按「已批准 + 仍 PRE_EXEC + 已过期」筛，
      // 与生产仓储的查询条件逐条对齐，避免测试桩放松判据。
      List<RunInteraction> found = new ArrayList<>();
      for (RunInteraction row : rows.values()) {
        if (row.status() == InteractionStatus.APPROVED
            && row.executionPhase() == ExecutionPhase.PRE_EXEC
            && !now.isBefore(row.expiresAt())) {
          found.add(row);
          if (found.size() >= limit) {
            break;
          }
        }
      }
      return found;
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
      return false;
    }

    @Override
    public boolean casMarkDispatching(String requestId, long expectedVersion, Instant now) {
      return false;
    }

    @Override
    public boolean markExecutionConfirmed(
        String requestId, Long toolInvocationId, ExecutionPhase finalPhase, Instant now) {
      return replace(
          requestId, finalPhase, ExecutionOutcome.CONFIRMED, null, toolInvocationId, now);
    }

    @Override
    public boolean markExecutionClosed(
        String requestId,
        ExecutionPhase finalPhase,
        ExecutionOutcome finalOutcome,
        String invalidationReason,
        Instant now) {
      return replace(requestId, finalPhase, finalOutcome, invalidationReason, null, now);
    }

    private boolean replace(
        String requestId,
        ExecutionPhase phase,
        ExecutionOutcome outcome,
        String reason,
        Long toolInvocationId,
        Instant now) {
      RunInteraction current = rows.get(requestId);
      if (current == null) {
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
              current.status(),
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
              current.decidedByPrincipalId(),
              current.decisionPayloadJson(),
              current.decisionNote(),
              current.decidedAt(),
              phase,
              outcome,
              toolInvocationId == null ? current.executionToolInvocationId() : toolInvocationId,
              reason == null ? current.invalidationReason() : reason,
              current.version() + 1,
              current.expiresAt(),
              current.createdAt(),
              now));
      return true;
    }
  }
}
