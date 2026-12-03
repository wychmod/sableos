package com.sableos.web.api.dto;

/** 取消结果。重复取消保持 alreadyTerminal。 */
public record RunCancelView(
    String runId,
    String status,
    boolean cancelAccepted,
    boolean alreadyTerminal,
    String terminalReason,
    String finishedAt) {}
