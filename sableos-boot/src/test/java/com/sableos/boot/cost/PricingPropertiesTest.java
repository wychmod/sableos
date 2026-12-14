package com.sableos.boot.cost;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sableos.core.cost.ModelPrice;
import com.sableos.core.cost.PricingCatalog;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 055：{@code sableos.pricing} 的绑定结果与启动期校验。 */
class PricingPropertiesTest {

  @Test
  @DisplayName("空清单转换为可用空索引，不抛异常")
  void emptyEntriesBecomeEmptyCatalog() {
    PricingCatalog catalog = new PricingProperties(null, null).toCatalog();

    assertThat(catalog.isEmpty()).isTrue();
    assertThat(catalog.versions()).isEmpty();
  }

  @Test
  @DisplayName("正常条目：币种大写、金额原样、可解析")
  void entriesAreConverted() {
    PricingCatalog catalog =
        new PricingProperties(
                List.of(
                    new PricingProperties.Entry(
                        "openai",
                        "gpt-x",
                        "cny",
                        "v1",
                        new BigDecimal("2"),
                        new BigDecimal("0.5"),
                        BigDecimal.ZERO,
                        new BigDecimal("4"))),
                null)
            .toCatalog();

    ModelPrice price = catalog.resolve("openai", "gpt-x");
    assertThat(price).isNotNull();
    assertThat(price.currency()).isEqualTo("CNY");
    assertThat(catalog.versions()).containsExactly("v1");
  }

  @Test
  @DisplayName("负价：装配期直接失败")
  void negativePriceFailsAtAssembly() {
    PricingProperties properties =
        new PricingProperties(
            List.of(
                new PricingProperties.Entry(
                    "openai", "gpt-x", "CNY", "v1", new BigDecimal("-0.1"), null, null, null)),
            null);

    assertThatThrownBy(properties::toCatalog)
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("inputPerMillion");
  }

  @Test
  @DisplayName("非法币种：装配期直接失败")
  void unknownCurrencyFailsAtAssembly() {
    PricingProperties properties =
        new PricingProperties(
            List.of(
                new PricingProperties.Entry(
                    "openai", "gpt-x", "NOPE", "v1", BigDecimal.ONE, null, null, null)),
            null);

    assertThatThrownBy(properties::toCatalog)
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("ISO 4217");
  }

  @Test
  @DisplayName("重复键：装配期直接失败")
  void duplicateKeyFailsAtAssembly() {
    PricingProperties.Entry entry =
        new PricingProperties.Entry(
            "openai", "gpt-x", "CNY", "v1", BigDecimal.ONE, null, null, null);
    PricingProperties properties = new PricingProperties(List.of(entry, entry), null);

    assertThatThrownBy(properties::toCatalog)
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("重复");
  }
}
