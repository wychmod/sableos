package com.sableos.core.cost;

/**
 * 一条「未计价」记录（055）：不把缺失当免费，缺失清单必须可逐条解释。
 *
 * <p>同一 {@code (provider, model, usageField, pricingField, reason)} 的多条调用会合并成一条，用 {@link
 * #callCount()} 交代影响面 —— 否则一个 200 次调用的运行会刷出 200 条相同原因。
 *
 * @param provider 服务商名；审计缺失时为 null
 * @param model 模型名；审计缺失时为 null
 * @param usageField 缺失的用量字段（{@code usage} / {@code promptTokens} / {@code completionTokens} /
 *     {@code cacheReadTokens} 等）；价格类原因时为 null
 * @param pricingField 缺失的计价字段（{@code inputPerMillion} / {@code cacheReadPerMillion} / {@code
 *     cacheWritePerMillion} / {@code outputPerMillion}）；用量类原因时为 null
 * @param reason 原因码
 * @param callCount 命中该原因的调用条数
 */
public record RunCostGap(
    String provider,
    String model,
    String usageField,
    String pricingField,
    RunCostReason reason,
    int callCount) {

  public RunCostGap {
    if (reason == null) {
      throw new IllegalArgumentException("reason 不能为空");
    }
    if (callCount <= 0) {
      throw new IllegalArgumentException("callCount 必须为正：" + callCount);
    }
  }

  /** 同一原因的合并键，用于把重复调用折叠成一条。 */
  static String keyOf(
      String provider, String model, String usageField, String pricingField, RunCostReason reason) {
    return (provider == null ? "" : provider)
        + "\u0000"
        + (model == null ? "" : model)
        + "\u0000"
        + (usageField == null ? "" : usageField)
        + "\u0000"
        + (pricingField == null ? "" : pricingField)
        + "\u0000"
        + reason.name();
  }

  /** 追加一条同原因的调用记录。 */
  RunCostGap plus(int extraCalls) {
    return new RunCostGap(
        provider, model, usageField, pricingField, reason, callCount + extraCalls);
  }
}
