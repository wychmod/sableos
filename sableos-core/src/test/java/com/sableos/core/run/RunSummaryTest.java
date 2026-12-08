package com.sableos.core.run;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.recovery.RecoveryAction;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 035 US2：按 runId 的运行摘要口径。
 *
 * <p>重点钉住两件容易写错的事：{@code attempt_index} 每步骤从 1 开始（不能取最大值，也不能用全局尝试数减一算重试）， 以及 {@code
 * toolExecutedCount} 只认真正进入 {@code execute()} 的 {@code REAL} 行。
 */
class RunSummaryTest {

  private static final String RUN = "run_1";
  private static final Instant NOW = Instant.parse("2026-12-08T00:00:00Z");

  @Test
  @DisplayName("两个模型步骤各限流重试一次 → 4 次尝试、2 次重试（不能按最大值或尝试数−1算）")
  void twoStepsEachRetriedOnceCountAsFourAttemptsAndTwoRetries() {
    // 步骤 1：attempt_index 1(NONE) → 2(RETRY_AFTER_BACKOFF)；步骤 2 又从 1 重新开始。
    List<RunAuditReader.LlmCallAuditRecord> calls =
        List.of(
            call(1, RecoveryAction.NONE, true),
            call(2, RecoveryAction.RETRY_AFTER_BACKOFF, true),
            call(1, RecoveryAction.NONE, true),
            call(2, RecoveryAction.RETRY_AFTER_BACKOFF, true));

    RunSummary summary = RunSummary.aggregate(snapshot(calls, List.of()));

    assertThat(summary.runId()).isEqualTo(RUN);
    assertThat(summary.llmCallCount()).isEqualTo(4);
    assertThat(summary.attemptCount()).isEqualTo(4);
    assertThat(summary.retryCount()).isEqualTo(2);
    // 断面：取最大值只能得 2，按 4-1 会得 3，两者都是错的。
    assertThat(summary.attemptCount()).isNotEqualTo(2);
    assertThat(summary.retryCount()).isNotEqualTo(3);
  }

  @Test
  @DisplayName("失败的尝试也计入尝试数；单步内两次重试计两次")
  void failedAttemptsCountAndEveryRetryIsCounted() {
    List<RunAuditReader.LlmCallAuditRecord> calls =
        List.of(
            call(1, RecoveryAction.NONE, false),
            call(2, RecoveryAction.RETRY_AFTER_BACKOFF, false),
            call(3, RecoveryAction.RETRY_AFTER_BACKOFF, true));

    RunSummary summary = RunSummary.aggregate(snapshot(calls, List.of()));

    assertThat(summary.llmCallCount()).isEqualTo(3);
    assertThat(summary.attemptCount()).isEqualTo(3);
    assertThat(summary.retryCount()).isEqualTo(2);
  }

  @Test
  @DisplayName("摘要上下文超长压缩的辅助调用不产生下一次主尝试，不计入重试")
  void summaryCompressionIsNotARetry() {
    List<RunAuditReader.LlmCallAuditRecord> calls =
        List.of(
            call(1, RecoveryAction.NONE, false),
            call(1, RecoveryAction.SUMMARY_COMPRESSION, true),
            call(2, RecoveryAction.COMPRESS_AND_RETRY, true));

    RunSummary summary = RunSummary.aggregate(snapshot(calls, List.of()));

    assertThat(summary.attemptCount()).isEqualTo(3);
    assertThat(summary.retryCount()).isEqualTo(1);
  }

  @Test
  @DisplayName("032 前的历史行无恢复动作：仅 attempt_index>1 视为重试")
  void legacyRowsWithoutRecoveryActionFallBackToAttemptIndex() {
    List<RunAuditReader.LlmCallAuditRecord> calls =
        List.of(call(1, null, true), call(2, null, true));

    RunSummary summary = RunSummary.aggregate(snapshot(calls, List.of()));

    assertThat(summary.attemptCount()).isEqualTo(2);
    assertThat(summary.retryCount()).isEqualTo(1);
  }

