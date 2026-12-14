package com.sableos.core.cost;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 计价配置的不可变索引（055）。
 *
 * <p>解析顺序固定为「精确 {@code (provider, model)} → 通配 {@code (null, model)}」，两者都缺时才判 {@link
 * RunCostReason#PRICE_NOT_CONFIGURED}。构造即校验（启动期快速失败）：
 *
 * <ul>
 *   <li>同一 {@code (provider, model, version)} 出现两次 —— 重复键无法判定谁生效；
 *   <li>同一 {@code (provider, model)} 有多个版本，但没有 {@code activeVersion} 指定用哪个；
 *   <li>指定了 {@code activeVersion}，但某模型的多版本候选里没有该版本。
 * </ul>
 *
 * <p>不猜「取最新版本」：版本是运维语义（例如某服务商调价），按字典序或时间序猜都会静默算错钱。
 */
public final class PricingCatalog {

  private static final String SEPARATOR = "\u0000";

  /** 精确 {@code (provider, model)} → 条目。 */
  private final Map<String, ModelPrice> exact;

  /** 通配 {@code (null, model)} → 条目。 */
  private final Map<String, ModelPrice> wildcard;

  /** 实际生效的计价版本集合（按配置顺序去重）。 */
  private final List<String> versions;

  private PricingCatalog(
      Map<String, ModelPrice> exact, Map<String, ModelPrice> wildcard, List<String> versions) {
    this.exact = Map.copyOf(exact);
    this.wildcard = Map.copyOf(wildcard);
    this.versions = List.copyOf(versions);
  }

  /** 空清单：任何调用都判 {@link RunCostReason#PRICE_NOT_CONFIGURED}，不抛异常。 */
  public static PricingCatalog empty() {
    return new PricingCatalog(Map.of(), Map.of(), List.of());
  }

  /**
   * 由配置条目构造索引并完成全部校验。
   *
   * @param entries 计价条目；{@code null} 视作空清单
   * @param activeVersion 多版本时显式指定的生效版本；{@code null} / 空白表示每个模型只允许单版本
   * @return 不可变索引
   * @throws IllegalArgumentException 任一校验失败，消息点名具体条目
   */
  public static PricingCatalog of(List<ModelPrice> entries, String activeVersion) {
    List<ModelPrice> items = entries == null ? List.of() : entries;
    String active = activeVersion == null || activeVersion.isBlank() ? null : activeVersion.trim();
    Map<String, List<ModelPrice>> groups = new LinkedHashMap<>();
    Set<String> seen = new HashSet<>();
    for (int index = 0; index < items.size(); index++) {
      ModelPrice entry = items.get(index);
      if (entry == null) {
        throw new IllegalArgumentException("pricing.entries[" + index + "] 不能为空");
      }
      String unique = entry.provider() + SEPARATOR + entry.model() + SEPARATOR + entry.version();
      if (!seen.add(unique)) {
        throw new IllegalArgumentException(
            "pricing.entries 中 (provider="
                + entry.provider()
                + ", model="
                + entry.model()
                + ", version="
                + entry.version()
                + ") 重复");
      }
      groups
          .computeIfAbsent(groupKey(entry.provider(), entry.model()), key -> new ArrayList<>())
          .add(entry);
    }

    Map<String, ModelPrice> exact = new LinkedHashMap<>();
    Map<String, ModelPrice> wildcard = new LinkedHashMap<>();
    List<String> versions = new ArrayList<>();
    for (Map.Entry<String, List<ModelPrice>> group : groups.entrySet()) {
      ModelPrice chosen = select(group.getValue(), active);
      Map<String, ModelPrice> target = chosen.provider() == null ? wildcard : exact;
      target.put(group.getKey(), chosen);
      if (!versions.contains(chosen.version())) {
        versions.add(chosen.version());
      }
    }
    return new PricingCatalog(exact, wildcard, versions);
  }

  /**
   * 解析某次调用适用的价格。
   *
   * @param provider 审计里的服务商名；{@code null} 时只可能命中通配条目
   * @param model 审计里的模型名
   * @return 适用的条目；两者都缺时返回 {@code null}（由调用方记 {@code PRICE_NOT_CONFIGURED}）
   */
  public ModelPrice resolve(String provider, String model) {
    if (model == null || model.isBlank()) {
      return null;
    }
    ModelPrice found = exact.get(groupKey(provider, model));
    if (found != null) {
      return found;
    }
    return wildcard.get(groupKey(null, model));
  }

  /** 实际生效的计价版本集合（按配置顺序去重）。 */
  public List<String> versions() {
    return versions;
  }

  /** 是否没有任何可用条目。 */
  public boolean isEmpty() {
    return exact.isEmpty() && wildcard.isEmpty();
  }

  /**
   * 在同一 {@code (provider, model)} 的候选版本里选出生效条目。
   *
   * <p>单版本直接用它（{@code activeVersion} 只用于多版本消歧，不强制所有模型同版本）；多版本必须由 {@code activeVersion}
   * 指名，且该版本必须在候选里。
   */
  private static ModelPrice select(List<ModelPrice> candidates, String active) {
    if (candidates.size() == 1) {
      return candidates.get(0);
    }
    ModelPrice first = candidates.get(0);
    if (active == null) {
      throw new IllegalArgumentException(
          "model="
              + first.model()
              + "（provider="
              + first.provider()
              + "）存在多个计价版本 "
              + versionsOf(candidates)
              + "，必须配置 sableos.pricing.active-version");
    }
    for (ModelPrice candidate : candidates) {
      if (candidate.version().equals(active)) {
        return candidate;
      }
    }
    throw new IllegalArgumentException(
        "sableos.pricing.active-version="
            + active
            + " 不在 model="
            + first.model()
            + "（provider="
            + first.provider()
            + "）的候选版本 "
            + versionsOf(candidates)
            + " 中");
  }

  private static List<String> versionsOf(List<ModelPrice> candidates) {
    return candidates.stream().map(ModelPrice::version).toList();
  }

  private static String groupKey(String provider, String model) {
    return (provider == null ? "" : provider) + SEPARATOR + model;
  }
}
