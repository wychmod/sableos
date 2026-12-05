package com.sableos.memory.extraction;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 启动期对账配置（027，绑定 {@code sableos.memory.reconciliation.*}）。
 *
 * @param onStartup 启动时是否自动扫描遗留 {@code WRITING} / {@code PENDING_RECONCILIATION} 并尝试对账
 * @param probeEnabled 是否允许执行后端 {@code correlation_id} 回查探针（false 时探针恒返回 INDETERMINATE）
 */
@ConfigurationProperties(prefix = "sableos.memory.reconciliation")
public record MemoryReconciliationProperties(boolean onStartup, boolean probeEnabled) {

  public MemoryReconciliationProperties {
    // 两个开关均为缺省 true：record 的 boolean 默认是 false，这里只显式声明语义，不做翻转。
  }

  /** 默认值：启动对账开启、探针开启。 */
  public static MemoryReconciliationProperties defaults() {
    return new MemoryReconciliationProperties(true, true);
  }
}
