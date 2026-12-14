package com.sableos.core.cost;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.provider.Usage;
import com.sableos.core.run.RunAuditReader.LlmCallAuditRecord;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 055：按模型用量估算费用。
 *
 * <p>验收集固定使用虚拟单价（每百万 Token 普通输入 2、缓存读取 0.5、缓存写入 0、输出 4）与样例用量 「输入 1000（其中缓存读取 200）、缓存写入 0、输出 100」，期望
 * 0.0021。
 */
class RunCostEstimatorTest {

  private static final String RUN_ID = "run_cost";
  private static final Instant AT = Instant.parse("2026-12-13T00:00:00Z");

  private static final ModelPrice VIRTUAL =
      new ModelPrice(
          "openai",
          "gpt-x",
          "CNY",
          "v1",
          new BigDecimal("2"),
          new BigDecimal("0.5"),
          BigDecimal.ZERO,
          new BigDecimal("4"));

  private static final RunCostEstimator ESTIMATOR =
      new RunCostEstimator(PricingCatalog.of(List.of(VIRTUAL), null));

  @Test
  @DisplayName("验收样例：输入 1000（缓存读取 200）+ 输出 100 = 0.0021 元，连 scale 一起钉住")
  void acceptanceSampleIsExactly00021() {
    RunCostReport report =
        ESTIMATOR.estimate(
            RUN_ID, List.of(call("openai", "gpt-x", new Usage(1000, 100, 1100, 200, 0))));

    assertThat(report.totals()).hasSize(1);
    BigDecimal amount = report.totals().get(0).amount();
    // 精确复算：800×2/1e6 + 200×0.5/1e6 + 0×0/1e6 + 100×4/1e6 = 0.0016 + 0.0001 + 0 + 0.0004
    assertThat(amount).isEqualByComparingTo(new BigDecimal("0.0021"));
    // 计算层不舍入，scale 会随单价的十进制位数累积；去掉尾零后必须恰好是 0.0021。
    assertThat(amount.stripTrailingZeros().toPlainString()).isEqualTo("0.0021");
    assertThat(report.complete()).isTrue();
    assertThat(report.totals().get(0).currency()).isEqualTo("CNY");
    assertThat(report.gaps()).isEmpty();
  }

  @Test
  @DisplayName("缓存读取不重复计：普通输入按 prompt - cacheRead 计")
  void cacheReadIsNotDoubleCounted() {
    RunCostReport report =
        ESTIMATOR.estimate(
            RUN_ID, List.of(call("openai", "gpt-x", new Usage(1000, 100, 1100, 200, 0))));

    RunCostLine line = report.lines().get(0);
    assertThat(line.inputTokens()).isEqualTo(800);
    assertThat(line.cacheReadTokens()).isEqualTo(200);
    assertThat(line.outputTokens()).isEqualTo(100);
    // 若错误地按 1000 计普通输入再加缓存读取，结果会是 0.0025 而不是 0.0021。
    assertThat(line.amount()).isNotEqualByComparingTo(new BigDecimal("0.0025"));
  }

  @Test
  @DisplayName("缺 promptTokens：整条调用不可计价，记 USAGE_MISSING 且不产生金额")
  void missingPromptTokensIsUnpriced() {
    RunCostReport report =
        ESTIMATOR.estimate(
            RUN_ID, List.of(call("openai", "gpt-x", new Usage(null, 100, 100, null, null))));

    assertThat(report.totals()).isEmpty();
    assertThat(report.complete()).isFalse();
    assertThat(report.gaps())
        .singleElement()
        .satisfies(
            gap -> {
              assertThat(gap.reason()).isEqualTo(RunCostReason.USAGE_MISSING);
              assertThat(gap.usageField()).isEqualTo("promptTokens");
              assertThat(gap.callCount()).isEqualTo(1);
            });
  }

  @Test
  @DisplayName("缺 completionTokens：同样不可计价")
  void missingCompletionTokensIsUnpriced() {
    RunCostReport report =
        ESTIMATOR.estimate(
            RUN_ID, List.of(call("openai", "gpt-x", new Usage(1000, null, 1000, 0, 0))));

    assertThat(report.totals()).isEmpty();
    assertThat(report.gaps())
        .singleElement()
        .satisfies(
            gap -> {
              assertThat(gap.reason()).isEqualTo(RunCostReason.USAGE_MISSING);
              assertThat(gap.usageField()).isEqualTo("completionTokens");
            });
  }

  @Test
  @DisplayName("usage 整体缺失：记 usage 字段，不按 0 计")
  void absentUsageIsUnpriced() {
    RunCostReport report = ESTIMATOR.estimate(RUN_ID, List.of(call("openai", "gpt-x", null)));

    assertThat(report.totals()).isEmpty();
    assertThat(report.gaps())
        .singleElement()
        .satisfies(
            gap -> {
              assertThat(gap.reason()).isEqualTo(RunCostReason.USAGE_MISSING);
              assertThat(gap.usageField()).isEqualTo("usage");
            });
  }

