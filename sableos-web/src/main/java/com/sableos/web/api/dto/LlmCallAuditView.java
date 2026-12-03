package com.sableos.web.api.dto;

/** 一条模型审计。runId 为空时 runAssociationAvailable 为 false。 */
public record LlmCallAuditView(
    long id,
    String runId,
    boolean runAssociationAvailable,
    Integer attemptIndex,
    String provider,
    String model,
    Integer promptTokens,
    Integer completionTokens,
    Integer totalTokens,
    boolean success,
    String errorMessage,
    long durationMs,
    String createdAt) {}
