package com.sableos.cli.run;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.cost.RunCostGap;
import com.sableos.core.cost.RunCostLine;
import com.sableos.core.cost.RunCostReason;
import com.sableos.core.cost.RunCostReport;
import com.sableos.core.cost.RunCostTotal;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 055：费用报告只在 stderr 渲染，金额去尾零，缺失必须明说「不代表免费」。 */
class RunCostTextRendererTest {

  private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
  private final PrintStream err = new PrintStream(bytes, true, StandardCharsets.UTF_8);

  @Test
  @DisplayName("未开启费用估算（报告为 null）：零输出")
  void nullReportRendersNothing() {
    RunCostTextRenderer.render(err, null);

    assertThat(text()).isEmpty();
  }

  @Test
  @DisplayName("验收样例：0.0021 CNY（版本 v1），金额去尾零")
  void rendersAmountWithoutTrailingZeros() {
    RunCostTextRenderer.render(err, completeReport(new BigDecimal("0.002100"), "CNY"));

    assertThat(text())
        .contains("[费用估算] 0.0021 CNY（计价版本 v1）")
        .contains("范围：")
        .doesNotContain("未合并币种")
        .doesNotContain("未计价");
  }

  @Test
  @DisplayName("多币种：每种币一行合计，并标注未合并")
  void multiCurrencyIsNotMerged() {
    RunCostReport report =
        new RunCostReport(
            "run_1",
            List.of(
                new RunCostTotal("CNY", new BigDecimal("0.0021"), 1, 1),
                new RunCostTotal("USD", new BigDecimal("0.002"), 1, 1)),
            List.of(line("CNY", new BigDecimal("0.0021")), line("USD", new BigDecimal("0.002"))),
            List.of(),
            List.of("v1"),
            "估算基于已落库的 llm_calls 用量与配置单价（计价版本 v1），不含未记录的调用",
            List.of("缓存用量与输入用量均按上游原值计价，未做任何按零退化"),
            false,
            false,
            0);

    RunCostTextRenderer.render(err, report);

    assertThat(text())
        .contains("[费用估算] 0.0021 CNY")
        .contains("[费用估算] 0.002 USD")
        .contains("未合并币种：CNY, USD");
  }

  @Test
  @DisplayName("有缺口：明说「不计入上述金额，不代表免费」并逐条列出原因")
  void gapsAreListedExplicitly() {
    RunCostReport report =
        new RunCostReport(
            "run_1",
            List.of(new RunCostTotal("CNY", new BigDecimal("0.0021"), 1, 1)),
            List.of(line("CNY", new BigDecimal("0.0021"))),
            List.of(
                new RunCostGap(
                    "openai", "gpt-x", "promptTokens", null, RunCostReason.USAGE_MISSING, 2)),
            List.of("v1"),
            "估算基于已落库的 llm_calls 用量与配置单价（计价版本 v1），不含未记录的调用",
            List.of("缓存用量与输入用量均按上游原值计价，未做任何按零退化"),
            false,
            false,
            0);

    RunCostTextRenderer.render(err, report);

    assertThat(text())
        .contains("有 1 项未计价")
        .contains("不代表免费")
        .contains("openai/gpt-x 用量字段 promptTokens USAGE_MISSING ×2");
  }

  @Test
  @DisplayName("没有任何可计价调用：明说不打印 0 冒充免费")
  void noPricedCallsSaysSo() {
    RunCostReport report =
        new RunCostReport(
            "run_1",
            List.of(),
            List.of(),
            List.of(
                new RunCostGap(null, "ghost", null, null, RunCostReason.PRICE_NOT_CONFIGURED, 1)),
            List.of(),
            "估算基于已落库的 llm_calls 用量与配置单价（计价版本 未配置），不含未记录的调用",
            List.of("缓存用量与输入用量均按上游原值计价，未做任何按零退化"),
            false,
            false,
            0);

    RunCostTextRenderer.render(err, report);

    assertThat(text()).contains("本次运行没有可计价的调用").contains("未配置");
    assertThat(text()).doesNotContain("[费用估算] 0 CNY");
  }

  @Test
  @DisplayName("缓存缺失按零的口径写进输出")
  void cacheAssumedZeroAssumptionIsShown() {
    RunCostReport report =
        new RunCostReport(
            "run_1",
            List.of(new RunCostTotal("CNY", new BigDecimal("0.0024"), 1, 1)),
            List.of(line("CNY", new BigDecimal("0.0024"))),
            List.of(),
            List.of("v1"),
            "估算基于已落库的 llm_calls 用量与配置单价（计价版本 v1），不含未记录的调用",
            List.of("存在缓存用量缺失的调用：缺失的缓存读取 / 写入按 0 计"),
            false,
            true,
            0);

    RunCostTextRenderer.render(err, report);

    assertThat(text()).contains("按 0 计");
  }

  private static RunCostReport completeReport(BigDecimal amount, String currency) {
    return new RunCostReport(
        "run_1",
        List.of(new RunCostTotal(currency, amount, 1, 1)),
        List.of(line(currency, amount)),
        List.of(),
        List.of("v1"),
        "估算基于已落库的 llm_calls 用量与配置单价（计价版本 v1），不含未记录的调用",
        List.of("缓存用量与输入用量均按上游原值计价，未做任何按零退化"),
        false,
        false,
        0);
  }

  private static RunCostLine line(String currency, BigDecimal amount) {
    return new RunCostLine("openai", "gpt-x", currency, "v1", 1, 800L, 200L, 0L, 100L, amount);
  }

  private String text() {
    return bytes.toString(StandardCharsets.UTF_8);
  }
}
