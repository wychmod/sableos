package com.sableos.web.api.dto;

/**
 * 一页模型审计的 token 用量汇总（审计查询 P1）。
 *
 * <p>三态口径：字段为 {@code null} 表示本页没有任何可用的上游用量；{@code 0} 表示明确为零；正数为求和结果。缓存读写是 {@code promptTokens}
 * 的分解子口径，已包含在 {@code promptTokens} 内，<b>不</b>再重复相加。
 *
 * @param promptTokens 输入 token 合计（含缓存部分）
 * @param completionTokens 输出 token 合计
 * @param totalTokens 总 token 合计
 * @param cacheReadTokens 缓存读取 token 合计
 * @param cacheWriteTokens 缓存写入 token 合计
 * @param llmCallCount 本页模型审计条数（含失败调用）
 */
public record AuditUsageView(
    Integer promptTokens,
    Integer completionTokens,
    Integer totalTokens,
    Integer cacheReadTokens,
    Integer cacheWriteTokens,
    int llmCallCount) {}
