package com.sableos.core.recovery;

import java.io.Serial;
import java.io.Serializable;
import java.time.Duration;
import java.util.Objects;

/**
 * 确定性故障分类结果。
 *
 * <p>实现 {@link Serializable}，便于安全挂载在 {@code ProviderFailureException} 上。
 */
public record ClassifiedProviderFailure(
    FailureCategory category,
    Integer httpStatus,
    String providerErrorCode,
    Duration retryAfter,
    boolean retryAfterPresent,
    Integer reportedContextWindowTokens,
    boolean safeToContinue,
    RecoveryReasonCode reasonCode,
    String safeMessage)
    implements Serializable {

  @Serial private static final long serialVersionUID = 1L;

  public ClassifiedProviderFailure {
    Objects.requireNonNull(category, "category 不能为空");
    Objects.requireNonNull(reasonCode, "reasonCode 不能为空");
    if (retryAfter != null && retryAfter.isNegative()) {
      retryAfter = Duration.ZERO;
    }
    safeMessage = (safeMessage == null) ? "" : safeMessage;
  }
}