  @Test
  @DisplayName("有非零用量但缺价：记 PRICE_FIELD_MISSING，不当免费")
  void missingPriceForNonZeroUsageIsUnpriced() {
    ModelPrice noCacheReadPrice =
        new ModelPrice(
            "openai",
            "gpt-x",
            "CNY",
            "v1",
            new BigDecimal("2"),
            null,
            BigDecimal.ZERO,
            new BigDecimal("4"));
    RunCostEstimator estimator =
        new RunCostEstimator(PricingCatalog.of(List.of(noCacheReadPrice), null));

    RunCostReport report =
        estimator.estimate(
            RUN_ID, List.of(call("openai", "gpt-x", new Usage(1000, 100, 1100, 200, 0))));

    assertThat(report.totals()).isEmpty();
    assertThat(report.gaps())
        .singleElement()
        .satisfies(
            gap -> {
              assertThat(gap.reason()).isEqualTo(RunCostReason.PRICE_FIELD_MISSING);
              assertThat(gap.pricingField()).isEqualTo("cacheReadPerMillion");
            });
  }

  @Test
  @DisplayName("明确零不需要价格：cacheWrite=0 且缓存写入价未配置不产生缺失原因")
  void explicitZeroDoesNotNeedPrice() {
    ModelPrice noCacheWritePrice =
        new ModelPrice(
            "openai",
            "gpt-x",
            "CNY",
            "v1",
            new BigDecimal("2"),
            new BigDecimal("0.5"),
            null,
            new BigDecimal("4"));
    RunCostEstimator estimator =
        new RunCostEstimator(PricingCatalog.of(List.of(noCacheWritePrice), null));

    RunCostReport report =
        estimator.estimate(
            RUN_ID, List.of(call("openai", "gpt-x", new Usage(1000, 100, 1100, 200, 0))));

    assertThat(report.complete()).isTrue();
    assertThat(report.amount("CNY")).isEqualByComparingTo(new BigDecimal("0.0021"));
  }

  @Test
  @DisplayName("真实零用量：四列全 0 且价格齐备时合计 0，且完整可复算")
  void trueZeroUsageIsZeroAndComplete() {
    RunCostReport report =
        ESTIMATOR.estimate(RUN_ID, List.of(call("openai", "gpt-x", new Usage(0, 0, 0, 0, 0))));

    assertThat(report.complete()).isTrue();
    assertThat(report.amount("CNY")).isEqualByComparingTo(BigDecimal.ZERO);
    assertThat(report.lines()).hasSize(1);
  }

  @Test
  @DisplayName("未配置价格：PRICE_NOT_CONFIGURED，不产生金额")
  void unknownModelIsUnpriced() {
    RunCostReport report =
        ESTIMATOR.estimate(
            RUN_ID, List.of(call("openai", "ghost", new Usage(1000, 100, 1100, 0, 0))));

    assertThat(report.totals()).isEmpty();
    assertThat(report.gaps())
        .singleElement()
        .satisfies(gap -> assertThat(gap.reason()).isEqualTo(RunCostReason.PRICE_NOT_CONFIGURED));
  }

  @Test
  @DisplayName("缓存读取大于输入：判 USAGE_INCONSISTENT，不静默取负值")
  void cacheReadGreaterThanPromptIsInconsistent() {
    RunCostReport report =
        ESTIMATOR.estimate(
            RUN_ID, List.of(call("openai", "gpt-x", new Usage(100, 10, 110, 500, 0))));

    assertThat(report.totals()).isEmpty();
    assertThat(report.gaps())
        .singleElement()
        .satisfies(
            gap -> {
              assertThat(gap.reason()).isEqualTo(RunCostReason.USAGE_INCONSISTENT);
              assertThat(gap.usageField()).isEqualTo("cacheReadTokens");
            });
  }

  @Test
  @DisplayName("多模型同币种：明细两行、合计相加")
  void multiModelSameCurrencyIsSummed() {
    ModelPrice summaryModel =
        new ModelPrice(
            "dashscope",
            "qwen-sum",
            "CNY",
            "v1",
            new BigDecimal("1"),
            null,
            null,
            new BigDecimal("2"));

    RunCostReport report =
        new RunCostEstimator(PricingCatalog.of(List.of(VIRTUAL, summaryModel), null))
            .estimate(
                RUN_ID,
                List.of(
                    call("openai", "gpt-x", new Usage(1000, 100, 1100, 200, 0)),
                    call("dashscope", "qwen-sum", new Usage(500, 50, 550, 0, 0))));

    assertThat(report.lines()).hasSize(2);
    assertThat(report.totals()).hasSize(1);
    // 0.0021 + (500×1 + 50×2)/1e6 = 0.0021 + 0.0006
    assertThat(report.amount("CNY")).isEqualByComparingTo(new BigDecimal("0.0027"));
    assertThat(report.complete()).isTrue();
  }

