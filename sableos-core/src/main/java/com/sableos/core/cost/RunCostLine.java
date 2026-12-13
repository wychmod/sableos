package com.sableos.core.cost;

import java.math.BigDecimal;
import java.util.Objects;

/**
 * 按 {@code (provider, model, currency, version)} 聚合的计价明细（055）。
 *
 * <p>token 合计**只含已计入本行的调用**：不可计价的调用进 {@link RunCostGap}，不进这里 —— 否则「有用量却 没有金额」的模型会显示成免费。
 *
 * @param provider 服务商名
 * @param model 模型名
 * @param currency ISO 4217 币种（已大写）
 * @param version 计价版本
 * @param callCount 贡献本行的已计价调用条数
 * @param inputTokens 普通输入 token 合计（{@code prompt - cacheRead}）
 * @param cacheReadTokens 缓存读取 token 合计
 * @param cacheWriteTokens 缓存写入 token 合计
 * @param outputTokens 输出 token 合计
 * @param amount 本行金额（币种由 {@link #currency()} 指定），精确十进制、不舍入
 */
public record RunCostLine(
    String provider,
    String model,
    String currency,
    String version,
    int callCount,
    long inputTokens,
    long cacheReadTokens,
    long cacheWriteTokens,
    long outputTokens,
    BigDecimal amount) {

  public RunCostLine {
    Objects.requireNonNull(model, "model 不能为空");
    Objects.requireNonNull(currency, "currency 不能为空");
    Objects.requireNonNull(version, "version 不能为空");
    Objects.requireNonNull(amount, "amount 不能为空");
    if (callCount < 0) {
      throw new IllegalArgumentException("callCount 不能为负");
    }
    if (inputTokens < 0 || cacheReadTokens < 0 || cacheWriteTokens < 0 || outputTokens < 0) {
      throw new IllegalArgumentException("token 合计不能为负");
    }
  }

  /** 分组键（不含金额与计数）。 */
  static String keyOf(String provider, String model, String currency, String version) {
    return (provider == null ? "" : provider)
        + "\u0000"
        + model
        + "\u0000"
        + currency
        + "\u0000"
        + version;
  }

  /**
   * 累加一次已计价的调用。
   *
   * @param calls 追加的调用条数
   * @param input 普通输入 token
   * @param cacheRead 缓存读取 token
   * @param cacheWrite 缓存写入 token
   * @param output 输出 token
   * @param delta 该调用的金额
   * @return 新的明细行（记录不可变）
   */
  RunCostLine plus(
      int calls, long input, long cacheRead, long cacheWrite, long output, BigDecimal delta) {
    return new RunCostLine(
        provider,
        model,
        currency,
        version,
        callCount + calls,
        inputTokens + input,
        cacheReadTokens + cacheRead,
        cacheWriteTokens + cacheWrite,
        outputTokens + output,
        amount.add(delta));
  }
}
