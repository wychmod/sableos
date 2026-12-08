package com.sableos.core.run;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.security.SensitiveDataSanitizer;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 035 US1 / TC-035-01~04：正常答完、撞满轮数、取消、超时四种收尾在 {@code terminalReason} 与唯一 {@code RUN_TERMINAL} 上可区分。
 *
 * <p>本类只钉协调器的终态写入口径；模型侧「最后一轮自然收尾仍算 NATURAL」由 {@code ReActLoopStopReasonTest} 覆盖， 两条链路合并起来才是完整的
 * FR-001 ~ FR-004。
 */
class RunStopReasonTest {

  private static final Instant START = Instant.parse("2026-12-08T00:00:00Z");

  @Test
  @DisplayName("自然答完写入 COMPLETED，保持 018 既有取值")
  void naturalCompletionKeepsCompletedReason() {
    Harness harness = new Harness();
    String runId = harness.accept();

    RunRecord record = harness.coordinator.complete(runId, RunStopReason.NATURAL);

    assertThat(record.status()).isEqualTo(RunStatus.COMPLETED);
    assertThat(record.terminalReason()).isEqualTo("COMPLETED");
    assertThat(harness.terminalEvents(runId)).hasSize(1);
  }

  @Test
  @DisplayName("撞满轮数写入 MAX_ITERATIONS，与自然答完可区分")
  void maxIterationsWritesDistinctReason() {
    Harness harness = new Harness();
    String runId = harness.accept();

    RunRecord record = harness.coordinator.complete(runId, RunStopReason.MAX_ITERATIONS);

    assertThat(record.status()).isEqualTo(RunStatus.COMPLETED);
    assertThat(record.terminalReason()).isEqualTo("MAX_ITERATIONS");
    List<RunEvent> terminals = harness.terminalEvents(runId);
    assertThat(terminals).hasSize(1);
    assertThat(terminals.getFirst().payload().get("terminalReason")).isEqualTo("MAX_ITERATIONS");
  }

  @Test
  @DisplayName("重复失败提前收尾：原因可辨识，工具调用 ID 与脱敏摘要在终态可回查")
  void repeatedFailureKeepsDetailInTerminalRecord() {
    Harness harness = new Harness();
    String runId = harness.accept();
    String detail = "toolCallId=c-3 tool=grep consecutive=3 failure=路径不存在";

    RunRecord record = harness.coordinator.complete(runId, RunStopReason.REPEATED_FAILURE, detail);

    assertThat(record.status()).isEqualTo(RunStatus.COMPLETED);
    assertThat(record.terminalReason()).isEqualTo("REPEATED_FAILURE");
    assertThat(record.errorMessage()).contains("toolCallId=c-3").contains("路径不存在");
    List<RunEvent> terminals = harness.terminalEvents(runId);
    assertThat(terminals).hasSize(1);
    assertThat(terminals.getFirst().payload().get("terminalReason")).isEqualTo("REPEATED_FAILURE");
  }

  @Test
  @DisplayName("明细只服务于重复失败原因：自然答完 / 撞满轮数不会把明细写进 errorMessage")
  void detailIsDroppedForNonRepeatedFailureReasons() {
    Harness natural = new Harness();
    String naturalRun = natural.accept();
    RunRecord naturalRecord =
        natural.coordinator.complete(naturalRun, RunStopReason.NATURAL, "不应出现");
    assertThat(naturalRecord.errorMessage()).isNull();

    Harness maxed = new Harness();
    String maxedRun = maxed.accept();
    RunRecord maxedRecord =
        maxed.coordinator.complete(maxedRun, RunStopReason.MAX_ITERATIONS, "不应出现");
    assertThat(maxedRecord.errorMessage()).isNull();
    assertThat(maxedRecord.terminalReason()).isEqualTo("MAX_ITERATIONS");
  }

