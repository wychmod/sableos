package com.sableos.web.api.dto;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.List;

/** 一次运行的模型和工具审计。 */
@SuppressFBWarnings(
    value = {"EI_EXPOSE_REP", "EI_EXPOSE_REP2"},
    justification = "列表由调用方传入后只读展示，记录不修改其中元素。")
public record RunAuditView(
    String runId,
    String sessionId,
    String traceId,
    List<LlmCallAuditView> llmCalls,
    List<ToolInvocationAuditView> toolInvocations) {}
