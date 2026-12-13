package com.sableos.core.cost;

import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;

/**
 * 一次运行的费用估算报告（055）。
 *
 * <p><b>估算范围</b>由 {@link #scope()} 明示：只含已落库的 {@code llm_calls}，不含未记录的调用；失败尝试不计价。 <b>计价版本</b>由
 * {@link #pricingVersions()} 交代，同一个报告里可能有多条（多模型各自版本）。
 *
 * <p><b>完整性</b>：{@link #gaps()} 为空才算 {@link #complete()}；有缺口时 {@code amount} 只是「已知部分」，
 * 不代表「免费」。{@link #cacheUsageAssumedZero()} 与 {@link #assumptions()} 交代「缓存用量缺失按 0」这一退化
 * ——那部分输入仍按普通输入计价，不会漏收，但消费方有权知道。
 *
 * @param runId 运行标识
 * @param totals 按币种的合计，每种币一条；不同币种不合并
 * @param lines 按 {@code (provider, model, currency, version)} 的明细
 * @param gaps 未计价原因清单（同一原因按条数合并）
 * @param pricingVersions 本次用到的计价版本集合
 * @param scope 估算范围的人可读说明
 * @param assumptions 口径退化说明（缺失按零等）
 * @param currencyMerged 是否把不同币种合并成一个数；本实现恒为 {@code false}
 * @param cacheUsageAssumedZero 是否存在「缓存用量缺失按 0」的调用
 * @param failedCallCount 失败尝试条数（不参与计价）
 */
public record RunCostReport(
    String runId,
    List<RunCostTotal> totals,
    List<RunCostLine> lines,
    List<RunCostGap> gaps,
    List<String> pricingVersions,
    String scope,
    List<String> assumptions,
    boolean currencyMerged,
    boolean cacheUsageAssumedZero,
    int failedCallCount) {

  public RunCostReport {
    Objects.requireNonNull(runId, "runId 不能为空");
    totals = totals == null ? List.of() : List.copyOf(totals);
    lines = lines == null ? List.of() : List.copyOf(lines);
    gaps = gaps == null ? List.of() : List.copyOf(gaps);
    pricingVersions = pricingVersions == null ? List.of() : List.copyOf(pricingVersions);
    assumptions = assumptions == null ? List.of() : List.copyOf(assumptions);
    if (failedCallCount < 0) {
      throw new IllegalArgumentException("failedCallCount 不能为负");
    }
  }

  /** 所有调用都已计价（没有缺失原因）。明确零用量的调用不会产生缺口。 */
  public boolean complete() {
    return gaps.isEmpty();
  }

  /** 该币种的合计；没有该币种的明细时返回 {@code null}（不伪造 0）。 */
  public BigDecimal amount(String currency) {
    for (RunCostTotal total : totals) {
      if (total.currency().equals(currency)) {
        return total.amount();
      }
    }
    return null;
  }

  /** 是否涉及多于一种币（用于「未合并」提示）。 */
  public boolean multiCurrency() {
    return totals.size() > 1;
  }
}
