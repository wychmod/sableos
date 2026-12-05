package com.sableos.memory.extraction;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 自动记忆候选提取的实例级配置（027，绑定 {@code sableos.memory.extraction.*}）。
 *
 * <p>默认关闭：必须实例级总开关与 Agent 级 {@code memory_extraction.enabled} 同时为真才会触发。
 *
 * @param enabled 实例级总开关（默认 false）
 * @param maxConcurrency 后台提取最大并发数（≥ 1，默认 4）
 * @param queueCapacity 有界等待队列容量（≥ 1，默认 128；满时非阻塞丢弃，不阻塞主运行）
 * @param timeout 单次提取调用超时上限（默认 30s）
 * @param provider 实例级默认提取 Provider 名（空白则回退 Agent 自身 provider）
 * @param model 实例级默认提取模型名（空白则回退 Agent 自身 model）
 */
@ConfigurationProperties(prefix = "sableos.memory.extraction")
public record MemoryExtractionProperties(
    boolean enabled,
    int maxConcurrency,
    int queueCapacity,
    Duration timeout,
    String provider,
    String model) {

  /** 默认并发。 */
  public static final int DEFAULT_MAX_CONCURRENCY = 4;

  /** 默认队列容量。 */
  public static final int DEFAULT_QUEUE_CAPACITY = 128;

  /** 默认超时。 */
  public static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(30);

  public MemoryExtractionProperties {
    if (maxConcurrency <= 0) {
      maxConcurrency = DEFAULT_MAX_CONCURRENCY;
    }
    if (queueCapacity <= 0) {
      queueCapacity = DEFAULT_QUEUE_CAPACITY;
    }
    if (timeout == null || timeout.isNegative() || timeout.isZero()) {
      timeout = DEFAULT_TIMEOUT;
    }
    provider = provider == null ? "" : provider.trim();
    model = model == null ? "" : model.trim();
  }

  /** 全部默认值（关闭）。 */
  public static MemoryExtractionProperties defaults() {
    return new MemoryExtractionProperties(
        false, DEFAULT_MAX_CONCURRENCY, DEFAULT_QUEUE_CAPACITY, DEFAULT_TIMEOUT, "", "");
  }
}
