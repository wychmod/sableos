package com.sableos.web.api.dto;

/**
 * 按 traceId 读取的审计视图（审计查询 P1）。
 *
 * <p>结果已按当前主体的会话可见性过滤：无法判定归属（会话不存在）或不可见的记录不会出现在本视图中，用量汇总只覆盖过滤后仍返回的记录。
 *
 * @param traceId 链路标识（原样回显，仅用于定位）
 * @param llmCalls 模型审计分页切片
 * @param toolInvocations 工具审计分页切片
 * @param usage 过滤后本页模型审计的用量汇总
 */
public record TraceAuditView(
    String traceId,
    LlmCallAuditSliceView llmCalls,
    ToolAuditSliceView toolInvocations,
    AuditUsageView usage) {}
