package com.sableos.memory.extraction;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 启动期对账配置（027，绑定 {@code sableos.memory.reconciliation.*}）。
 *
 * <p><b>为什么用包装类型</b>：record 的原始 {@code boolean} 在配置缺席时绑定为 {@code false}，与「默认开启」的契约相反—— 曾导致启动对账与
 * Mem0 探针在零配置部署下静默全关（崩溃后遗留 {@code WRITING} 永不回退）。
 *
 * @param onStartup 启动时是否自动扫描遗留 {@code WRITING} / {@code PENDING_RECONCILIATION} 并尝试对账（默认 true）
 * @param probeEnabled 是否允许执行后端 {@code correlation_id} 回查探针（默认 true；显式置 false 时探针恒返回 INDETERMINATE）
 */
@ConfigurationProperties(prefix = "sableos.memory.reconciliation")
public record MemoryReconciliationProperties(Boolean onStartup, Boolean probeEnabled) {

  /** 缺省即开启，显式 {@code false} 才关闭。 */
  public MemoryReconciliationProperties {
    onStartup = onStartup == null ? Boolean.TRUE : onStartup;
    probeEnabled = probeEnabled == null ? Boolean.TRUE : probeEnabled;
  }

  /** 启动对账是否开启。 */
  public boolean startupEnabled() {
    return Boolean.TRUE.equals(onStartup);
  }

  /** 回查探针是否可用。 */
  public boolean probeAllowed() {
    return Boolean.TRUE.equals(probeEnabled);
  }

  /** 默认值：启动对账开启、探针开启。 */
  public static MemoryReconciliationProperties defaults() {
    return new MemoryReconciliationProperties(Boolean.TRUE, Boolean.TRUE);
  }
}
