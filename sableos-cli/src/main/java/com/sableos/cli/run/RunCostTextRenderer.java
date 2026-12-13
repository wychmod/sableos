package com.sableos.cli.run;

import com.sableos.core.cost.RunCostGap;
import com.sableos.core.cost.RunCostLine;
import com.sableos.core.cost.RunCostReport;
import com.sableos.core.cost.RunCostTotal;
import java.io.PrintStream;
import java.math.BigDecimal;
import java.util.List;
import java.util.stream.Collectors;

/**
 * 把费用估算报告渲染成 stderr 上的人类可读行（055）。
 *
 * <p><b>为什么不进 stdout</b>：033 的 {@code --output text} 要求 stdout 只有答复正文，035 的 {@code --output json}
 * 固定 13 字段——费用若混进 stdout 会同时破坏两条契约。因此与 035 的轮数诊断同路：显式写 {@link System#err}， 由命令行自己分流。
 *
 * <p>输出形状（每种币一行合计）：
 *
 * <pre>
 *   [费用估算] 0.0021 CNY（计价版本 v1）
 *   [费用估算] 未合并币种：CNY, USD          # 仅在多于一种币时
 *   [费用估算] 已完成 1 次调用，0.0021 CNY 完整可复算
 *   [费用估算] 有 2 项未计价（不计入上述金额，不代表免费，原因如下）  # 仅在存在缺口时
 *   [费用估算] 未计价 - openai/gpt-x inputPerMillion PRICE_FIELD_MISSING ×3
 *   [费用估算] 范围：估算基于已落库的 llm_calls 用量与配置单价（计价版本 v1），不含未记录的调用
 * </pre>
 *
 * <p>金额用 {@code stripTrailingZeros().toPlainString()} 展示：计算层刻意不做舍入，展示层才去掉多余的尾零， 因此验收样例恰好是 {@code
 * 0.0021} 而不是 {@code 0.002100}。
 */
public final class RunCostTextRenderer {

  private static final String PREFIX = "[费用估算] ";

  private RunCostTextRenderer() {
    // 纯静态渲染器，不允许实例化。
  }

  /**
   * 渲染报告；{@code null}（未开启费用估算）时不输出任何内容。
   *
   * @param err 目标流（生产为 {@code System.err}）
   * @param report 费用报告；null 直接返回
   */
  public static void render(PrintStream err, RunCostReport report) {
    if (err == null || report == null) {
      return;
    }
    List<RunCostTotal> totals = report.totals();
    if (totals.isEmpty()) {
      // 一次调用都没计价：必须明说「没算出钱」，不能打印一个 0 冒充免费。
      err.println(PREFIX + "本次运行没有可计价的调用");
    } else {
      for (RunCostTotal total : totals) {
        err.println(
            PREFIX
                + format(total.amount())
                + " "
                + total.currency()
                + "（计价版本 "
                + versionText(report, total.currency())
                + "）");
      }
    }
    if (report.multiCurrency()) {
      err.println(PREFIX + "未合并币种：" + currencies(report));
    }
    err.println(PREFIX + completenessText(report));
    for (RunCostGap gap : report.gaps()) {
      err.println(PREFIX + "未计价 - " + gapText(gap));
    }
    err.println(PREFIX + "范围：" + report.scope());
    for (String assumption : report.assumptions()) {
      err.println(PREFIX + "口径：" + assumption);
    }
  }

  /** 每币种的计价版本：同币多模型多版本时按顿号连接去重。 */
  private static String versionText(RunCostReport report, String currency) {
    List<String> versions =
        report.lines().stream()
            .filter(line -> line.currency().equals(currency))
            .map(RunCostLine::version)
            .distinct()
            .toList();
    return versions.isEmpty() ? "未配置" : String.join("、", versions);
  }

  private static String currencies(RunCostReport report) {
    return report.totals().stream().map(RunCostTotal::currency).collect(Collectors.joining(", "));
  }

  private static String completenessText(RunCostReport report) {
    int priced = report.totals().stream().mapToInt(RunCostTotal::callCount).sum();
    String base = "已计价 " + priced + " 次调用";
    String failed =
        report.failedCallCount() == 0 ? "" : "；" + report.failedCallCount() + " 次失败尝试不参与计价";
    if (report.complete()) {
      return base + failed + "，结果完整可复算";
    }
    return base + failed + "；有 " + report.gaps().size() + " 项未计价（不计入上述金额，不代表免费）";
  }

  private static String gapText(RunCostGap gap) {
    StringBuilder builder = new StringBuilder();
    builder.append(gap.provider() == null ? "任意服务商" : gap.provider());
    builder.append('/');
    builder.append(gap.model() == null ? "未知模型" : gap.model());
    if (gap.usageField() != null) {
      builder.append(" 用量字段 ").append(gap.usageField());
    }
    if (gap.pricingField() != null) {
      builder.append(" 单价 ").append(gap.pricingField());
    }
    builder.append(' ').append(gap.reason().name()).append(" ×").append(gap.callCount());
    return builder.toString();
  }

  private static String format(BigDecimal amount) {
    BigDecimal stripped = amount.stripTrailingZeros();
    // 0 经 stripTrailingZeros 后 scale 可能是负数，toPlainString 已能正确输出 "0"。
    return stripped.scale() < 0 ? stripped.setScale(0).toPlainString() : stripped.toPlainString();
  }
}
