package com.sableos.core.cost;

/** 一次调用无法计价（或计价有退化）的稳定原因码（055）。 */
public enum RunCostReason {

  /** 计价所的用量缺失：{@code usage} 整体缺失，或 {@code promptTokens} / {@code completionTokens} 为 null。 */
  USAGE_MISSING,

  /** 用量自相矛盾：缓存读取大于输入（{@code cacheReadTokens > promptTokens}）。 */
  USAGE_INCONSISTENT,

  /** 该分项有非零用量，但配置里对应单价为空（未定价）。 */
  PRICE_FIELD_MISSING,

  /** 该 {@code (provider, model)} 没有任何计价条目。 */
  PRICE_NOT_CONFIGURED
}
