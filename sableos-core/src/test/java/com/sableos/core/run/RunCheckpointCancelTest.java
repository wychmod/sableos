package com.sableos.core.run;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.checkpoint.CheckpointPayload;
import com.sableos.core.checkpoint.CheckpointPayloadCodec;
import com.sableos.core.checkpoint.CheckpointStatus;
import com.sableos.core.checkpoint.CheckpointTerminalPhase;
import com.sableos.core.checkpoint.RunCheckpoint;
import com.sableos.core.checkpoint.RunCheckpointService;
import com.sableos.core.checkpoint.RunCheckpointStore;
import com.sableos.core.security.SensitiveDataSanitizer;
import com.sableos.core.session.Session;
import com.sableos.core.tool.ToolExecutionAttributes;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 057 取消子项：停止派发新工具、保留已确认进度、把「已开始但未确认」的写 / 通知 / 脚本标 UNKNOWN、快照按版本有序、 旧 {@code RUNNING}
 * 快照不得覆盖终态，并把「任务已取消」与「进度是否保存」分成两条结论。
 */
class RunCheckpointCancelTest {

  private static final MutualClock CLOCK = new MutualClock(Instant.parse("2026-12-13T10:00:00Z"));
  private static final String SESSION_ID = "sess_cancel";

  @Test
  @DisplayName("取消：已确认结果保留、在途调用标 UNKNOWN、旧 RUNNING 快照不得覆盖 CANCEL 结论")
  void cancelKeepsConfirmedAndMarksInFlightUnknown() throws Exception {
    InMemoryStore store = new InMemoryStore();
    RunCheckpointService checkpoints =
        new RunCheckpointService(
            store, null, null, new SensitiveDataSanitizer(List.of()), CLOCK, null);
    RunCoordinator coordinator = newCoordinator(store, checkpoints);

    Session session = new Session(SESSION_ID, "agent", "web", "user-a");
    session.appendUserMessage("读文件，改文件，跑测试");

    String runId = coordinator.accept(request());
    coordinator.bindCheckpointSession(runId, session);
    coordinator.publishAccepted(runId);

    CountDownLatch started = new CountDownLatch(1);
    CountDownLatch cancelled = new CountDownLatch(1);
    Thread worker =
        Thread.ofVirtual()
            .start(
                () -> {
                  try (RunContext.Scope ignored = RunContext.open(coordinator.context(runId))) {
                    coordinator.bindWorker(runId, Thread.currentThread());
                    coordinator.markRunning(runId);
                    // 已完成一次写入：结果已回填会话，属于「已确认」。
                    checkpoints.preTool(
                        runId,
                        "call-1",
                        "write_file",
                        "{\"path\":\"/tmp/a\"}",
                        ToolExecutionAttributes.WRITE_SERIAL);
                    session.appendToolResult(
                        "call-1",
                        "write_file",
                        new com.sableos.core.tool.ToolResult(true, "已写入", null, false));
                    checkpoints.postToolResult(
                        runId,
                        "call-1",
                        "write_file",
                        new com.sableos.core.tool.ToolResult(true, "已写入", null, false),
                        ToolExecutionAttributes.WRITE_SERIAL);
                    // 第二次写入已派发但结果未回填：取消时必须标 UNKNOWN。
                    checkpoints.preTool(
                        runId,
                        "call-2",
                        "run_shell",
                        "{\"cmd\":\"pytest\"}",
                        ToolExecutionAttributes.WRITE_SERIAL);
                    started.countDown();
                    cancelled.await(5, TimeUnit.SECONDS);
                  } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                  }
                });
    assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();

    RunCoordinator.CancelOutcome outcome = coordinator.cancel(runId);
    cancelled.countDown();
    worker.join(5_000);

    assertThat(outcome.cancelAccepted()).isTrue();
    assertThat(outcome.record().status()).isEqualTo(RunStatus.CANCELLED);
    // 「进度是否保存」独立于「任务已取消」：这里装配了可用存储，必须如实回报 true。
    assertThat(outcome.progressSaved()).isTrue();

