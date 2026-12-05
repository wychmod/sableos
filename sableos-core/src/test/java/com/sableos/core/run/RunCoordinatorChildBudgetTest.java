package com.sableos.core.run;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.delegation.MemoryRunStore;
import com.sableos.core.security.SensitiveDataSanitizer;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 023：同步委派期间父运行预算暂停、子运行活跃时间并入父预算且不重置。 */
class RunCoordinatorChildBudgetTest {

  private final MutableClock clock = new MutableClock(Instant.parse("2026-01-01T00:00:00Z"));
  private final MemoryRunStore store = new MemoryRunStore();
  private final RunEventBus bus = new RunEventBus(32);
  private final RunCoordinator coordinator =
      new RunCoordinator(
          store, bus, clock, Duration.ofSeconds(60), new SensitiveDataSanitizer(List.of()), false);

  @AfterEach
  void tearDown() {
    coordinator.close();
  }

  @Test
  @DisplayName("子暂停期间父运行不被看门狗超时；子活跃时间并入父预算后按剩余时间继续")
  void childPauseSharesBudgetWithoutDoubleCounting() {
    String runId = accept("run-parent");
    clock.advance(Duration.ofSeconds(5));
    assertThat(coordinator.pauseForChild(runId)).isTrue();
    assertThat(coordinator.remainingActiveBudgetMs(runId)).isEqualTo(55_000L);

    // 子运行执行 25 秒（活跃）——父运行期间不计时。
    clock.advance(Duration.ofSeconds(25));
    coordinator.sweepExpiredRuns();
    assertThat(coordinator.find(runId).orElseThrow().status()).isEqualTo(RunStatus.RUNNING);

    assertThat(coordinator.resumeFromChild(runId, 25_000L)).isTrue();
    assertThat(coordinator.remainingActiveBudgetMs(runId)).isEqualTo(30_000L);

    // 父运行恢复后只剩 30 秒预算。
    clock.advance(Duration.ofSeconds(29));
    coordinator.sweepExpiredRuns();
    assertThat(coordinator.find(runId).orElseThrow().status()).isEqualTo(RunStatus.RUNNING);
    clock.advance(Duration.ofSeconds(2));
    coordinator.sweepExpiredRuns();
    assertThat(coordinator.find(runId).orElseThrow().status()).isEqualTo(RunStatus.TIMED_OUT);
  }

  @Test
  @DisplayName("子暂停期间父运行进入等待：恢复等待后预算仍保持暂停，子结束后才重启活动段")
  void waitingWhileChildPausedKeepsBudgetPaused() {
    String runId = accept("run-parent-waiting");
    assertThat(coordinator.pauseForChild(runId)).isTrue();
    assertThat(
            coordinator.markWaiting(runId, "req-1", "{\"origin\":\"CHILD_WORK_ORDER\"}", Map.of()))
        .isTrue();

    // 等人期推进 90 秒不触发超时。
    clock.advance(Duration.ofSeconds(90));
    coordinator.sweepExpiredRuns();
    assertThat(coordinator.find(runId).orElseThrow().status()).isEqualTo(RunStatus.WAITING_INPUT);

    assertThat(coordinator.resumeFromWaiting(runId, "req-1", Map.of())).isTrue();
    assertThat(coordinator.find(runId).orElseThrow().status()).isEqualTo(RunStatus.RUNNING);
    // 落库截止时间必须是真实值，不能把子暂停期间内存里的 Instant.MAX 写进时间戳列。
    assertThat(coordinator.find(runId).orElseThrow().deadlineAt())
        .isNotEqualTo(Instant.MAX)
        .isEqualTo(clock.instant().plus(Duration.ofSeconds(60)));

    // 子运行仍在执行：父运行仍处于子暂停，恢复后并入 10 秒子活跃时间。
    assertThat(coordinator.resumeFromChild(runId, 10_000L)).isTrue();
    assertThat(coordinator.remainingActiveBudgetMs(runId)).isEqualTo(50_000L);
  }

  @Test
  @DisplayName("重复暂停 / 重复恢复都被拒绝（幂等）")
  void pauseAndResumeAreIdempotent() {
    String runId = accept("run-parent-idem");
    assertThat(coordinator.pauseForChild(runId)).isTrue();
    assertThat(coordinator.pauseForChild(runId)).isFalse();
    assertThat(coordinator.resumeFromChild(runId, 1_000L)).isTrue();
    assertThat(coordinator.resumeFromChild(runId, 1_000L)).isFalse();
  }

  private String accept(String runId) {
    String actual =
        coordinator.accept(
            new RunCoordinator.Request(
                "web:u:agent", "agent", "web_stream", RunMode.NORMAL, "u", "trace", null, null),
            runId);
    coordinator.markRunning(actual);
    return actual;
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
}