  @Test
  @DisplayName("重复失败明细写入前同样脱敏与 CRLF 净化")
  void repeatedFailureDetailIsSanitizedAndSingleLine() {
    Harness harness = new Harness();
    String runId = harness.accept();

    RunRecord record =
        harness.coordinator.complete(
            runId, RunStopReason.REPEATED_FAILURE, "token=sk-live-abc\n下一行");

    // 换行被替换为下划线（018 的终态净化口径），明细保持单行。
    assertThat(record.errorMessage()).doesNotContain("\n").contains("下一行");
  }

  @Test
  @DisplayName("取消路径的 USER_CANCELLED 不被 035 改动")
  void cancellationReasonIsUnchanged() {
    Harness harness = new Harness();
    String runId = harness.accept();
    harness.coordinator.markRunning(runId);

    RunCoordinator.CancelOutcome outcome = harness.coordinator.cancel(runId);

    assertThat(outcome.record().status()).isEqualTo(RunStatus.CANCELLED);
    assertThat(outcome.record().terminalReason()).isEqualTo("USER_CANCELLED");
    assertThat(harness.terminalEvents(runId)).hasSize(1);
  }

  @Test
  @DisplayName("超时路径的 DEADLINE_EXCEEDED 不被 035 改动")
  void timeoutReasonIsUnchanged() {
    Harness harness = new Harness();
    String runId = harness.accept();
    harness.clock.advance(Duration.ofSeconds(61));

    harness.coordinator.sweepExpiredRuns();

    RunRecord record = harness.coordinator.find(runId).orElseThrow();
    assertThat(record.status()).isEqualTo(RunStatus.TIMED_OUT);
    assertThat(record.terminalReason()).isEqualTo("DEADLINE_EXCEEDED");
    assertThat(harness.terminalEvents(runId)).hasSize(1);
  }

  @Test
  @DisplayName("取消后迟到的 complete 不覆盖既有终态，也不发第二条终态事件")
  void lateCompleteAfterCancelKeepsSingleTerminal() throws Exception {
    Harness harness = new Harness();
    String runId = harness.accept();
    harness.coordinator.markRunning(runId);

    ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
    try {
      Future<RunCoordinator.CancelOutcome> cancelled =
          workers.submit(() -> harness.coordinator.cancel(runId));
      assertThat(cancelled.get(5, TimeUnit.SECONDS).record().terminalReason())
          .isEqualTo("USER_CANCELLED");

      RunRecord late = harness.coordinator.complete(runId, RunStopReason.MAX_ITERATIONS);

      assertThat(late.status()).isEqualTo(RunStatus.CANCELLED);
      assertThat(late.terminalReason()).isEqualTo("USER_CANCELLED");
    } finally {
      workers.shutdownNow();
      harness.close();
    }
    assertThat(harness.terminalEvents(runId)).hasSize(1);
  }

  /** 每个用例一套独立协调器：终端事件按 runId 汇总，互不干扰。 */
  private static final class Harness {

    private final MutableClock clock = new MutableClock(START);
    private final List<RunEvent> events = new CopyOnWriteArrayList<>();
    private final RunEventBus bus = new RunEventBus(64);
    private final RunCoordinator coordinator =
        new RunCoordinator(
            new RunStoreStub(),
            bus,
            clock,
            Duration.ofSeconds(60),
            new SensitiveDataSanitizer(List.of()),
            false);

    private String accept() {
      String runId =
          coordinator.accept(
              new RunCoordinator.Request(
                  "cli:u:a", "a", "web_stream", RunMode.NORMAL, "u", "trace", null, null));
      // 订阅必须在 publishAccepted 之前挂上，否则拿不到后续事件。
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
      coordinator.publishAccepted(runId);
      return runId;
    }

    private List<RunEvent> terminalEvents(String runId) {
      return events.stream()
          .filter(event -> event.runId().equals(runId))
          .filter(event -> event.type() == RunEventType.RUN_TERMINAL)
          .toList();
    }

    private void close() {
      coordinator.close();
    }
  }
}
