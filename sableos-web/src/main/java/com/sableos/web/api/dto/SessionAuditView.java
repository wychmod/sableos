package com.sableos.web.api.dto;

/**
 * 按会话读取的审计视图（审计查询 P1）。
 *
 * @param sessionId 会话标识
 * @param llmCalls 模型审计分页切片
 * @param toolInvocations 工具审计分页切片
 * @param usage 本页模型审计的用量汇总
 */
public record SessionAuditView(
    String sessionId,
    LlmCallAuditSliceView llmCalls,
    ToolAuditSliceView toolInvocations,
    AuditUsageView usage) {}
