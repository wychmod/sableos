package com.sableos.boot.provider;

import com.sableos.core.recovery.MissingHintStrategy;
import com.sableos.core.recovery.RecoveryPolicy;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 032：模型故障按原因恢复的配置（{@code sableos.provider.recovery.*}）。
 *
 * <p>默认关闭（显式 opt-in），启动期 {@link #validate()} 失败快，不静默回落。
 */
@SuppressFBWarnings(
    value = "EI_EXPOSE_REP",
    justification =
        "确认误报：Spring Boot @ConfigurationProperties 需要返回嵌套可变配置对象的读访问器；"
            + "这些对象只由容器绑定并在运行期按策略只读使用，调用方不会修改。"
            + "撤销条件：改为不可变嵌套类型或在 getter 中复制返回。")
@ConfigurationProperties("sableos.provider.recovery")
public class ProviderRecoveryProperties {

  private static final int MAX_RECOVERIES_LIMIT = 3;
  private static final double MIN_SHRINK_RATIO = 0.30;
  private static final double MAX_SHRINK_RATIO = 0.95;
  private static final int MIN_MAX_OVERLAP_CHARS = 16;

  private boolean enabled;
  private int maxRecoveriesPerStep = 1;
  private long minRemainingBudgetMs = 500;
  private long fallbackStepBudgetMs = 60000;
  private final RateLimit rateLimit = new RateLimit();
  private final ContextTooLong contextTooLong = new ContextTooLong();
  private final OutputTruncated outputTruncated = new OutputTruncated();

  public boolean isEnabled() {
    return enabled;
  }

  public void setEnabled(boolean enabled) {
    this.enabled = enabled;
  }

  public int getMaxRecoveriesPerStep() {
    return maxRecoveriesPerStep;
  }

  public void setMaxRecoveriesPerStep(int maxRecoveriesPerStep) {
    this.maxRecoveriesPerStep = maxRecoveriesPerStep;
  }

  public long getMinRemainingBudgetMs() {
    return minRemainingBudgetMs;
  }

  public void setMinRemainingBudgetMs(long minRemainingBudgetMs) {
    this.minRemainingBudgetMs = minRemainingBudgetMs;
  }

  public long getFallbackStepBudgetMs() {
    return fallbackStepBudgetMs;
  }

  public void setFallbackStepBudgetMs(long fallbackStepBudgetMs) {
    this.fallbackStepBudgetMs = fallbackStepBudgetMs;
  }

  public RateLimit getRateLimit() {
    return rateLimit;
  }

  public ContextTooLong getContextTooLong() {
    return contextTooLong;
  }

  public OutputTruncated getOutputTruncated() {
    return outputTruncated;
  }

  /** 启动期失败快校验，口径与 {@link RecoveryPolicy} 紧凑构造器一致。 */
  public void validate() {
    if (maxRecoveriesPerStep < 0 || maxRecoveriesPerStep > MAX_RECOVERIES_LIMIT) {
      throw new IllegalArgumentException(
          "sableos.provider.recovery.max-recoveries-per-step 必须在 0..3 之间，实际为 "
              + maxRecoveriesPerStep);
    }
    if (minRemainingBudgetMs < 0) {
      throw new IllegalArgumentException(
          "sableos.provider.recovery.min-remaining-budget-ms 必须 >= 0，实际为 " + minRemainingBudgetMs);
    }
    if (fallbackStepBudgetMs <= 0) {
      throw new IllegalArgumentException(
          "sableos.provider.recovery.fallback-step-budget-ms 必须 > 0，实际为 " + fallbackStepBudgetMs);
    }
    rateLimit.validate();
    contextTooLong.validate();
    outputTruncated.validate();
  }

  /** 映射为 core 的不可变策略对象。 */
  public RecoveryPolicy toPolicy() {
    validate();
    return new RecoveryPolicy(
        enabled,
        maxRecoveriesPerStep,
        Duration.ofMillis(minRemainingBudgetMs),
        Duration.ofMillis(fallbackStepBudgetMs),
        new RecoveryPolicy.RateLimitPolicy(
            rateLimit.isEnabled(),
            rateLimit.getMissingHintStrategy(),
            Duration.ofMillis(rateLimit.getDefaultWaitMs()),
            Duration.ofMillis(rateLimit.getMaxWaitMs())),
        new RecoveryPolicy.ContextTooLongPolicy(
            contextTooLong.isEnabled(),
            contextTooLong.getShrinkRatio(),
            contextTooLong.isAllowSummary()),
        new RecoveryPolicy.OutputTruncatedPolicy(
            outputTruncated.isEnabled(),
            outputTruncated.getMaxOverlapChars(),
            outputTruncated.getMinOverlapChars()));
  }

  /** 限流等待策略。 */
  public static class RateLimit {

    private boolean enabled = true;
    private MissingHintStrategy missingHintStrategy = MissingHintStrategy.BOUNDED_WAIT;
    private long defaultWaitMs = 1000;
    private long maxWaitMs = 10000;

    public boolean isEnabled() {
      return enabled;
    }

    public void setEnabled(boolean enabled) {
      this.enabled = enabled;
    }

    public MissingHintStrategy getMissingHintStrategy() {
      return missingHintStrategy;
    }

    public void setMissingHintStrategy(MissingHintStrategy missingHintStrategy) {
      this.missingHintStrategy = missingHintStrategy;
    }

    public long getDefaultWaitMs() {
      return defaultWaitMs;
    }

    public void setDefaultWaitMs(long defaultWaitMs) {
      this.defaultWaitMs = defaultWaitMs;
    }

    public long getMaxWaitMs() {
      return maxWaitMs;
    }

    public void setMaxWaitMs(long maxWaitMs) {
      this.maxWaitMs = maxWaitMs;
    }

    void validate() {
      if (defaultWaitMs < 0 || maxWaitMs < 0) {
        throw new IllegalArgumentException("sableos.provider.recovery.rate-limit 等待时长不能为负");
      }
      if (defaultWaitMs > maxWaitMs) {
        throw new IllegalArgumentException(
            "sableos.provider.recovery.rate-limit.default-wait-ms 不能大于 max-wait-ms");
      }
    }
  }

  /** 上下文超长压缩策略。 */
  public static class ContextTooLong {

    private boolean enabled = true;
    private double shrinkRatio = 0.75;
    private boolean allowSummary = true;

    public boolean isEnabled() {
      return enabled;
    }

    public void setEnabled(boolean enabled) {
      this.enabled = enabled;
    }

    public double getShrinkRatio() {
      return shrinkRatio;
    }

    public void setShrinkRatio(double shrinkRatio) {
      this.shrinkRatio = shrinkRatio;
    }

    public boolean isAllowSummary() {
      return allowSummary;
    }

    public void setAllowSummary(boolean allowSummary) {
      this.allowSummary = allowSummary;
    }

    void validate() {
      if (shrinkRatio < MIN_SHRINK_RATIO || shrinkRatio > MAX_SHRINK_RATIO) {
        throw new IllegalArgumentException(
            "sableos.provider.recovery.context-too-long.shrink-ratio 必须在 [0.30, 0.95] 之间，实际为 "
                + shrinkRatio);
      }
    }
  }

  /** 输出截断续写策略。 */
  public static class OutputTruncated {

    private boolean enabled = true;
    private int maxOverlapChars = 128;
    private int minOverlapChars = 4;

    public boolean isEnabled() {
      return enabled;
    }

    public void setEnabled(boolean enabled) {
      this.enabled = enabled;
    }

    public int getMaxOverlapChars() {
      return maxOverlapChars;
    }

    public void setMaxOverlapChars(int maxOverlapChars) {
      this.maxOverlapChars = maxOverlapChars;
    }

    public int getMinOverlapChars() {
      return minOverlapChars;
    }

    public void setMinOverlapChars(int minOverlapChars) {
      this.minOverlapChars = minOverlapChars;
    }

    void validate() {
      if (maxOverlapChars < MIN_MAX_OVERLAP_CHARS) {
        throw new IllegalArgumentException(
            "sableos.provider.recovery.output-truncated.max-overlap-chars 必须 >= 16，实际为 "
                + maxOverlapChars);
      }
      if (minOverlapChars < 1) {
        throw new IllegalArgumentException(
            "sableos.provider.recovery.output-truncated.min-overlap-chars 必须 >= 1，实际为 "
                + minOverlapChars);
      }
      if (minOverlapChars > maxOverlapChars) {
        throw new IllegalArgumentException(
            "sableos.provider.recovery.output-truncated.min-overlap-chars 不能大于 max-overlap-chars");
      }
    }
  }
}
