package com.sableos.core.recovery;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.run.CancellationToken;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 032：虚拟线程安全的有界可取消等待。 */
class InterruptibleRecoverySleeperTest {

  private final InterruptibleRecoverySleeper sleeper =
      new InterruptibleRecoverySleeper(Clock.systemUTC());

  @Test
  @DisplayName("零等待在未取消且未超截止时立即成功")
  void zeroWaitSucceedsImmediately() {
    Instant deadline = Instant.now().plusSeconds(5);

    assertThat(sleeper.await(Duration.ZERO, deadline, new CancellationToken())).isTrue();
  }

  @Test
  @DisplayName("进入等待前已取消时立即返回 false")
  void alreadyCancelledReturnsFalse() {
    CancellationToken token = new CancellationToken();
    token.cancel(CancellationToken.Cause.USER_CANCELLED);
    Instant deadline = Instant.now().plusSeconds(5);

    long started = System.nanoTime();
    boolean result = sleeper.await(Duration.ofSeconds(10), deadline, token);
    long elapsedMs = (System.nanoTime() - started) / 1_000_000;

    assertThat(result).isFalse();
    assertThat(elapsedMs).isLessThan(1_000);
  }

  @Test
  @DisplayName("截止时间已过时立即返回 false")
  void pastDeadlineReturnsFalse() {
    Instant deadline = Instant.now().minusSeconds(1);

    assertThat(sleeper.await(Duration.ofSeconds(1), deadline, new CancellationToken())).isFalse();
  }

  @Test
  @DisplayName("等待中取消会在毫秒级唤醒并返回 false")
  void cancelWakesUpWaiterQuickly() throws Exception {
    CancellationToken token = new CancellationToken();
    Instant deadline = Instant.now().plusSeconds(30);
    CountDownLatch started = new CountDownLatch(1);
    AtomicBoolean result = new AtomicBoolean(true);
    Thread waiter =
        new Thread(
            () -> {
              started.countDown();
              result.set(sleeper.await(Duration.ofSeconds(20), deadline, token));
            },
            "recovery-sleeper-test");
    waiter.start();
    assertThat(started.await(1, TimeUnit.SECONDS)).isTrue();
    Thread.sleep(100);

    long startedAt = System.nanoTime();
    token.cancel(CancellationToken.Cause.USER_CANCELLED);
    waiter.join(2_000);
    long elapsedMs = (System.nanoTime() - startedAt) / 1_000_000;

    assertThat(waiter.isAlive()).isFalse();
    assertThat(result).isFalse();
    assertThat(elapsedMs).isLessThan(1_000);
  }

  @Test
  @DisplayName("线程中断会恢复中断标记并返回 false")
  void interruptReturnsFalseAndRestoresFlag() throws Exception {
    CancellationToken token = new CancellationToken();
    Instant deadline = Instant.now().plusSeconds(30);
    CountDownLatch started = new CountDownLatch(1);
    AtomicBoolean result = new AtomicBoolean(true);
    AtomicBoolean interruptedFlag = new AtomicBoolean();
    Thread waiter =
        new Thread(
            () -> {
              started.countDown();
              result.set(sleeper.await(Duration.ofSeconds(20), deadline, token));
              interruptedFlag.set(Thread.currentThread().isInterrupted());
            },
            "recovery-sleeper-interrupt-test");
    waiter.start();
    assertThat(started.await(1, TimeUnit.SECONDS)).isTrue();
    Thread.sleep(100);

    waiter.interrupt();
    waiter.join(2_000);

    assertThat(result).isFalse();
    assertThat(interruptedFlag).isTrue();
  }
}
