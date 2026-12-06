package com.sableos.core.recovery;

import com.sableos.core.run.CancellationToken;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * JDK 21 虚拟线程安全的可取消等待实现。
 *
 * <p>使用 {@link ReentrantLock} + {@link Condition}，严禁 {@code synchronized} / {@code
 * Object.wait}；取消回调只做信号唤醒， 不在锁内执行任何阻塞 IO。
 */
public final class InterruptibleRecoverySleeper implements RecoverySleeper {

  private static final Logger LOG = LoggerFactory.getLogger(InterruptibleRecoverySleeper.class);

  private final Clock clock;
  private final ReentrantLock lock = new ReentrantLock();
  private final Condition woken = lock.newCondition();

  public InterruptibleRecoverySleeper(Clock clock) {
    this.clock = Objects.requireNonNull(clock, "clock 不能为空");
  }

  @Override
  public boolean await(Duration duration, Instant deadlineAt, CancellationToken cancellationToken) {
    if (duration == null || duration.isNegative() || duration.isZero()) {
      return !cancelled(cancellationToken) && beforeDeadline(deadlineAt);
    }
    Instant target = clock.instant().plus(duration);
    if (deadlineAt != null && target.isAfter(deadlineAt)) {
      target = deadlineAt;
    }
    AutoCloseable hook =
        cancellationToken == null ? null : cancellationToken.onCancel(this::signalWakeup);
    try {
      while (true) {
        if (cancelled(cancellationToken) || !beforeDeadline(deadlineAt)) {
          return false;
        }
        Instant now = clock.instant();
        if (!now.isBefore(target)) {
          return true;
        }
        long nanos = Duration.between(now, target).toNanos();
        if (deadlineAt != null) {
          long untilDeadline = Duration.between(now, deadlineAt).toNanos();
          if (untilDeadline < nanos) {
            nanos = untilDeadline;
          }
        }
        if (nanos <= 0L) {
          continue;
        }
        lock.lock();
        try {
          if (cancelled(cancellationToken) || !beforeDeadline(deadlineAt)) {
            return false;
          }
          long remaining = woken.awaitNanos(nanos);
          if (remaining <= 0L && !clock.instant().isBefore(target)) {
            return true;
          }
        } finally {
          lock.unlock();
        }
      }
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      return false;
    } finally {
      closeQuietly(hook);
    }
  }

  private void signalWakeup() {
    lock.lock();
    try {
      woken.signalAll();
    } finally {
      lock.unlock();
    }
  }

  private boolean beforeDeadline(Instant deadlineAt) {
    return deadlineAt == null || clock.instant().isBefore(deadlineAt);
  }

  private static boolean cancelled(CancellationToken token) {
    return token != null && token.isCancelled();
  }

  private static void closeQuietly(AutoCloseable hook) {
    if (hook == null) {
      return;
    }
    try {
      hook.close();
    } catch (Exception failure) {
      LOG.debug("恢复等待取消回调注销失败：type={}", failure.getClass().getName());
    }
  }
}
