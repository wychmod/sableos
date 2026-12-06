package com.sableos.core.hook;

import com.sableos.core.run.RunMode;
import java.time.Instant;

/** 单次 Hook 执行的审计记录（对应 {@code hook_executions} 表）。 */
public record HookExecutionRecord(
    Long id,
    String hookId,
    String hookName,
    HookPoint hookPoint,
    HookActionType actionType,
    String eventId,
    String runId,
    String sessionId,
    String toolCallId,
    String toolName,
    String profileName,
    RunMode runMode,
    int executionOrder,
    HookDecision decision,
    HookExecutionStatus status,
    HookExecutionMode executionMode,
    String reason,
    String inputSummaryJson,
    long durationMs,
    String traceId,
    Instant createdAt,
    Instant finishedAt) {}
