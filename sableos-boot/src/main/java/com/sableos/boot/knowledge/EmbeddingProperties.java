package com.sableos.boot.knowledge;

import com.sableos.knowledge.EmbeddingProviderDefinition;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 显式 embedding 映射（{@code sableos.embedding.*}）：provider 名是唯一入口，禁止 classpath 类型扫描。
 *
 * <p>{@code providers} 的键即运行期名称；每项只声明受支持的类型（openai / dashscope / mock）。未启用时注册表为空，检索自动降级为关键词路。
 */
@ConfigurationProperties(prefix = "sableos.embedding")
public record EmbeddingProperties(
    @DefaultValue("false") boolean enabled,
    @DefaultValue("") String defaultProvider,
    @DefaultValue Map<String, Provider> providers) {

  public EmbeddingProperties {
    defaultProvider = defaultProvider == null ? "" : defaultProvider.trim();
    providers = providers == null ? Map.of() : Map.copyOf(providers);
  }

  /** 转成 knowledge 模块的不可变定义；键名与条目内 name 冲突时以键为准。 */
  public List<EmbeddingProviderDefinition> toDefinitions() {
    List<EmbeddingProviderDefinition> result = new ArrayList<>(providers.size());
    for (Map.Entry<String, Provider> entry : new LinkedHashMap<>(providers).entrySet()) {
      Provider provider = entry.getValue();
      result.add(
          new EmbeddingProviderDefinition(
              entry.getKey(),
              provider.type(),
              provider.baseUrl(),
              provider.apiKey(),
              provider.model(),
              provider.dimension(),
              provider.timeout()));
    }
    return List.copyOf(result);
  }

  /** 单个 provider 条目；密码字段只进内存，不在日志或异常中输出。 */
  public record Provider(
      @DefaultValue("openai") String type,
      @DefaultValue("") String baseUrl,
      @DefaultValue("") String apiKey,
      @DefaultValue("") String model,
      @DefaultValue("0") int dimension,
      @DefaultValue("10s") Duration timeout) {

    public Provider {
      type = type == null || type.isBlank() ? "openai" : type.trim();
      baseUrl = baseUrl == null ? "" : baseUrl.trim();
      apiKey = apiKey == null ? "" : apiKey.trim();
      model = model == null ? "" : model.trim();
      dimension = Math.max(0, dimension);
      timeout =
          timeout == null || timeout.isZero() || timeout.isNegative()
              ? Duration.ofSeconds(10)
              : timeout;
    }
  }
}
