package com.sableos.core.provider;

/**
 * 带运行关联的模型审计。
 *
 * @param attemptIndex 从 1 起；首版单次调用为 1
 * @param finishReason 归一化终止原因；失败或无响应时为 null（落库为 NULL）
 */
public record LlmCallAuditEntry(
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

  /** 向后兼容 9 参构造（无 finishReason）。 */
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
        success,
        errorMessage,
        durationMs);
  }
}
