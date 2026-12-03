package com.sableos.provider;

import com.sableos.core.provider.ModelCapability;
import com.sableos.core.provider.ModelCapability.CapabilitySource;
import com.sableos.core.provider.ModelCapabilityRegistry;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * {@link ModelCapabilityRegistry} 的默认实现：显式配置 &gt; 内置基线 &gt; 保守兜底（research D-04）。
 *
 * <p>只读不可变映射，无锁；构造时把 {@code sableos.providers[*].models.*} 折成快照。
 */
public class ConfiguredModelCapabilityRegistry implements ModelCapabilityRegistry {

  private final ProvidersProperties properties;
  private final Map<String, String> types = new HashMap<>();

  public ConfiguredModelCapabilityRegistry(ProvidersProperties properties) {
    this.properties = properties;
    for (ProvidersProperties.Provider provider : properties.providers()) {
      types.put(provider.name(), provider.effectiveType());
    }
  }

  @Override
  public ModelCapability resolve(String providerName, String modelName) {
    return findConfigured(providerName, modelName)
        .orElseGet(() -> resolveBuiltinOrFallback(providerName, modelName));
  }

  @Override
  public Optional<ModelCapability> findConfigured(String providerName, String modelName) {
    ProvidersProperties.Provider provider = provider(providerName);
    if (provider == null || modelName == null) {
      return Optional.empty();
    }
    ProvidersProperties.ModelConfig config = provider.models().get(modelName);
    if (config == null) {
      return Optional.empty();
    }
    ModelCapability base = resolveBuiltinOrFallback(providerName, modelName);
    return Optional.of(
        base.override(
            config.contextWindowTokens(),
            config.maxOutputTokens(),
            config.supportsStreamingText(),
            config.supportsNativeToolCalling(),
            config.supportsCacheUsage()));
  }

  private ModelCapability resolveBuiltinOrFallback(String providerName, String modelName) {
    String type = types.getOrDefault(providerName, ProvidersProperties.TYPE_OPENAI);
    ModelCapability builtin = BuiltinModelCapabilities.builtin(type, modelName);
    return builtin != null ? builtin : BuiltinModelCapabilities.fallback(type);
  }

  private ProvidersProperties.Provider provider(String name) {
    if (name == null) {
      return null;
    }
    for (ProvidersProperties.Provider provider : properties.providers()) {
      if (provider.name().equals(name)) {
        return provider;
      }
    }
    return null;
  }

  /** 配置了模型但只覆写了部分字段时，来源标记为 {@link CapabilitySource#CONFIGURED}。 */
  static CapabilitySource sourceOf(ModelCapability capability) {
    return capability.source();
  }
}
