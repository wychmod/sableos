package com.sableos.core.provider;

/**
 * 带运行关联的模型审计。
 *
 * @param attemptIndex 从 1 起；首版单次调用为 1
 */
public record LlmCallAuditEntry(
    String sessionId,
    String runId,
    Integer attemptIndex,
    String provider,
    String model,
    Usage usage,
    boolean success,
    String errorMessage,
    long durationMs) {}
