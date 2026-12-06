package com.sableos.core.provider;

import com.sableos.core.recovery.FailureCategory;
import com.sableos.core.recovery.RecoveryAction;

/**
 * 带运行关联的模型审计。
 *
 * @param attemptIndex 从 1 起；首版单次调用为 1
 * @param finishReason 归一化终止原因；失败或无响应时为 null（落库为 NULL）
 * @param failureCategory 确定性故障分类；正常成功且未截断时为 null（V19）
 * @param recoveryAction 本次尝试的恢复动作；018 前旧调用为 null（V19）
 */
public record LlmCallAuditEntry(
    String sessionId,
    String runId,
    Integer attemptIndex,
    String provider,
    String model,
    Usage usage,
    FinishReason finishReason,
    FailureCategory failureCategory,
    RecoveryAction recoveryAction,
    boolean success,
    String errorMessage,
    long durationMs) {

  /** 兼容 018 的 9 参构造（无 finishReason）。 */
  public LlmCallAuditEntry(
      String sessionId,
      String runId,
      Integer attemptIndex,
      String provider,
      String model,
      Usage usage,
      boolean success,
      String errorMessage,
      long durationMs) {
    this(
        sessionId,
        runId,
        attemptIndex,
        provider,
        model,
        usage,
        null,
        null,
        null,
        success,
        errorMessage,
        durationMs);
  }

  /** 兼容 020 的 10 参构造（有 finishReason，无 032 分类字段）。 */
  public LlmCallAuditEntry(
      String sessionId,
      String runId,
      Integer attemptIndex,
      String provider,
      String model,
      Usage usage,
      FinishReason finishReason,
      boolean success,
      String errorMessage,
      long durationMs) {
    this(
        sessionId,
        runId,
        attemptIndex,
        provider,
        model,
        usage,
        finishReason,
        null,
        null,
        success,
        errorMessage,
        durationMs);
  }
}
