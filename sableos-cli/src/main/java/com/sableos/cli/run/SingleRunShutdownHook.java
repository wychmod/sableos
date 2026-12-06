package com.sableos.cli.run;

import com.sableos.core.run.CancellationToken;
import com.sableos.core.run.SingleRunExitCode;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.IntConsumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * {@code sableos run} 的 SIGINT / SIGTERM 收尾钩子。
 *
 * <p>钩子只负责置信号、取消运行并在有界宽限内等待主线程完成终态写库/写 stdout，随后 {@code halt(130)}。全程不使用 {@code synchronized}，避免
 * JDK 21 虚拟线程被钉住。
 */
public final class SingleRunShutdownHook implements Runnable, AutoCloseable {

  private static final Logger LOG = LoggerFactory.getLogger(SingleRunShutdownHook.class);

  private final CancellationToken cancellationToken;
  private final Duration grace;
  private final IntConsumer haltAction;
  private final CountDownLatch settled = new CountDownLatch(1);
  private final CountDownLatch halted = new CountDownLatch(1);
  private final AtomicBoolean signalTriggered = new AtomicBoolean();
  private final Thread hookThread;

  /**
   * @param cancellationToken 运行取消令牌
   * @param grace 主线程收尾宽限
   * @param haltAction 终态退出动作（生产为 {@code Runtime.getRuntime()::halt}）
   */
  // JVM 的 addShutdownHook API 只接受 Thread，无法改用线程池。
  @SuppressWarnings("PMD.AvoidManuallyCreateThreadRule")
  public SingleRunShutdownHook(
      CancellationToken cancellationToken, Duration grace, IntConsumer haltAction) {
    this.cancellationToken = Objects.requireNonNull(cancellationToken, "cancellationToken 不能为空");
    this.grace = grace == null || grace.isNegative() ? Duration.ofSeconds(3) : grace;
    this.haltAction = Objects.requireNonNull(haltAction, "haltAction 不能为空");
    this.hookThread = new Thread(this, "sableos-run-shutdown");
  }

  /** 注册到 JVM；返回句柄供正常路径摘除。 */
  public static SingleRunShutdownHook install(
      CancellationToken cancellationToken, Duration grace, IntConsumer haltAction) {
    SingleRunShutdownHook hook = new SingleRunShutdownHook(cancellationToken, grace, haltAction);
    Runtime.getRuntime().addShutdownHook(hook.hookThread);
    return hook;
  }

  @Override
  public void run() {
    signalTriggered.set(true);
    cancellationToken.cancel(CancellationToken.Cause.USER_CANCELLED);
    try {
      if (!settled.await(grace.toMillis(), TimeUnit.MILLISECONDS)) {
        LOG.warn("信号收尾宽限已耗尽，强制 halt({})", SingleRunExitCode.CANCELLED.code());
      }
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      LOG.warn("信号收尾等待被中断，强制 halt({})", SingleRunExitCode.CANCELLED.code());
    }
    haltAction.accept(SingleRunExitCode.CANCELLED.code());
    halted.countDown();
  }

  /** 主线程写完终态并关闭上下文后调用。 */
  public void settle() {
    settled.countDown();
  }

  /** 本进程是否收到取消信号。 */
  public boolean signalTriggered() {
    return signalTriggered.get();
  }

  /** 信号路径阻塞主线程，直到钩子执行 halt（生产环境不会返回）。 */
  public void awaitHalted() {
    while (true) {
      try {
        halted.await();
        return;
      } catch (InterruptedException interrupted) {
        // 保持等待：不能让主线程返回 SableOsCli.main 后再次调用 System.exit。
      }
    }
  }

  /** 正常路径摘除钩子；JVM 已在关停时忽略。 */
  public void uninstall() {
    try {
      Runtime.getRuntime().removeShutdownHook(hookThread);
    } catch (IllegalStateException ignored) {
      // JVM 已在 shutdown 中，钩子即将执行。
    }
  }

  @Override
  public void close() {
    uninstall();
  }
}
