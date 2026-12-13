package com.sableos.core.cost;

import com.sableos.core.provider.Usage;
import com.sableos.core.run.RunAuditReader;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 按 {@code llm_calls} 审计估算一次运行的费用（055）。
 *
 * <p>纯函数：输入 runId 与审计行，输出报告；不碰 IO、不加锁、不缓存。全部金额用 {@link BigDecimal}， 「每百万 Token」用 {@code
 * movePointLeft(6)} 做精确十进制移位 —— 不用 {@code divide}（会引入精度与舍入策略）， 也不用 {@code double}（0.0021
 * 在二进制里不可表示）。
 *
 * <h2>每条成功调用的判定顺序</h2>
 *
 * <ol>
 *   <li>{@code usage == null} → {@code USAGE_MISSING}（{@code usageField=usage}）
 *   <li>{@code promptTokens == null} → {@code USAGE_MISSING}
 *   <li>{@code completionTokens == null} → {@code USAGE_MISSING}
 *   <li>{@code cacheReadTokens > promptTokens} → {@code USAGE_INCONSISTENT}
 *   <li>解析不到价格条目 → {@code PRICE_NOT_CONFIGURED}
 *   <li>某分项用量非零而其单价为 null → {@code PRICE_FIELD_MISSING}（每项一条）
 * </ol>
 *
 * <p>命中任一条即**整条调用不可计价**（不产生金额、不进明细行）；明确零用量从不因缺价失败。
 */
public final class RunCostEstimator {

  /** 每百万 Token 的缩放指数。 */
  private static final int PER_MILLION_SCALE = 6;

  /** 固定口径说明的第一句：范围与「不含未记录调用」。 */
  private static final String SCOPE_TEMPLATE =
      "估算基于已落库的 llm_calls 用量与配置单价（计价版本 %s），不含未记录的调用；失败尝试不参与计价";

  private final PricingCatalog catalog;

  public RunCostEstimator(PricingCatalog catalog) {
    this.catalog = catalog == null ? PricingCatalog.empty() : catalog;
  }

  /**
   * 估算一次运行的费用。
   *
   * @param runId 运行标识
   * @param calls 归属该 runId 的模型审计；{@code null} 视为空
   * @return 报告；没有任何调用时为全零且 {@link RunCostReport#complete() complete()==true}
   */
  public RunCostReport estimate(String runId, List<RunAuditReader.LlmCallAuditRecord> calls) {
    Map<String, RunCostLine> lines = new LinkedHashMap<>();
    Map<String, RunCostGap> gaps = new LinkedHashMap<>();
    int failed = 0;
    boolean cacheAssumedZero = false;
    for (RunAuditReader.LlmCallAuditRecord call :
        calls == null ? List.<RunAuditReader.LlmCallAuditRecord>of() : calls) {
      if (call == null) {
        continue;
      }
      if (!call.success()) {
        failed++;
        continue;
      }
      Priced priced = price(call, gaps);
      if (priced == null) {
        continue;
      }
      cacheAssumedZero = cacheAssumedZero || priced.cacheAssumedZero();
      String key =
          RunCostLine.keyOf(
              call.provider(), call.model(), priced.price().currency(), priced.price().version());
      RunCostLine existing =
          lines.getOrDefault(
              key,
              new RunCostLine(
                  call.provider(),
                  call.model(),
                  priced.price().currency(),
                  priced.price().version(),
                  0,
                  0L,
                  0L,
                  0L,
                  0L,
                  BigDecimal.ZERO));
      lines.put(
          key,
          existing.plus(
              1,
              priced.inputTokens(),
              priced.cacheReadTokens(),
              priced.cacheWriteTokens(),
              priced.outputTokens(),
              priced.amount()));
    }
    List<RunCostLine> ordered = List.copyOf(lines.values());
    List<String> versions = versionsOf(ordered);
    return new RunCostReport(
        runId == null ? "" : runId,
        totalsOf(ordered),
        ordered,
        List.copyOf(gaps.values()),
        versions,
        String.format(SCOPE_TEMPLATE, versionsText(versions)),
        assumptionsOf(cacheAssumedZero),
        false,
        cacheAssumedZero,
        failed);
  }

  /**
   * 本次真正用到的计价版本：取自已计价明细行。
   *
   * <p>一条都没计价时回落到配置里的版本集合——报告仍要交代「拿哪份价目表算的」，即使结果是全部不可计价 （例如所有调用都缺用量）。两者都空才显示「未配置」。
   */
  private List<String> versionsOf(List<RunCostLine> lines) {
    List<String> used = new ArrayList<>();
    for (RunCostLine line : lines) {
      if (!used.contains(line.version())) {
        used.add(line.version());
      }
    }
    return used.isEmpty() ? catalog.versions() : List.copyOf(used);
  }

