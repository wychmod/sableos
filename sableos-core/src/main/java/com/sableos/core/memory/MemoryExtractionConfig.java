package com.sableos.core.memory;

import java.util.Set;

/**
 * {@code AGENT.md} frontmatter {@code memory_extraction} 段的值对象（027，不可变）。
 *
 * <p>默认关闭；{@code RunMode.PREFLIGHT} 由内核硬排除，不受本配置放开。
 *
 * @param enabled 是否启用自动候选提取
 * @param providerName 提取专用 provider 名（可空，省略则沿用该 Agent 显式 provider.name）
 * @param model 提取专用模型名（可空，省略则沿用该 Agent 显式 provider.model）
 * @param allowedChannels 允许触发提取的渠道名；空集合表示允许所有非排除渠道
 * @param allowedVisibilities 允许触发提取的来源会话可见性；空集合表示两者皆可
 * @param defaultTtlDays 建议有效期默认值（可空，表示无默认过期）
 * @param maxCandidatesPerRun 单次运行最多候选数（硬上限 20）
 * @param sensitivePolicy 敏感数据命中策略
 */
public record MemoryExtractionConfig(
    boolean enabled,
    String providerName,
    String model,
    Set<String> allowedChannels,
    Set<String> allowedVisibilities,
    Integer defaultTtlDays,
    int maxCandidatesPerRun,
    SensitiveExtractionPolicy sensitivePolicy) {

  /** 单次运行候选数默认值。 */
  public static final int DEFAULT_MAX_CANDIDATES = 5;

  /** 单次运行候选数硬上限。 */
  public static final int HARD_MAX_CANDIDATES = 20;

  public MemoryExtractionConfig {
    allowedChannels = (allowedChannels == null) ? Set.of() : Set.copyOf(allowedChannels);
    allowedVisibilities =
        (allowedVisibilities == null) ? Set.of() : Set.copyOf(allowedVisibilities);
    if (maxCandidatesPerRun <= 0) {
      maxCandidatesPerRun = DEFAULT_MAX_CANDIDATES;
    } else if (maxCandidatesPerRun > HARD_MAX_CANDIDATES) {
      maxCandidatesPerRun = HARD_MAX_CANDIDATES;
    }
    sensitivePolicy =
        (sensitivePolicy == null) ? SensitiveExtractionPolicy.FLAG_FOR_REVIEW : sensitivePolicy;
  }

  /** 默认关闭。 */
  public static MemoryExtractionConfig disabled() {
    return new MemoryExtractionConfig(
        false,
        null,
        null,
        Set.of(),
        Set.of(),
        null,
        DEFAULT_MAX_CANDIDATES,
        SensitiveExtractionPolicy.FLAG_FOR_REVIEW);
  }
}
