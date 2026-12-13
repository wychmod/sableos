package com.sableos.web.api.dto;

import com.sableos.core.cost.RunCostGap;
import com.sableos.core.cost.RunCostLine;
import com.sableos.core.cost.RunCostReport;
import com.sableos.core.cost.RunCostTotal;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.math.BigDecimal;
import java.util.List;

/**
 * 费用估算报告的对外视图（055）。
 *
 * <p>金额一律用 {@code String}（plain 十进制）：JSON 数字在部分客户端会按 double 解析，{@code 0.0021} 与 {@code 0.002100}
 * 的末位差异正是本规格要精确复算的部分，用字符串把精度交还给消费方。
 *
 * @param runId 运行标识
 * @param complete 是否所有调用都已计价（{@code gaps} 为空）
 * @param currencyMerged 是否合并过不同币种；本实现恒为 false
 * @param cacheUsageAssumedZero 是否存在「缓存用量缺失按 0」的调用
 * @param failedCallCount 失败尝试条数（不参与计价）
 * @param pricingVersions 本次用到的计价版本
 * @param scope 估算范围说明
 * @param assumptions 口径退化说明
 * @param totals 按币种合计（不同币种不合并）
 * @param lines 按 {@code (provider, model, currency, version)} 的明细
 * @param gaps 未计价原因清单
 */
@SuppressFBWarnings(
    value = {"EI_EXPOSE_REP", "EI_EXPOSE_REP2"},
    justification =
        "确认误报：三个列表都由 RunCostReport 的不可变副本投影而来，构造器里已复制为不可变 List；"
            + "记录只读展示，不修改其中元素。撤销条件：改为直接暴露报告内部的集合或允许调用方改元素。")
public record RunCostView(
    String runId,
    boolean complete,
    boolean currencyMerged,
    boolean cacheUsageAssumedZero,
    int failedCallCount,
    List<String> pricingVersions,
    String scope,
    List<String> assumptions,
    List<TotalView> totals,
    List<LineView> lines,
    List<GapView> gaps) {

  /** 从核心报告投影（core 不依赖 web，故转换留在 web 侧）。 */
  public static RunCostView from(RunCostReport report) {
    if (report == null) {
      return null;
    }
    return new RunCostView(
        report.runId(),
        report.complete(),
        report.currencyMerged(),
        report.cacheUsageAssumedZero(),
        report.failedCallCount(),
        report.pricingVersions(),
        report.scope(),
        report.assumptions(),
        report.totals().stream().map(RunCostView::total).toList(),
        report.lines().stream().map(RunCostView::line).toList(),
        report.gaps().stream().map(RunCostView::gap).toList());
  }

  private static TotalView total(RunCostTotal total) {
    return new TotalView(
        total.currency(), plain(total.amount()), total.lineCount(), total.callCount());
  }

  private static LineView line(RunCostLine line) {
    return new LineView(
        line.provider(),
        line.model(),
        line.currency(),
        line.version(),
        line.callCount(),
        line.inputTokens(),
        line.cacheReadTokens(),
        line.cacheWriteTokens(),
        line.outputTokens(),
        plain(line.amount()));
  }

  private static GapView gap(RunCostGap gap) {
    return new GapView(
        gap.provider(),
        gap.model(),
        gap.usageField(),
        gap.pricingField(),
        gap.reason().name(),
        gap.callCount());
  }

  private static String plain(BigDecimal amount) {
    return amount.toPlainString();
  }

  /** 单币种合计。 */
  public record TotalView(String currency, String amount, int lineCount, int callCount) {}

  /** 单个模型的计价明细。 */
  public record LineView(
      String provider,
      String model,
      String currency,
      String version,
      int callCount,
      long inputTokens,
      long cacheReadTokens,
      long cacheWriteTokens,
      long outputTokens,
      String amount) {}

  /** 一条未计价原因。 */
  public record GapView(
      String provider,
      String model,
      String usageField,
      String pricingField,
      String reason,
      int callCount) {}
}
