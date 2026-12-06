package com.sableos.cli.run;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.run.CancellationToken;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class SingleRunShutdownHookTest {

  @Test
  void signalCancelsRunSettlesAndHalts130() throws Exception {
    CancellationToken token = new CancellationToken();
    AtomicInteger halted = new AtomicInteger(-1);
    CountDownLatch haltCalled = new CountDownLatch(1);
    SingleRunShutdownHook hook =
        new SingleRunShutdownHook(
            token,
            Duration.ofSeconds(1),
            code -> {
              halted.set(code);
              haltCalled.countDown();
            });

    hook.settle();
    hook.run();

    assertThat(token.isCancelled()).isTrue();
    assertThat(token.cause()).isEqualTo(CancellationToken.Cause.USER_CANCELLED);
    assertThat(hook.signalTriggered()).isTrue();
    assertThat(haltCalled.await(1, TimeUnit.SECONDS)).isTrue();
    assertThat(halted.get()).isEqualTo(130);
    hook.awaitHalted();
  }

  @Test
  void graceBoundsWaitWhenMainThreadNeverSettles() throws Exception {
    CancellationToken token = new CancellationToken();
    CountDownLatch haltCalled = new CountDownLatch(1);
    SingleRunShutdownHook hook =
        new SingleRunShutdownHook(token, Duration.ofMillis(80), code -> haltCalled.countDown());
    long started = System.nanoTime();

    Thread.ofVirtual().start(hook);

    assertThat(haltCalled.await(2, TimeUnit.SECONDS)).isTrue();
    long elapsedMs = (System.nanoTime() - started) / 1_000_000L;
    assertThat(elapsedMs).isGreaterThanOrEqualTo(50L);
    assertThat(token.cause()).isEqualTo(CancellationToken.Cause.USER_CANCELLED);
  }

  @Test
  void settleReleasesMainPathBeforeGraceExpires() throws Exception {
    CancellationToken token = new CancellationToken();
    CountDownLatch haltCalled = new CountDownLatch(1);
    SingleRunShutdownHook hook =
        new SingleRunShutdownHook(token, Duration.ofSeconds(5), code -> haltCalled.countDown());
    Thread thread = Thread.ofVirtual().start(hook);
    Thread.sleep(30);
    long started = System.nanoTime();
    hook.settle();

    assertThat(haltCalled.await(1, TimeUnit.SECONDS)).isTrue();
    assertThat((System.nanoTime() - started) / 1_000_000L).isLessThan(2_000L);
    thread.join(1_000);
  }

  @Test
  void zeroGraceDoesNotBlockForever() throws Exception {
    CountDownLatch haltCalled = new CountDownLatch(1);
    SingleRunShutdownHook hook =
        new SingleRunShutdownHook(
            new CancellationToken(), Duration.ZERO, code -> haltCalled.countDown());
    Thread thread = Thread.ofVirtual().start(hook);
    assertThat(haltCalled.await(1, TimeUnit.SECONDS)).isTrue();
    thread.join(1_000);
  }
}
