package com.sableos.boot.cost;

import com.sableos.core.cost.ModelPrice;
import com.sableos.core.cost.PricingCatalog;
import java.math.BigDecimal;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 计价配置（{@code sableos.pricing}，055）。
 *
 * <p>空清单合法：此时任何调用都判「未定价」，费用报告会明确列出原因，绝不当作免费。任何违规（负价、非法币种、 重复键、多版本未指定）由 {@link #toCatalog()}
 * 在装配期直接失败，不存在「配错了却静默按 0 计」。
 *
 * <p>金额一律用 {@link BigDecimal} 绑定（Spring Boot 支持），不用 {@code double}——{@code 0.0021} 在二进制 浮点里不可表示，用
 * double 会让验收样例差最后一位。
 *
 * @param entries 计价条目清单
 * @param activeVersion 同一 {@code (provider, model)} 有多个版本时显式指定生效版本；缺省只允许单版本
 */
@ConfigurationProperties(prefix = "sableos.pricing")
public record PricingProperties(List<Entry> entries, String activeVersion) {

  public PricingProperties {
    entries = entries == null ? List.of() : List.copyOf(entries);
  }

  /**
   * 把绑定结果转成不可变索引；校验全部在 {@link PricingCatalog#of} 里完成。
   *
   * @return 计价索引（空清单也返回可用的空索引）
   * @throws IllegalArgumentException 任一校验失败，消息点名具体条目
   */
  public PricingCatalog toCatalog() {
    return PricingCatalog.of(entries.stream().map(Entry::toModelPrice).toList(), activeVersion);
  }

  /**
   * 单条计价配置。
   *
   * @param provider 服务商名；省略或空白 = 任意服务商（通配兜底，精确条目优先）
   * @param model 模型名（必填）
   * @param currency ISO 4217 币种（必填，绑定后统一大写）
   * @param version 计价版本标识（必填）
   * @param inputPerMillion 普通输入每百万 Token 单价；省略 = 未定价
   * @param cacheReadPerMillion 缓存读取每百万 Token 单价；省略 = 未定价
   * @param cacheWritePerMillion 缓存写入每百万 Token 单价；省略 = 未定价
   * @param outputPerMillion 输出每百万 Token 单价；省略 = 未定价
   */
  public record Entry(
      String provider,
      String model,
      String currency,
      String version,
      BigDecimal inputPerMillion,
      BigDecimal cacheReadPerMillion,
      BigDecimal cacheWritePerMillion,
      BigDecimal outputPerMillion) {

    /** 转换为核心值对象（币种规范化与金额非负校验在 {@link ModelPrice} 的构造器里）。 */
    ModelPrice toModelPrice() {
      return new ModelPrice(
          provider,
          model,
          currency,
          version,
          inputPerMillion,
          cacheReadPerMillion,
          cacheWritePerMillion,
          outputPerMillion);
    }
  }
}
