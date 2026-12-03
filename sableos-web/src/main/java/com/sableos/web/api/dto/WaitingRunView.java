package com.sableos.web.api.dto;

/** 会话当前等待中的运行摘要；无等待时 data 为 null。 */
public record WaitingRunView(String runId, String requestId) {}
