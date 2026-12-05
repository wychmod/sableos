package com.sableos.memory.extraction;

import com.sableos.core.memory.MemoryExtractor;
import com.sableos.core.run.RuntimeContextSnapshot;
import jakarta.annotation.PreDestroy;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 有界异步候选提取执行器（027）。
 *
 * <p><b>为什么不注册第二个 {@code TaskDecorator}</b>：AGENTS.md §5.2 规定全容器只允许 {@code ObservabilityConfig} 那一个
 * {@code TaskDecorator}；本类改用 018 {@link RuntimeContextSnapshot} 在提交线程捕获上下文、在工作线程显式安装并恢复， 零 {@code
 * InheritableThreadLocal}。
 *
 * <p><b>有界与不反压</b>：固定数量的虚拟线程消费一个 {@link ArrayBlockingQueue}；队列满时提交方非阻塞丢弃并记告警， 绝不阻塞主运行。并发上限由 {@link
 * Semaphore} 二次兜底，避免上游突发会话耗尽 LLM 配额。
 *
 * <p><b>隔离</b>：工作线程内捕获的一切 {@link Throwable} 只记日志，绝不回流到主运行。
 */
public class MemoryExtractionExecutor implements AutoCloseable {

  private static final Logger LOG = LoggerFactory.getLogger(MemoryExtractionExecutor.class);

  private static final long LOCK_SLICE_MS = 50L;

  private final BlockingQueue<Task> queue;
  private final Semaphore permits;
  private final Thread[] workers;
  private final int totalPermits;
  private final AtomicBoolean running = new AtomicBoolean(true);
  private final AtomicLong droppedCount = new AtomicLong();

  /**
   * @param maxConcurrency 并发上限（≥ 1）
   * @param queueCapacity 等待队列容量（≥ 1）
   */
  public MemoryExtractionExecutor(int maxConcurrency, int queueCapacity) {
    int concurrency = Math.max(1, maxConcurrency);
    int capacity = Math.max(1, queueCapacity);
    this.queue = new ArrayBlockingQueue<>(capacity);
    this.permits = new Semaphore(concurrency);
    this.totalPermits = concurrency;
    this.workers = new Thread[concurrency];
    for (int i = 0; i < concurrency; i++) {
      Thread worker =
          Thread.ofVirtual().name("sableos-memory-extract-" + i).start(this::consumeLoop);
      workers[i] = worker;
    }
  }

  /**
   * 非阻塞提交一个提取任务。
   *
   * @param snapshot 提交线程捕获的六份上下文
   * @param runnable 实际提取逻辑
   * @return 是否成功入队
   */
  public boolean submit(RuntimeContextSnapshot snapshot, Runnable runnable) {
    if (!running.get()) {
      return false;
    }
    if (!queue.offer(
        new Task(snapshot == null ? RuntimeContextSnapshot.capture() : snapshot, runnable))) {
      long dropped = droppedCount.incrementAndGet();
      LOG.warn("记忆提取队列已满，本次提交非阻塞丢弃：droppedTotal={}", dropped);
      return false;
    }
    return true;
  }

  /** 已丢弃的提交数（指标口径）。 */
  public long droppedCount() {
    return droppedCount.get();
  }

  private void consumeLoop() {
    while (running.get()) {
      Task task = poll();
      if (task == null) {
        continue;
      }
      // 并发上限二次兜底：拿不到许可就稍后重试，期间仍响应停机。
      if (!acquirePermit()) {
        continue;
      }
      try (RuntimeContextSnapshot.Scope ignored = task.snapshot().openInCurrentThread()) {
        task.runnable().run();
      } catch (Throwable failure) {
        // 提取失败绝不影响主运行：这里只记日志，绝不向上抛。
        LOG.warn("记忆候选提取任务失败（已隔离）：reason={}", safeMessage(failure));
      } finally {
        permits.release();
      }
    }
  }

  private Task poll() {
    try {
      return queue.poll(LOCK_SLICE_MS, TimeUnit.MILLISECONDS);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      return null;
    }
  }

  private boolean acquirePermit() {
    while (running.get()) {
      try {
        if (permits.tryAcquire(LOCK_SLICE_MS, TimeUnit.MILLISECONDS)) {
          return true;
        }
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        return false;
      }
    }
    return false;
  }

  /** 供测试同步等待：在给定超时内等到队列清空且所有许可归还（即无在途任务）。 */
  public boolean awaitIdle(long timeoutMillis) {
    long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
    while (System.nanoTime() < deadline) {
      if (queue.isEmpty() && permits.availablePermits() == totalPermits) {
        return true;
      }
      try {
        Thread.sleep(10L);
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        return false;
      }
    }
    return queue.isEmpty() && permits.availablePermits() == totalPermits;
  }

  @Override
  @PreDestroy
  public void close() {
    running.set(false);
    for (Thread worker : workers) {
      if (worker != null) {
        worker.interrupt();
      }
    }
  }

  private static String safeMessage(Throwable failure) {
    String message = failure.getMessage();
    return message == null ? failure.getClass().getSimpleName() : message.replaceAll("[\r\n]", "_");
  }

  /** 一次待执行提取：捕获的上下文 + 实际逻辑。 */
  private record Task(RuntimeContextSnapshot snapshot, Runnable runnable) {}

  /** 供 {@link LlmMemoryExtractor} 复用的提交结果语义。 */
  public static MemoryExtractor.SubmitOutcome toOutcome(boolean accepted) {
    return accepted
        ? MemoryExtractor.SubmitOutcome.SUBMITTED
        : MemoryExtractor.SubmitOutcome.SKIPPED_QUEUE_FULL;
  }
}
