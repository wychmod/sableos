package com.sableos.boot.provider;

import com.sableos.core.diagnostics.ProviderDiagnosticsSource;
import com.sableos.core.diagnostics.ProviderMetadata;
import com.sableos.core.mcp.CredentialStatus;
import com.sableos.provider.ProvidersProperties;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * 031：从 {@code sableos.providers} 显式清单派生的只读 Provider 视图源。
 *
 * <p>不构造模型、不发起网络请求，只投影协议类型、登记与凭据配置态。凭据只输出状态枚举，绝不携带密钥或端点。
 */
final class ProvidersDiagnosticsSource implements ProviderDiagnosticsSource {

  private static final String TYPE_MOCK = "mock";

  private final Map<String, ProviderMetadata> metadata;

  ProvidersDiagnosticsSource(ProvidersProperties properties) {
    Map<String, ProviderMetadata> projected = new LinkedHashMap<>();
    for (ProvidersProperties.Provider provider : properties.providers()) {
      if (provider.name() == null || provider.name().isBlank()) {
        continue;
      }
      projected.put(
          provider.name(),
          new ProviderMetadata(provider.effectiveType(), true, credentialStatus(provider)));
    }
    this.metadata = Map.copyOf(projected);
  }

  @Override
  public Optional<ProviderMetadata> findConfigured(String providerName) {
    if (providerName == null) {
      return Optional.empty();
    }
    return Optional.ofNullable(metadata.get(providerName));
  }

  private static CredentialStatus credentialStatus(ProvidersProperties.Provider provider) {
    if (TYPE_MOCK.equals(provider.effectiveType())) {
      return CredentialStatus.NOT_REQUIRED;
    }
    String apiKey = provider.apiKey();
    return (apiKey == null || apiKey.isBlank())
        ? CredentialStatus.MISSING
        : CredentialStatus.CONFIGURED;
  }
}
