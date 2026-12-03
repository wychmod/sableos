package com.sableos.web.api.dto;

/** 一条工具审计。不含未脱敏的原文。 */
public record ToolInvocationAuditView(
    long id,
    String runId,
    boolean runAssociationAvailable,
    String toolCallId,
    String executionMode,
    String toolName,
    boolean success,
    String errorMessage,
    long durationMs,
    String createdAt) {}
