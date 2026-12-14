package com.sableos.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.sableos.core.checkpoint.CheckpointKind;
import com.sableos.core.checkpoint.CheckpointStatus;
import com.sableos.core.checkpoint.CheckpointTerminalPhase;
import com.sableos.core.checkpoint.RunCheckpoint;
import com.sableos.core.checkpoint.RunCheckpointStore;
import com.sableos.core.run.RunMode;
import com.sableos.core.run.RunStatus;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 057 FR-017：重启对账按最新快照状态区分「可尝试恢复」与「确实丢在现场」。 */
class JpaRunStoreReconcileTest {

  private static final Instant NOW = Instant.parse("2026-12-13T10:00:00Z");

  @Test
  @DisplayName("最新快照仍是 RUNNING 的孤儿运行标 RECOVERABLE=UNKNOWN，且快照不被删除")
  void runningSnapshotMarksRecoverable() {
    RunCheckpointStore checkpoints = mock(RunCheckpointStore.class);
    when(checkpoints.findLatestByRunId("run_a"))
        .thenReturn(Optional.of(checkpoint("run_a", CheckpointStatus.RUNNING, null)));

    RunRepository repository = mock(RunRepository.class);
    RunEntity row = row("run_a");
    when(repository.findByStatusIn(org.mockito.ArgumentMatchers.anyList()))
        .thenReturn(new ArrayList<>(List.of(row)));
    List<RunEntity> saved = new ArrayList<>();
    when(repository.saveAll(org.mockito.ArgumentMatchers.<Iterable<RunEntity>>any()))
        .thenAnswer(
            invocation -> {
              ((Iterable<RunEntity>) invocation.getArgument(0)).forEach(saved::add);
              return saved;
            });

    int count =
        new JpaRunStore(repository, checkpoints).reconcileOrphanedRuns(NOW, "RESTART", "中断");

    assertThat(count).isEqualTo(1);
    assertThat(saved)
        .singleElement()
        .satisfies(
            entity -> {
              assertThat(entity.getStatus()).isEqualTo(RunStatus.FAILED.name());
              assertThat(entity.getTerminalReason()).isEqualTo("RESTART");
              assertThat(entity.getErrorMessage()).isEqualTo(JpaRunStore.RECOVERABLE_UNKNOWN);
            });
  }

  @Test
  @DisplayName("已有 COMPLETE 终态快照的运行保持既有错误说明（不重复提供恢复）")
  void completedSnapshotKeepsFallback() {
    RunCheckpointStore checkpoints = mock(RunCheckpointStore.class);
    when(checkpoints.findLatestByRunId("run_b"))
        .thenReturn(
            Optional.of(
                checkpoint("run_b", CheckpointStatus.COMPLETE, CheckpointTerminalPhase.CANCELLED)));

    RunRepository repository = mock(RunRepository.class);
    RunEntity row = row("run_b");
    when(repository.findByStatusIn(org.mockito.ArgumentMatchers.anyList()))
        .thenReturn(new ArrayList<>(List.of(row)));
    List<RunEntity> saved = new ArrayList<>();
    when(repository.saveAll(org.mockito.ArgumentMatchers.<Iterable<RunEntity>>any()))
        .thenAnswer(
            invocation -> {
              ((Iterable<RunEntity>) invocation.getArgument(0)).forEach(saved::add);
              return saved;
            });

    new JpaRunStore(repository, checkpoints).reconcileOrphanedRuns(NOW, "RESTART", "中断");

    assertThat(saved)
        .singleElement()
        .satisfies(entity -> assertThat(entity.getErrorMessage()).isEqualTo("中断"));
  }

  @Test
  @DisplayName("读取快照失败时退回既有语义，绝不把未知写成可恢复")
  void unreadableSnapshotFallsBack() {
    RunCheckpointStore checkpoints = mock(RunCheckpointStore.class);
    when(checkpoints.findLatestByRunId(anyString()))
        .thenThrow(new IllegalStateException("db down"));

    RunRepository repository = mock(RunRepository.class);
    RunEntity row = row("run_c");
    when(repository.findByStatusIn(org.mockito.ArgumentMatchers.anyList()))
        .thenReturn(new ArrayList<>(List.of(row)));
    List<RunEntity> saved = new ArrayList<>();
    when(repository.saveAll(org.mockito.ArgumentMatchers.<Iterable<RunEntity>>any()))
        .thenAnswer(
            invocation -> {
              ((Iterable<RunEntity>) invocation.getArgument(0)).forEach(saved::add);
              return saved;
            });

    new JpaRunStore(repository, checkpoints).reconcileOrphanedRuns(NOW, "RESTART", "中断");

    assertThat(saved)
        .singleElement()
        .satisfies(entity -> assertThat(entity.getErrorMessage()).isEqualTo("中断"));
  }

  @Test
  @DisplayName("未装配快照存储时行为与 018 完全一致")
  void withoutCheckpointStoreKeepsLegacySemantics() {
    RunRepository repository = mock(RunRepository.class);
    RunEntity row = row("run_d");
    when(repository.findByStatusIn(org.mockito.ArgumentMatchers.anyList()))
        .thenReturn(new ArrayList<>(List.of(row)));
    List<RunEntity> saved = new ArrayList<>();
    when(repository.saveAll(org.mockito.ArgumentMatchers.<Iterable<RunEntity>>any()))
        .thenAnswer(
            invocation -> {
              ((Iterable<RunEntity>) invocation.getArgument(0)).forEach(saved::add);
              return saved;
            });

    new JpaRunStore(repository).reconcileOrphanedRuns(NOW, "RESTART", "中断");

    assertThat(saved)
        .singleElement()
        .satisfies(entity -> assertThat(entity.getErrorMessage()).isEqualTo("中断"));
  }

  private static RunEntity row(String runId) {
    RunEntity entity = new RunEntity();
    entity.setRunId(runId);
    entity.setSessionId("sess-1");
    entity.setProfileName("agent");
    entity.setEntryPoint("web_stream");
    entity.setMode(RunMode.NORMAL.name());
    entity.setStatus(RunStatus.RUNNING.name());
    entity.setTraceId("trace");
    entity.setLastSeq(2L);
    entity.setAcceptedAt(NOW);
    entity.setStartedAt(NOW);
    entity.setDeadlineAt(NOW.plusSeconds(60));
    entity.setUpdatedAt(NOW);
    return entity;
  }

  private static RunCheckpoint checkpoint(
      String runId, CheckpointStatus status, CheckpointTerminalPhase phase) {
    return new RunCheckpoint(
        "ckp-" + runId,
        runId,
        "sess-1",
        1L,
        phase == null ? CheckpointKind.PRE_TOOL : CheckpointKind.TERMINAL,
        status,
        phase,
        "{\"schemaVersion\":1}",
        NOW);
  }
}
