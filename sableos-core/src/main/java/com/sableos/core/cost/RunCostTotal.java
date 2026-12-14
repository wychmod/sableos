package com.sableos.core.cost;

import java.math.BigDecimal;
import java.util.Objects;

/**
 * 单一币种的合计（055）。
 *
 * <p><b>不同币种绝不合并</b>：`RunCostReport.totals` 每种币一条，调用方按 {@link #currency()} 自行换算或展示。 把 CNY 与 USD
 * 加成一个数是错的，即使数值上能加。
 *
 * @param currency ISO 4217 币种（已大写）
 * @param amount 该币种下的合计金额，精确十进制、不舍入
 * @param lineCount 贡献本币种的明细行数
 * @param callCount 贡献本币种的已计价调用条数
 */
public record RunCostTotal(String currency, BigDecimal amount, int lineCount, int callCount) {

  public RunCostTotal {
    Objects.requireNonNull(currency, "currency 不能为空");
    Objects.requireNonNull(amount, "amount 不能为空");
    if (lineCount < 0 || callCount < 0) {
      throw new IllegalArgumentException("lineCount / callCount 不能为负");
    }
  }
}
