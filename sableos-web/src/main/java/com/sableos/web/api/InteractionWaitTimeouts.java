package com.sableos.web.api;

import com.sableos.core.interaction.InteractionPolicy;
import java.time.Duration;

/** 校验并裁剪交互等待期限。{@code interactive=false} 时忽略该字段。 */
public final class InteractionWaitTimeouts {

  private InteractionWaitTimeouts() {}

  /**
   * @param interactive 是否显式开启交互
   * @param waitTimeoutSeconds 请求里的秒数；null 表示用策略默认值（由调用方在挂起时读取）
   * @param policy 配置好的交互策略
   * @return 生效的等待时长；非交互或未指定时返回 null
   */
  public static Duration resolve(
      boolean interactive, Integer waitTimeoutSeconds, InteractionPolicy policy) {
    if (!interactive || waitTimeoutSeconds == null) {
      return null;
    }
    long seconds = waitTimeoutSeconds.longValue();
    if (seconds < 1L) {
      throw new IllegalArgumentException("waitTimeoutSeconds 必须大于等于 1");
    }
    InteractionPolicy effective = policy == null ? InteractionPolicy.defaults() : policy;
    long max = Math.max(1L, effective.maxWaitTimeout().toSeconds());
    if (seconds > max) {
      seconds = max;
    }
    return Duration.ofSeconds(seconds);
  }
}
