package com.sableos.memory.confirmation;

import com.sableos.core.memory.MemoryConfirmationService;
import com.sableos.memory.extraction.MemoryReconciliationProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;

/**
 * 启动期记忆候选对账（027）：扫描遗留 {@code WRITING} / {@code PENDING_RECONCILIATION} 并按探针结论安全收敛。
 *
 * <p>排在 018 运行恢复之后（order 10），确保运行侧对账先行；任何异常只记日志，不阻断启动。
 */
@Order(10)
public final class StartupMemoryReconciler implements ApplicationRunner {

  private static final Logger LOG = LoggerFactory.getLogger(StartupMemoryReconciler.class);

  private final MemoryConfirmationService confirmationService;
  private final MemoryReconciliationProperties properties;

  public StartupMemoryReconciler(
      MemoryConfirmationService confirmationService, MemoryReconciliationProperties properties) {
    this.confirmationService = confirmationService;
    this.properties = properties == null ? MemoryReconciliationProperties.defaults() : properties;
  }

  @Override
  public void run(ApplicationArguments args) {
    if (!properties.startupEnabled()) {
      return;
    }
    try {
      int processed = confirmationService.reconcileUnfinishedOnStartup();
      if (processed > 0) {
        LOG.info("记忆候选启动对账完成：processed={}", processed);
      }
    } catch (RuntimeException error) {
      LOG.error("记忆候选启动对账失败（不影响启动）", error);
    }
  }
}
