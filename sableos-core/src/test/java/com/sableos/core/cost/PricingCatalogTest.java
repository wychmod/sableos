package com.sableos.core.cost;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 055：计价配置的绑定、规范化与启动期校验。 */
class PricingCatalogTest {

  private static final BigDecimal TWO = new BigDecimal("2");
  private static final BigDecimal HALF = new BigDecimal("0.5");
  private static final BigDecimal FOUR = new BigDecimal("4");

  @Test
  @DisplayName("币种统一大写，金额原样保留")
  void currencyIsNormalizedToUpperCase() {
    ModelPrice price = price("openai", "gpt-x", "cny", "v1");

    assertThat(price.currency()).isEqualTo("CNY");
    assertThat(price.inputPerMillion()).isEqualByComparingTo(TWO);
  }

  @Test
  @DisplayName("负价启动期失败，消息点名字段")
  void negativePriceFailsFast() {
    assertThatThrownBy(
            () ->
                new ModelPrice(
                    "openai", "gpt-x", "CNY", "v1", new BigDecimal("-1"), HALF, null, FOUR))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("inputPerMillion");
  }

  @Test
  @DisplayName("非法币种（不在 ISO 4217 内）启动期失败")
  void unknownCurrencyFailsFast() {
    assertThatThrownBy(() -> price("openai", "gpt-x", "XYZ", "v1"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("ISO 4217");
  }

  @Test
  @DisplayName("currency 为空串启动期失败")
  void blankCurrencyFailsFast() {
    assertThatThrownBy(() -> price("openai", "gpt-x", "  ", "v1"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("currency");
  }

  @Test
  @DisplayName("model / version 必填")
  void modelAndVersionAreRequired() {
    assertThatThrownBy(() -> price("openai", " ", "CNY", "v1"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("model");
    assertThatThrownBy(() -> price("openai", "gpt-x", "CNY", ""))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("version");
  }

  @Test
  @DisplayName("同一 (provider, model, version) 重复即失败")
  void duplicateKeyFailsFast() {
    ModelPrice a = price("openai", "gpt-x", "CNY", "v1");
    ModelPrice b = price("openai", "gpt-x", "CNY", "v1");

    assertThatThrownBy(() -> PricingCatalog.of(List.of(a, b), null))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("重复");
  }

  @Test
  @DisplayName("同模型多版本未指定 active-version 即失败，不猜最新")
  void ambiguousVersionWithoutActiveFailsFast() {
    List<ModelPrice> entries =
        List.of(price("openai", "gpt-x", "CNY", "v1"), price("openai", "gpt-x", "CNY", "v2"));

    assertThatThrownBy(() -> PricingCatalog.of(entries, null))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("active-version");
  }

  @Test
  @DisplayName("active-version 指向不存在的版本即失败")
  void activeVersionMustExist() {
    List<ModelPrice> entries =
        List.of(price("openai", "gpt-x", "CNY", "v1"), price("openai", "gpt-x", "CNY", "v2"));

    assertThatThrownBy(() -> PricingCatalog.of(entries, "v9"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("v9");
  }

  @Test
  @DisplayName("active-version 选中多版本里的指定一条")
  void activeVersionSelectsCandidate() {
    ModelPrice v1 = price("openai", "gpt-x", "CNY", "v1");
    ModelPrice v2 =
        new ModelPrice(
            "openai", "gpt-x", "CNY", "v2", new BigDecimal("9"), null, null, new BigDecimal("9"));

    PricingCatalog catalog = PricingCatalog.of(List.of(v1, v2), "v2");

    assertThat(catalog.resolve("openai", "gpt-x").version()).isEqualTo("v2");
    assertThat(catalog.versions()).containsExactly("v2");
  }

  @Test
  @DisplayName("精确 (provider, model) 优先于通配条目")
  void exactBeatsWildcard() {
    ModelPrice wildcard =
        new ModelPrice(null, "gpt-x", "CNY", "v1", new BigDecimal("1"), null, null, null);
    ModelPrice exact = price("openai", "gpt-x", "CNY", "v1");

    PricingCatalog catalog = PricingCatalog.of(List.of(wildcard, exact), null);

    assertThat(catalog.resolve("openai", "gpt-x").inputPerMillion()).isEqualByComparingTo(TWO);
    assertThat(catalog.resolve("dashscope", "gpt-x").inputPerMillion())
        .isEqualByComparingTo(BigDecimal.ONE);
  }

  @Test
  @DisplayName("空清单：任何调用都解析不到价格，不抛异常")
  void emptyCatalogResolvesNothing() {
    PricingCatalog catalog = PricingCatalog.of(null, null);

    assertThat(catalog.isEmpty()).isTrue();
    assertThat(catalog.resolve("openai", "gpt-x")).isNull();
    assertThat(catalog.versions()).isEmpty();
  }

  @Test
  @DisplayName("总价全空的条目仍可配置，只是解析出来没有可计价的项")
  void entryWithoutAnyPriceIsStillValid() {
    ModelPrice empty = new ModelPrice("openai", "gpt-x", "CNY", "v1", null, null, null, null);
    PricingCatalog catalog = PricingCatalog.of(List.of(empty), null);

    assertThat(catalog.resolve("openai", "gpt-x")).isNotNull();
    assertThat(catalog.resolve("openai", "gpt-x").anyPriceConfigured()).isFalse();
  }

  private static ModelPrice price(String provider, String model, String currency, String version) {
    return new ModelPrice(provider, model, currency, version, TWO, HALF, BigDecimal.ZERO, FOUR);
  }
}
