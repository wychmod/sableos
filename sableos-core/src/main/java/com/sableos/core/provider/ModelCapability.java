package com.sableos.core.provider;

import java.util.Objects;

/**
 * 某个模型实际可用的能力（020 FR-004），供 018 流式、019 预算、020 前置校验与 031 诊断共享。
 *
 * @param contextWindowTokens 上下文窗口上限（> 0）
 * @param maxOutputTokens 最大输出（> 0 且 < 窗口）
 * @param supportsStreamingText 是否支持真实正文增量
 * @param supportsNativeToolCalling 是否支持原生结构化工具往返
 * @param supportsCacheUsage 上游协议是否可能回传缓存用量
 * @param source 能力来源
 */
public record ModelCapability(
    int contextWindowTokens,
    int maxOutputTokens,
    boolean supportsStreamingText,
    boolean supportsNativeToolCalling,
    boolean supportsCacheUsage,
    CapabilitySource source) {

  /** 能力来源。 */
  public enum CapabilitySource {
    CONFIGURED,
    BUILTIN_DEFAULT,
    CONSERVATIVE_FALLBACK
  }

  public ModelCapability {
    if (contextWindowTokens <= 0) {
      throw new IllegalArgumentException("contextWindowTokens 必须大于 0");
    }
    if (maxOutputTokens <= 0 || maxOutputTokens >= contextWindowTokens) {
      throw new IllegalArgumentException("maxOutputTokens 必须大于 0 且小于 contextWindowTokens");
    }
    Objects.requireNonNull(source, "source 不能为空");
  }

  /** 按部分覆写合并到基线上，来源固定为 {@link CapabilitySource#CONFIGURED}。 */
  public ModelCapability override(
      Integer window, Integer maxOutput, Boolean streaming, Boolean nativeTools, Boolean cache) {
    return new ModelCapability(
        window == null ? contextWindowTokens : window,
        maxOutput == null ? maxOutputTokens : maxOutput,
        streaming == null ? supportsStreamingText : streaming,
        nativeTools == null ? supportsNativeToolCalling : nativeTools,
        cache == null ? supportsCacheUsage : cache,
        CapabilitySource.CONFIGURED);
  }
}
