package com.sableos.boot.tool;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 021：单轮只读工具并发的配置（{@code sableos.tool.parallel.max-concurrency}）。
 *
 * <p>默认 4，最小 1（1 等价全串行）；非法值在启动期快速失败，不静默回落。
 */
@ConfigurationProperties("sableos.tool.parallel")
public class ToolParallelProperties {

  /** 缺省并发度。 */
  public static final int DEFAULT_MAX_CONCURRENCY = 4;

  private int maxConcurrency = DEFAULT_MAX_CONCURRENCY;

  public int getMaxConcurrency() {
    return maxConcurrency;
  }

  /**
   * 设置并发度。
   *
   * @param maxConcurrency 正整数，否则抛 {@link IllegalArgumentException}
   */
  public void setMaxConcurrency(int maxConcurrency) {
    if (maxConcurrency < 1) {
      throw new IllegalArgumentException(
          "sableos.tool.parallel.max-concurrency 必须 ≥ 1，实际为 " + maxConcurrency);
    }
    this.maxConcurrency = maxConcurrency;
  }
}
