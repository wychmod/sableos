package com.sableos.web.api.dto;

/** 提交决定后的结果。 */
public record InteractionRespondView(
    String requestId,
    String status,
    String runStatus,
    boolean idempotentReplay,
    boolean resumeScheduled) {}