  @Test
  @DisplayName("工具实际执行只认 REAL；DENIED 单列，NOT_EXECUTED / SIMULATED / SKIPPED 都不计")
  void toolCountsOnlyRealAndDenied() {
    List<RunAuditReader.ToolInvocationAuditRecord> tools =
        List.of(
            tool(1, "REAL", true),
            tool(2, "REAL", false),
            tool(3, "DENIED", false),
            tool(4, "NOT_EXECUTED", false),
            tool(5, "SIMULATED", true),
            tool(6, "SKIPPED", true));

    RunSummary summary = RunSummary.aggregate(snapshot(List.of(), tools));

    assertThat(summary.toolExecutedCount()).isEqualTo(2);
    assertThat(summary.toolDeniedCount()).isEqualTo(1);
  }

  @Test
  @DisplayName("工具不存在（NOT_EXECUTED）不计入实际执行次数")
  void unknownToolDoesNotCountAsExecuted() {
    // 一次真执行 + 一次「未注册的工具」：旧实现里两者都写 REAL，会算成 2。
    List<RunAuditReader.ToolInvocationAuditRecord> tools =
        List.of(tool(1, "REAL", true), tool(2, "NOT_EXECUTED", false));

    RunSummary summary = RunSummary.aggregate(snapshot(List.of(), tools));

    assertThat(summary.toolExecutedCount()).isEqualTo(1);
    assertThat(summary.toolDeniedCount()).isZero();
  }

  @Test
  @DisplayName("空审计得到全零摘要，不抛异常")
  void emptySnapshotYieldsZeros() {
    RunSummary summary = RunSummary.aggregate(snapshot(List.of(), List.of()));

    assertThat(summary)
        .extracting(
            RunSummary::llmCallCount,
            RunSummary::attemptCount,
            RunSummary::retryCount,
            RunSummary::toolExecutedCount,
            RunSummary::toolDeniedCount)
        .containsExactly(0, 0, 0, 0, 0);
  }

  @Test
  @DisplayName("聚合只读快照本身：其它 runId 的行不会进来（按 runId 过滤在读取层）")
  void aggregationUsesOnlyTheProvidedSnapshot() {
    RunSummary a =
        RunSummary.aggregate(
            snapshot(List.of(call(1, RecoveryAction.NONE, true)), List.of(tool(1, "REAL", true))));
    RunSummary b =
        RunSummary.aggregate(new RunAuditReader.RunAuditSnapshot("run_2", List.of(), List.of()));

    assertThat(a.llmCallCount()).isEqualTo(1);
    assertThat(a.toolExecutedCount()).isEqualTo(1);
    assertThat(b.llmCallCount()).isZero();
    assertThat(b.toolExecutedCount()).isZero();
    assertThat(b.runId()).isEqualTo("run_2");
  }

  private static RunAuditReader.RunAuditSnapshot snapshot(
      List<RunAuditReader.LlmCallAuditRecord> calls,
      List<RunAuditReader.ToolInvocationAuditRecord> tools) {
    return new RunAuditReader.RunAuditSnapshot(RUN, new ArrayList<>(calls), new ArrayList<>(tools));
  }

  private static RunAuditReader.LlmCallAuditRecord call(
      Integer attemptIndex, RecoveryAction action, boolean success) {
    return new RunAuditReader.LlmCallAuditRecord(
        1L,
        "session",
        RUN,
        true,
        attemptIndex,
        "stub",
        "stub-model",
        null,
        "trace",
        success,
        success ? null : "failed",
        10L,
        NOW,
        null,
        null,
        action);
  }

  private static RunAuditReader.ToolInvocationAuditRecord tool(
      long id, String executionMode, boolean success) {
    return new RunAuditReader.ToolInvocationAuditRecord(
        id,
        "session",
        RUN,
        true,
        "call-" + id,
        executionMode,
        "http_get",
        success,
        success ? null : "failed",
        5L,
        "trace",
        NOW);
  }
}