    List<RunCheckpoint> chain = store.chain(runId);
    assertThat(chain).isNotEmpty();
    assertThat(chain).isSortedAccordingTo(Comparator.comparingLong(RunCheckpoint::version));
    RunCheckpoint last = chain.get(chain.size() - 1);
    assertThat(last.status()).isEqualTo(CheckpointStatus.COMPLETE);
    assertThat(last.terminalPhase()).isEqualTo(CheckpointTerminalPhase.CANCELLED);

    CheckpointPayload payload = CheckpointPayloadCodec.decode(last.payloadJson());
    assertThat(payload.toolActions())
        .anySatisfy(
            action -> {
              assertThat(action.toolCallId()).isEqualTo("call-1");
              assertThat(action.outcome())
                  .isEqualTo(com.sableos.core.checkpoint.ToolActionOutcome.CONFIRMED);
            })
        .anySatisfy(
            action -> {
              assertThat(action.toolCallId()).isEqualTo("call-2");
              assertThat(action.outcome())
                  .isEqualTo(com.sableos.core.checkpoint.ToolActionOutcome.UNKNOWN);
              assertThat(action.sideEffect())
                  .isEqualTo(com.sableos.core.checkpoint.ToolActionSideEffect.FILE_WRITE);
            });

    // 迟到的过程快照不得覆盖取消结论。
    checkpoints.taskStarted(runId, SESSION_ID, session, 1_000L);
    assertThat(store.latest(runId).orElseThrow().version()).isEqualTo(last.version());
    assertThat(store.latest(runId).orElseThrow().status()).isEqualTo(CheckpointStatus.COMPLETE);
  }

  @Test
  @DisplayName("快照写不进去时 progressSaved 如实为 false，而不是假装成功")
  void unpersistedProgressIsReportedAsNotSaved() {
    InMemoryStore broken = new InMemoryStore().rejectAllWrites();
    RunCheckpointService checkpoints =
        new RunCheckpointService(
            broken, null, null, new SensitiveDataSanitizer(List.of()), CLOCK, null);
    RunCoordinator coordinator = newCoordinator(broken, checkpoints);

    String runId = coordinator.accept(request());
    coordinator.bindCheckpointSession(runId, new Session(SESSION_ID, "agent", "web", "user-a"));
    coordinator.publishAccepted(runId);

    RunCoordinator.CancelOutcome outcome = coordinator.cancel(runId);

    assertThat(outcome.record().status()).isEqualTo(RunStatus.CANCELLED);
    assertThat(outcome.progressSaved()).isFalse();
  }

  @Test
  @DisplayName("未装配快照服务时取消语义与 018 完全一致，progressSaved 为 null")
  void cancelWithoutCheckpointServiceStaysCompatible() {
    InMemoryStore store = new InMemoryStore();
    RunCoordinator coordinator = newCoordinator(store, null);

    String runId = coordinator.accept(request());
    coordinator.publishAccepted(runId);
    RunCoordinator.CancelOutcome outcome = coordinator.cancel(runId);

    assertThat(outcome.cancelAccepted()).isTrue();
    assertThat(outcome.progressSaved()).isNull();
    assertThat(store.chain(runId)).isEmpty();
  }

  private static RunCoordinator newCoordinator(
      InMemoryStore store, RunCheckpointService checkpoints) {
    RunCoordinator coordinator =
        new RunCoordinator(
            store,
            new RunEventBus(8),
            CLOCK,
            Duration.ofSeconds(60),
            new SensitiveDataSanitizer(List.of()),
            false);
    coordinator.installCheckpointService(checkpoints);
    return coordinator;
  }

  private static RunCoordinator.Request request() {
    return new RunCoordinator.Request(
        SESSION_ID, "agent", "web_stream", RunMode.NORMAL, "user-a", "trace-057", null, null);
  }

  /** 只实现协调器真正用到的几条，终态条件更新与真实实现同口径。 */
  private static final class InMemoryStore implements RunStore, RunCheckpointStore {
    private final Map<String, RunRecord> runs = new LinkedHashMap<>();
    private final List<RunCheckpoint> checkpoints = new ArrayList<>();
    private boolean rejectWrites;

    InMemoryStore rejectAllWrites() {
      this.rejectWrites = true;
      return this;
    }

    @Override
    public synchronized boolean append(RunCheckpoint checkpoint) {
      if (rejectWrites) {
        return false;
      }
      Optional<RunCheckpoint> latest = latest(checkpoint.runId());
      if (latest.isPresent()) {
        if (latest.get().status() == CheckpointStatus.COMPLETE) {
          return false;
        }
        if (checkpoint.version() <= latest.get().version()) {
          return false;
        }
      }
      checkpoints.add(checkpoint);
      return true;
    }

    @Override
    public synchronized Optional<RunCheckpoint> findLatestByRunId(String runId) {
      return latest(runId);
    }

    @Override
    public List<RunCheckpoint> findLatestBySessionId(String sessionId) {
      return checkpoints.stream().filter(row -> row.sessionId().equals(sessionId)).toList();
    }

    synchronized List<RunCheckpoint> chain(String runId) {
      return checkpoints.stream().filter(row -> row.runId().equals(runId)).toList();
    }

    synchronized Optional<RunCheckpoint> latest(String runId) {
      return chain(runId).stream().max(Comparator.comparingLong(RunCheckpoint::version));
    }

    @Override
    public synchronized void insert(RunRecord record) {
      runs.put(record.runId(), record);
    }

    @Override
    public synchronized Optional<RunRecord> findById(String runId) {
      return Optional.ofNullable(runs.get(runId));
    }

    @Override
    public synchronized boolean markRunning(String runId, Instant startedAt) {
      RunRecord current = runs.get(runId);
      if (current == null || current.status() != RunStatus.ACCEPTED) {
        return false;
      }
      runs.put(runId, withStatus(current, RunStatus.RUNNING, startedAt, null));
      return true;
    }

    @Override
    public synchronized boolean transitionToTerminal(
        String runId,
        RunStatus terminalStatus,
        String terminalReason,
        String errorMessage,
        boolean partialOutputIncomplete,
        long lastSeq,
        Instant finishedAt) {
      RunRecord current = runs.get(runId);
      if (current == null || current.status().isTerminal()) {
        return false;
      }
      RunRecord next = withStatus(current, terminalStatus, current.startedAt(), finishedAt);
      runs.put(
          runId,
          new RunRecord(
              next.runId(),
              next.sessionId(),
              next.parentRunId(),
              next.profileName(),
              next.entryPoint(),
              next.mode(),
              next.ownerPrincipalId(),
              next.traceId(),
              terminalStatus,
              terminalReason,
              errorMessage,
              partialOutputIncomplete,
              lastSeq,
              next.acceptedAt(),
              next.startedAt(),
              next.deadlineAt(),
              finishedAt,
              next.updatedAt()));
      return true;
    }

    @Override
    public synchronized void noteProgress(
        String runId, long lastSeq, boolean partialOutputIncomplete) {}

    @Override
    public synchronized int reconcileOrphanedRuns(
        Instant now, String terminalReason, String errorMessage) {
      return 0;
    }

    private static RunRecord withStatus(
        RunRecord source, RunStatus status, Instant startedAt, Instant finishedAt) {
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
          source.terminalReason(),
          source.errorMessage(),
          source.partialOutputIncomplete(),
          source.lastSeq(),
          source.acceptedAt(),
          startedAt,
          source.deadlineAt(),
          finishedAt,
          source.updatedAt());
    }
  }

  private static final class MutualClock extends Clock {
    private Instant now;

    private MutualClock(Instant now) {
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
}
