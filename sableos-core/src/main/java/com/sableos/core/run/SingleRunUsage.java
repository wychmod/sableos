package com.sableos.core.run;

import java.util.List;

/**
 * 一次单次运行的三态用量汇总。
 *
 * <p>token 字段为 {@code null} 表示上游缺失，{@code 0} 表示上游明确返回零；二者绝不合并。缓存字段是 prompt 的分解口径，不会 重复加到 {@code
 * promptTokens} 或 {@code totalTokens}。
 *
 * @param promptTokens 输入 token 合计；缺失为 null
 * @param completionTokens 输出 token 合计；缺失为 null
 * @param totalTokens 总 token 合计；缺失为 null
 * @param cacheReadTokens 缓存读取 token 合计；缺失为 null
 * @param cacheWriteTokens 缓存写入 token 合计；缺失为 null
 * @param llmCallCount 归属该 runId 的模型调用条数（含失败尝试）
 * @param missingFields 缺失的 token 指标名，按固定顺序排列
 */
public record SingleRunUsage(
    Integer promptTokens,
    Integer completionTokens,
    Integer totalTokens,
    Integer cacheReadTokens,
    Integer cacheWriteTokens,
    int llmCallCount,
    List<String> missingFields) {

  public SingleRunUsage {
    missingFields = missingFields == null ? List.of() : List.copyOf(missingFields);
  }
}