  /** 单条调用计价；不可计价时把原因写进 {@code gaps} 并返回 null。 */
  private Priced price(RunAuditReader.LlmCallAuditRecord call, Map<String, RunCostGap> gaps) {
    Usage usage = call.usage();
    if (usage == null) {
      gap(gaps, call, "usage", null, RunCostReason.USAGE_MISSING);
      return null;
    }
    if (usage.promptTokens() == null) {
      gap(gaps, call, "promptTokens", null, RunCostReason.USAGE_MISSING);
      return null;
    }
    if (usage.completionTokens() == null) {
      gap(gaps, call, "completionTokens", null, RunCostReason.USAGE_MISSING);
      return null;
    }
    int prompt = usage.promptTokens();
    int cacheRead = usage.cacheReadTokens() == null ? 0 : usage.cacheReadTokens();
    int cacheWrite = usage.cacheWriteTokens() == null ? 0 : usage.cacheWriteTokens();
    boolean cacheAssumedZero = usage.cacheReadTokens() == null || usage.cacheWriteTokens() == null;
    int completion = usage.completionTokens();
    if (cacheRead > prompt) {
      gap(gaps, call, "cacheReadTokens", null, RunCostReason.USAGE_INCONSISTENT);
      return null;
    }
    ModelPrice price = catalog.resolve(call.provider(), call.model());
    if (price == null) {
      gap(gaps, call, null, null, RunCostReason.PRICE_NOT_CONFIGURED);
      return null;
    }
    long input = (long) prompt - cacheRead;
    if (missingPrice(price.inputPerMillion(), input)) {
      gap(gaps, call, null, "inputPerMillion", RunCostReason.PRICE_FIELD_MISSING);
      return null;
    }
    if (missingPrice(price.cacheReadPerMillion(), cacheRead)) {
      gap(gaps, call, null, "cacheReadPerMillion", RunCostReason.PRICE_FIELD_MISSING);
      return null;
    }
    if (missingPrice(price.cacheWritePerMillion(), cacheWrite)) {
      gap(gaps, call, null, "cacheWritePerMillion", RunCostReason.PRICE_FIELD_MISSING);
      return null;
    }
    if (missingPrice(price.outputPerMillion(), completion)) {
      gap(gaps, call, null, "outputPerMillion", RunCostReason.PRICE_FIELD_MISSING);
      return null;
    }
    BigDecimal amount =
        amount(input, price.inputPerMillion())
            .add(amount(cacheRead, price.cacheReadPerMillion()))
            .add(amount(cacheWrite, price.cacheWritePerMillion()))
            .add(amount(completion, price.outputPerMillion()));
    return new Priced(price, input, cacheRead, cacheWrite, completion, amount, cacheAssumedZero);
  }

  /** 明确零不需要价格；只有非零用量缺价才不可计价。 */
  private static boolean missingPrice(BigDecimal unitPrice, long tokens) {
    return tokens > 0 && unitPrice == null;
  }

  /**
   * 用量 × 每百万单价。价格缺失且用量为零时返回 {@link BigDecimal#ZERO}（零调用项对金额无贡献）。
   *
   * <p>先乘（整数 × 十进制，精确）再 {@code movePointLeft(6)}（十进制移位，精确），全程无舍入。
   */
  private static BigDecimal amount(long tokens, BigDecimal unitPrice) {
    if (tokens == 0) {
      return BigDecimal.ZERO;
    }
    return unitPrice.multiply(BigDecimal.valueOf(tokens)).movePointLeft(PER_MILLION_SCALE);
  }

  private static List<RunCostTotal> totalsOf(List<RunCostLine> lines) {
    Map<String, BigDecimal> amounts = new LinkedHashMap<>();
    Map<String, Integer> lineCounts = new LinkedHashMap<>();
    Map<String, Integer> callCounts = new LinkedHashMap<>();
    for (RunCostLine line : lines) {
      amounts.merge(line.currency(), line.amount(), BigDecimal::add);
      lineCounts.merge(line.currency(), 1, Integer::sum);
      callCounts.merge(line.currency(), line.callCount(), Integer::sum);
    }
    List<RunCostTotal> totals = new ArrayList<>();
    for (Map.Entry<String, BigDecimal> entry : amounts.entrySet()) {
      String currency = entry.getKey();
      totals.add(
          new RunCostTotal(
              currency, entry.getValue(), lineCounts.get(currency), callCounts.get(currency)));
    }
    return totals;
  }

  private static List<String> assumptionsOf(boolean cacheAssumedZero) {
    if (!cacheAssumedZero) {
      return List.of("缓存用量与输入用量均按上游原值计价，未做任何按零退化");
    }
    return List.of(
        "存在缓存用量缺失的调用：缺失的缓存读取 / 写入按 0 计，那部分输入仍按普通输入单价计价（不会漏收）",
        "明确零（0）与缺失（null）严格区分：明确零不产生费用，缺失只影响缓存分项的精确度");
  }

  private static String versionsText(List<String> versions) {
    return versions.isEmpty() ? "未配置" : String.join(", ", versions);
  }

  private static void gap(
      Map<String, RunCostGap> gaps,
      RunAuditReader.LlmCallAuditRecord call,
      String usageField,
      String pricingField,
      RunCostReason reason) {
    String key = RunCostGap.keyOf(call.provider(), call.model(), usageField, pricingField, reason);
    RunCostGap existing = gaps.get(key);
    gaps.put(
        key,
        existing == null
            ? new RunCostGap(call.provider(), call.model(), usageField, pricingField, reason, 1)
            : existing.plus(1));
  }

  /** 一次调用的计价中间结果。 */
  private record Priced(
      ModelPrice price,
      long inputTokens,
      long cacheReadTokens,
      long cacheWriteTokens,
      long outputTokens,
      BigDecimal amount,
      boolean cacheAssumedZero) {}
}
