package com.sableos.web.api.dto;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.List;

/** 023：工单级审计下钻视图（按子 runId 精确对账，零串账）。 */
@SuppressFBWarnings(value = "EI_EXPOSE_REP", justification = "审计列表由调用方传入后只读展示。")
public record WorkOrderAuditResponseView(
    String workOrderId,
    String parentRunId,
    String childRunId,
    String childSessionId,
    String childRunStatus,
    String childTerminalReason,
    String childStartedAt,
    String childFinishedAt,
    List<LlmCallAuditView> llmCalls,
    List<ToolInvocationAuditView> toolInvocations) {}
