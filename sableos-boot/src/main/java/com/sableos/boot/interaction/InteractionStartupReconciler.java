package com.sableos.boot.interaction;

import com.sableos.core.interaction.InteractionService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;

/** 022：应用就绪后对账 WAITING_INPUT 运行与 DISPATCHING/UNKNOWN 动作。 */
public final class InteractionStartupReconciler {

  private static final Logger LOG = LoggerFactory.getLogger(InteractionStartupReconciler.class);

  private final InteractionService interactionService;

  public InteractionStartupReconciler(InteractionService interactionService) {
    this.interactionService = interactionService;
  }

  @EventListener(ApplicationReadyEvent.class)
  public void onReady() {
    try {
      interactionService.reconcileOnStartup();
    } catch (RuntimeException error) {
      LOG.error("交互启动对账失败", error);
    }
  }
}
