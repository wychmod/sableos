package com.sableos.core.recovery;

import java.time.Duration;
import java.util.Objects;

/**
 * 不可变恢复策略（进程装配期只读）。
 *
 * @param enabled 是否启用步骤级恢复（默认 false，显式 opt-in）
 * @param maxRecoveriesPerStep 每个模型步骤跨原因合计最多恢复次数（0..3）
 * @param minRemainingBudget 恢复尝试前必须保留的最小执行余量
 * @param fallbackStepBudget 无 018 RunContext 时的局部步骤预算
 * @param rateLimit 限流恢复策略
 * @param contextTooLong 上下文超长恢复策略
 * @param outputTruncated 输出截断恢复策略
 */
public record RecoveryPolicy(
    boolean enabled,
    int maxRecoveriesPerStep,
    Duration minRemainingBudget,
    Duration fallbackStepBudget,
    RateLimitPolicy rateLimit,
    ContextTooLongPolicy contextTooLong,
    OutputTruncatedPolicy outputTruncated) {

  private static final int MAX_RECOVERIES = 3;
  private static final double MIN_SHRINK_RATIO = 0.30;
  private static final double MAX_SHRINK_RATIO = 0.95;
  private static final int MIN_OVERLAP_CHARS = 16;

  /** 限流恢复策略。 */
  public record RateLimitPolicy(
      boolean enabled,
      MissingHintStrategy missingHintStrategy,
      Duration defaultWait,
      Duration maxWait) {

    public RateLimitPolicy {
      Objects.requireNonNull(missingHintStrategy, "missingHintStrategy 不能为空");
      Objects.requireNonNull(defaultWait, "defaultWait 不能为空");
      Objects.requireNonNull(maxWait, "maxWait 不能为空");
      if (defaultWait.isNegative() || maxWait.isNegative() || defaultWait.compareTo(maxWait) > 0) {
        throw new IllegalArgumentException("rateLimit.defaultWait 不能大于 maxWait 且不能为负");
      }
    }
  }

  /** 上下文超长恢复策略。 */
  public record ContextTooLongPolicy(boolean enabled, double shrinkRatio, boolean allowSummary) {

    public ContextTooLongPolicy {
      if (shrinkRatio < MIN_SHRINK_RATIO || shrinkRatio > MAX_SHRINK_RATIO) {
        throw new IllegalArgumentException("contextTooLong.shrinkRatio 必须在 [0.30, 0.95] 之间");
      }
    }
  }

  /** 输出截断恢复策略。 */
  public record OutputTruncatedPolicy(boolean enabled, int maxOverlapChars, int minOverlapChars) {

    public OutputTruncatedPolicy {
      if (maxOverlapChars < MIN_OVERLAP_CHARS
          || minOverlapChars < 1
          || minOverlapChars > maxOverlapChars) {
        throw new IllegalArgumentException("outputTruncated 重叠窗口参数非法");
      }
    }
  }

  /** 默认关闭的保守策略。 */
  public static RecoveryPolicy disabledDefaults() {
    return new RecoveryPolicy(
        false,
        1,
        Duration.ofMillis(500),
        Duration.ofSeconds(60),
        new RateLimitPolicy(
            true, MissingHintStrategy.BOUNDED_WAIT, Duration.ofSeconds(1), Duration.ofSeconds(10)),
        new ContextTooLongPolicy(true, 0.75, true),
        new OutputTruncatedPolicy(true, 128, 4));
  }

  public RecoveryPolicy {
    if (maxRecoveriesPerStep < 0 || maxRecoveriesPerStep > MAX_RECOVERIES) {
      throw new IllegalArgumentException("maxRecoveriesPerStep 必须在 0..3 之间");
    }
    Objects.requireNonNull(minRemainingBudget, "minRemainingBudget 不能为空");
    Objects.requireNonNull(fallbackStepBudget, "fallbackStepBudget 不能为空");
    Objects.requireNonNull(rateLimit, "rateLimit 不能为空");
    Objects.requireNonNull(contextTooLong, "contextTooLong 不能为空");
    Objects.requireNonNull(outputTruncated, "outputTruncated 不能为空");
    if (minRemainingBudget.isNegative()
        || fallbackStepBudget.isNegative()
        || fallbackStepBudget.isZero()) {
      throw new IllegalArgumentException("预算时长必须合法且大于等于 0");
    }
  }
}
