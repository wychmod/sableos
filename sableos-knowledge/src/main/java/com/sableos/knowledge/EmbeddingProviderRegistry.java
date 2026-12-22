package com.sableos.knowledge;

import com.sableos.core.knowledge.EmbeddingProvider;
import com.sableos.core.knowledge.KnowledgeErrorCode;
import com.sableos.core.knowledge.KnowledgeException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** 显式 name -> provider 注册表；非法/未知类型启动期失败，绝不回退类型扫描。 */
public final class EmbeddingProviderRegistry {

  private final boolean enabled;
  private final String defaultProvider;
  private final Map<String, EmbeddingProvider> providers;

  public EmbeddingProviderRegistry(
      boolean enabled, String defaultProvider, List<EmbeddingProviderDefinition> definitions) {
    this.enabled = enabled;
    this.defaultProvider = defaultProvider == null ? null : defaultProvider.trim();
    Map<String, EmbeddingProvider> registered = new LinkedHashMap<>();
    if (definitions != null) {
      for (EmbeddingProviderDefinition definition : definitions) {
        if (!enabled) {
          break;
        }
        String type = definition.providerType();
        EmbeddingProvider provider;
        if ("openai".equals(type) || "dashscope".equals(type)) {
          provider = new OpenAiEmbeddingProvider(definition);
        } else if ("mock".equals(type)) {
          provider =
              new MockEmbeddingProvider(
                  definition.name(), definition.model(), defaultDim(definition));
        } else {
          throw new KnowledgeException(
              KnowledgeErrorCode.EMBEDDING_NOT_CONFIGURED, "未知 embedding provider type：" + type);
        }
        if (registered.put(provider.name(), provider) != null) {
          throw new KnowledgeException(
              KnowledgeErrorCode.EMBEDDING_NOT_CONFIGURED,
              "重复的 embedding provider 名称：" + provider.name());
        }
      }
    }
    this.providers = Map.copyOf(registered);
    requireDefaultRegistered();
  }

  /** 显式注入已构造 provider 的测试 / SPI 入口；仍然只按名称映射，不做类型扫描。 */
  public EmbeddingProviderRegistry(
      boolean enabled, String defaultProvider, Map<String, EmbeddingProvider> providers) {
    this.enabled = enabled;
    this.defaultProvider = defaultProvider == null ? null : defaultProvider.trim();
    this.providers = providers == null ? Map.of() : Map.copyOf(providers);
    requireDefaultRegistered();
  }

  public boolean enabled() {
    return enabled;
  }

  public Optional<EmbeddingProvider> defaultEmbeddingProvider() {
    if (!enabled || defaultProvider == null || defaultProvider.isBlank()) {
      return Optional.empty();
    }
    return Optional.ofNullable(providers.get(defaultProvider));
  }

  public Optional<EmbeddingProvider> find(String name) {
    if (!enabled || name == null || name.isBlank()) {
      return Optional.empty();
    }
    return Optional.ofNullable(providers.get(name.trim()));
  }

  public List<String> names() {
    return providers.keySet().stream().sorted().toList();
  }

  private void requireDefaultRegistered() {
    if (enabled
        && defaultProvider != null
        && !defaultProvider.isBlank()
        && !providers.containsKey(defaultProvider)) {
      throw new KnowledgeException(
          KnowledgeErrorCode.EMBEDDING_NOT_CONFIGURED,
          "默认 embedding provider 未登记：" + defaultProvider);
    }
  }

  private static int defaultDim(EmbeddingProviderDefinition definition) {
    return definition.dimension() <= 0 ? 64 : definition.dimension();
  }
}