  @Test
  @DisplayName("多币种：合计按币种分行，不相加、currencyMerged 为 false")
  void multiCurrencyIsNotMerged() {
    ModelPrice usd =
        new ModelPrice(
            "openai", "gpt-y", "USD", "v1", new BigDecimal("1"), null, null, new BigDecimal("1"));

    RunCostReport report =
        new RunCostEstimator(PricingCatalog.of(List.of(VIRTUAL, usd), null))
            .estimate(
                RUN_ID,
                List.of(
                    call("openai", "gpt-x", new Usage(1000, 100, 1100, 200, 0)),
                    call("openai", "gpt-y", new Usage(1000, 1000, 2000, 0, 0))));

    assertThat(report.totals()).hasSize(2);
    assertThat(report.amount("CNY")).isEqualByComparingTo(new BigDecimal("0.0021"));
    assertThat(report.amount("USD")).isEqualByComparingTo(new BigDecimal("0.002"));
    assertThat(report.currencyMerged()).isFalse();
    assertThat(report.multiCurrency()).isTrue();
  }

  @Test
  @DisplayName("同一模型多次调用合并为一行，callCount 与 token 合计正确")
  void sameModelCallsAreMerged() {
    RunCostReport report =
        ESTIMATOR.estimate(
            RUN_ID,
            List.of(
                call("openai", "gpt-x", new Usage(1000, 100, 1100, 200, 0)),
                call("openai", "gpt-x", new Usage(1000, 100, 1100, 200, 0))));

    assertThat(report.lines()).hasSize(1);
    RunCostLine line = report.lines().get(0);
    assertThat(line.callCount()).isEqualTo(2);
    assertThat(line.inputTokens()).isEqualTo(1600);
    assertThat(line.cacheReadTokens()).isEqualTo(400);
    assertThat(report.amount("CNY")).isEqualByComparingTo(new BigDecimal("0.0042"));
  }

  @Test
  @DisplayName("缓存用量缺失按 0 计，但在 assumptions 里点名并置标记")
  void cachesAssumedZeroAreDeclared() {
    RunCostReport report =
        ESTIMATOR.estimate(
            RUN_ID, List.of(call("openai", "gpt-x", new Usage(1000, 100, 1100, null, null))));

    assertThat(report.cacheUsageAssumedZero()).isTrue();
    assertThat(report.assumptions()).anySatisfy(text -> assertThat(text).contains("按 0 计"));
    // 缓存读取缺失按 0，那部分输入仍按普通输入计价：1000×2 + 100×4 = 0.0024
    assertThat(report.amount("CNY")).isEqualByComparingTo(new BigDecimal("0.0024"));
  }

  @Test
  @DisplayName("失败尝试不参与计价，单独计数")
  void failedAttemptsAreExcluded() {
    LlmCallAuditRecord failed =
        new LlmCallAuditRecord(
            2L,
            "s",
            RUN_ID,
            true,
            1,
            "openai",
            "gpt-x",
            new Usage(1000, 100, 1100, 200, 0),
            "t",
            false,
            "boom",
            1L,
            AT,
            null,
            null,
            null);

    RunCostReport report =
        ESTIMATOR.estimate(
            RUN_ID, List.of(call("openai", "gpt-x", new Usage(1000, 100, 1100, 200, 0)), failed));

    assertThat(report.failedCallCount()).isEqualTo(1);
    assertThat(report.lines().get(0).callCount()).isEqualTo(1);
    assertThat(report.amount("CNY")).isEqualByComparingTo(new BigDecimal("0.0021"));
  }

  @Test
  @DisplayName("报告带估算范围与计价版本")
  void reportDeclaresScopeAndVersions() {
    RunCostReport report =
        ESTIMATOR.estimate(
            RUN_ID, List.of(call("openai", "gpt-x", new Usage(1000, 100, 1100, 200, 0))));

    assertThat(report.runId()).isEqualTo(RUN_ID);
    assertThat(report.scope()).contains("llm_calls").contains("v1").contains("不含未记录的调用");
    assertThat(report.pricingVersions()).containsExactly("v1");
  }

  @Test
  @DisplayName("同一原因的多次调用合并为一条缺口，callCount 反映影响面")
  void sameGapReasonIsMerged() {
    RunCostReport report =
        ESTIMATOR.estimate(
            RUN_ID,
            List.of(
                call("openai", "ghost", new Usage(1, 1, 2, 0, 0)),
                call("openai", "ghost", new Usage(1, 1, 2, 0, 0)),
                call("openai", "ghost", new Usage(1, 1, 2, 0, 0))));

    assertThat(report.gaps())
        .singleElement()
        .satisfies(gap -> assertThat(gap.callCount()).isEqualTo(3));
  }

  private static LlmCallAuditRecord call(String provider, String model, Usage usage) {
    return new LlmCallAuditRecord(
        1L, "s", RUN_ID, true, 1, provider, model, usage, "t", true, null, 1L, AT, null, null,
        null);
  }
}
