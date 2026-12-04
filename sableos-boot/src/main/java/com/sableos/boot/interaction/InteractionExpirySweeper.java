package com.sableos.boot.interaction;

import com.sableos.core.interaction.InteractionService;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** 022：固定间隔扫描到期等待请求，收敛为 EXPIRED 并结束对应运行。 */
public final class InteractionExpirySweeper {

  private static final Logger LOG = LoggerFactory.getLogger(InteractionExpirySweeper.class);
  private static final long SWEEP_INTERVAL_SECONDS = 2L;
  private static final int SWEEP_BATCH_SIZE = 100;

  private final InteractionService interactionService;
  private ScheduledExecutorService executor;

  public InteractionExpirySweeper(InteractionService interactionService) {
    this.interactionService = interactionService;
  }

  @PostConstruct
  @SuppressWarnings("PMD.ThreadPoolCreationRule") // 单守护线程定时扫描，无池参数可配，非 P3C 针对的固定线程池反模式。
  public void start() {
    executor =
        Executors.newSingleThreadScheduledExecutor(
            runnable -> {
              Thread thread = new Thread(runnable, "interaction-expiry");
              thread.setDaemon(true);
              return thread;
            });
    executor.scheduleWithFixedDelay(
        this::sweepSafely, SWEEP_INTERVAL_SECONDS, SWEEP_INTERVAL_SECONDS, TimeUnit.SECONDS);
  }

  @PreDestroy
  public void stop() {
    if (executor != null) {
      executor.shutdownNow();
    }
  }

  private void sweepSafely() {
    try {
      int expired = interactionService.sweepExpired(SWEEP_BATCH_SIZE);
      if (expired > 0) {
        LOG.info("交互到期收敛：{} 条", expired);
      }
    } catch (RuntimeException error) {
      LOG.warn("交互到期扫描失败", error);
    }
  }
}
