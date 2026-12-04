package com.sableos.web.api.dto;

/** 提交决定后的结果，字段对齐 web-interaction-api §3.2。 */
public record InteractionRespondView(
    String requestId,
    String runId,
    String status,
    boolean idempotentReplay,
    String runStatus,
    boolean resumeScheduled,
    String decidedByPrincipalId,
    String decidedAt) {}
