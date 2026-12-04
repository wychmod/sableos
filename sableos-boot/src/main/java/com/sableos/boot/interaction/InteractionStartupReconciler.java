package com.sableos.boot.interaction;

import com.sableos.core.interaction.InteractionService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;

/** 022：在 018 把 ACCEPTED/RUNNING 收成 RESTART_INTERRUPTED 之前，先对账等待运行与 DISPATCHING/UNKNOWN 动作。 */
@Order(0)
public final class InteractionStartupReconciler implements ApplicationRunner {

  private static final Logger LOG = LoggerFactory.getLogger(InteractionStartupReconciler.class);

  private final InteractionService interactionService;

  public InteractionStartupReconciler(InteractionService interactionService) {
    this.interactionService = interactionService;
  }

  @Override
  public void run(ApplicationArguments args) {
    try {
      interactionService.reconcileOnStartup();
    } catch (RuntimeException error) {
      LOG.error("交互启动对账失败", error);
    }
  }
}
