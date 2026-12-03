package com.sableos.core.run;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;

/** 一次运行的取消标志。回调在锁外执行，避免在锁里做阻塞 IO。 */
public final class CancellationToken {

  /** 取消原因。 */
  public enum Cause {
    NONE,
    USER_CANCELLED,
    TIMED_OUT
  }

  private final AtomicReference<Cause> cause = new AtomicReference<>(Cause.NONE);
  private final CopyOnWriteArrayList<Runnable> callbacks = new CopyOnWriteArrayList<>();
  private final ReentrantLock lock = new ReentrantLock();

  public boolean isCancelled() {
    return cause.get() != Cause.NONE;
  }

  public Cause cause() {
    return cause.get();
  }

  /**
   * 首次取消返回 true 并触发已注册回调。重复调用返回 false。
   *
   * @param next 取消原因，不能是 {@link Cause#NONE}
   */
  public boolean cancel(Cause next) {
    if (next == null || next == Cause.NONE) {
      throw new IllegalArgumentException("取消原因不能为空");
    }
    if (!cause.compareAndSet(Cause.NONE, next)) {
      return false;
    }
    List<Runnable> snapshot = List.copyOf(callbacks);
    callbacks.clear();
    for (Runnable callback : snapshot) {
      callback.run();
    }
    return true;
  }

  /** 注册回调。若已经取消，立刻在锁外执行。 */
  public AutoCloseable onCancel(Runnable callback) {
    if (callback == null) {
      throw new IllegalArgumentException("callback 不能为空");
    }
    boolean already;
    lock.lock();
    try {
      already = isCancelled();
      if (!already) {
        callbacks.add(callback);
      }
    } finally {
      lock.unlock();
    }
    if (already) {
      callback.run();
    }
    return () -> callbacks.remove(callback);
  }

  /** 已取消时按原因抛出对应的运行异常。 */
  public void throwIfCancelled() {
    Cause current = cause.get();
    if (current == Cause.USER_CANCELLED) {
      throw new RunCancelledException("运行已取消");
    }
    if (current == Cause.TIMED_OUT) {
      throw new RunTimedOutException("运行超过受理时限");
    }
  }
}
