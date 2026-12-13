package com.sableos.core.cost;

import java.math.BigDecimal;
import java.util.Currency;
import java.util.Locale;
import java.util.Objects;

/**
 * 一条计价配置：按服务商、模型与计价版本给出币种和每百万 Token 的四项单价（055）。
 *
 * <p><b>四价可空</b>：{@code null} 表示「该项未定价」，不是 0。缺失只在「该分项有非零用量」时才使一次调用 不可计价；明确零用量从不需要价格。{@code
 * totalTokens} 不是计价基数，因此没有对应单价 —— 输入与输出已 分别计价，再按 total 计会重复。
 *
 * <p><b>缓存是输入的分解列</b>（020 硬约定）：{@code promptTokens} 已含缓存读取部分，故普通输入取 {@code promptTokens -
 * cacheReadTokens}，缓存读取只按 {@link #cacheReadPerMillion()} 计一次。
 *
 * @param provider 服务商名；{@code null} 或空白表示「任意服务商」的通配兜底
 * @param model 模型名（必填）
 * @param currency ISO 4217 币种代码，构造时统一大写
 * @param version 计价版本标识（必填），用于报告标注与多版本互斥
 * @param inputPerMillion 普通输入每百万 Token 单价；{@code null} = 未定价
 * @param cacheReadPerMillion 缓存读取每百万 Token 单价；{@code null} = 未定价
 * @param cacheWritePerMillion 缓存写入每百万 Token 单价；{@code null} = 未定价
 * @param outputPerMillion 输出每百万 Token 单价；{@code null} = 未定价
 */
public record ModelPrice(
    String provider,
    String model,
    String currency,
    String version,
    BigDecimal inputPerMillion,
    BigDecimal cacheReadPerMillion,
    BigDecimal cacheWritePerMillion,
    BigDecimal outputPerMillion) {

  public ModelPrice {
    provider = provider == null || provider.isBlank() ? null : provider.trim();
    model = requireText(model, "model");
    version = requireText(version, "version");
    currency = normalizeCurrency(currency);
    inputPerMillion = requireNonNegative(inputPerMillion, "inputPerMillion");
    cacheReadPerMillion = requireNonNegative(cacheReadPerMillion, "cacheReadPerMillion");
    cacheWritePerMillion = requireNonNegative(cacheWritePerMillion, "cacheWritePerMillion");
    outputPerMillion = requireNonNegative(outputPerMillion, "outputPerMillion");
  }

  /** 是否对某个服务商生效（通配条目对任何服务商生效）。 */
  public boolean matchesProvider(String candidate) {
    return provider == null || provider.equals(candidate);
  }

  /** 该条目是否有任何一项被定价；全部为空时不产生任何金额。 */
  public boolean anyPriceConfigured() {
    return inputPerMillion != null
        || cacheReadPerMillion != null
        || cacheWritePerMillion != null
        || outputPerMillion != null;
  }

  private static String requireText(String value, String field) {
    if (value == null || value.isBlank()) {
      throw new IllegalArgumentException(field + " 不能为空");
    }
    return value.trim();
  }

  private static BigDecimal requireNonNegative(BigDecimal value, String field) {
    if (value == null) {
      return null;
    }
    if (value.signum() < 0) {
      throw new IllegalArgumentException(field + " 不能为负：" + value.toPlainString());
    }
    return value;
  }

  /**
   * 币种规范化：先大写再交给 {@link Currency#getInstance(String)} 校验，非法代码直接抛 {@link
   * IllegalArgumentException}（启动期快速失败，不猜默认币种）。
   */
  private static String normalizeCurrency(String value) {
    if (value == null || value.isBlank()) {
      throw new IllegalArgumentException("currency 不能为空");
    }
    String normalized = value.trim().toUpperCase(Locale.ROOT);
    try {
      // 只为触发 ISO 4217 合法性校验；Currency 实例本身不需要。
      Objects.requireNonNull(Currency.getInstance(normalized));
    } catch (IllegalArgumentException notIso) {
      throw new IllegalArgumentException("currency 不是合法的 ISO 4217 代码：" + value, notIso);
    }
    return normalized;
  }
}
