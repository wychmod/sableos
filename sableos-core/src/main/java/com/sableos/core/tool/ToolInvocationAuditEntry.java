package com.sableos.core.tool;

/** 带运行关联的工具审计。 */
public record ToolInvocationAuditEntry(
    String sessionId,
    String runId,
    String toolCallId,
    ToolExecutionMode executionMode,
    String toolName,
    String inputJson,
    String resultJson,
    boolean success,
    String errorMessage,
    long durationMs) {}
