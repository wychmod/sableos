package com.sableos.knowledge;

import java.time.Duration;
import java.util.Locale;

/** 显式 embedding provider 定义；{@code toString} 永不输出 apiKey。 */
public record EmbeddingProviderDefinition(
    String name,
    String type,
    String baseUrl,
    String apiKey,
    String model,
    int dimension,
    Duration timeout) {

  public EmbeddingProviderDefinition {
    name = normalize(name, "name");
    type = normalize(type == null || type.isBlank() ? "openai" : type, "type");
    baseUrl = trimToNull(baseUrl);
    apiKey = trimToNull(apiKey);
    model = normalize(model, "model");
    dimension = Math.max(0, dimension);
    timeout =
        timeout == null || timeout.isZero() || timeout.isNegative()
            ? Duration.ofSeconds(10)
            : timeout;
  }

  public String providerType() {
    return type.toLowerCase(Locale.ROOT);
  }

  @Override
  public String toString() {
    return "EmbeddingProviderDefinition[name="
        + name
        + ",type="
        + type
        + ",baseUrl="
        + baseUrl
        + ",model="
        + model
        + ",dimension="
        + dimension
        + ",apiKey="
        + (apiKey == null || apiKey.isBlank() ? "<empty>" : "<redacted>")
        + "]";
  }

  private static String normalize(String value, String field) {
    if (value == null || value.isBlank()) {
      throw new IllegalArgumentException("embedding provider " + field + " 不能为空");
    }
    return value.trim();
  }

  private static String trimToNull(String value) {
    return value == null || value.isBlank() ? null : value.trim();
  }
}
