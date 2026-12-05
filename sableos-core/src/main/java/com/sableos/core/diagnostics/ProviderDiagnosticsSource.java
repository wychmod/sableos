package com.sableos.core.diagnostics;

import java.util.Optional;

/**
 * Provider 只读视图源（031）。
 *
 * <p>实现由 boot 从 Provider 的显式实例映射装配；查询只读元信息，不构造模型、不发起网络请求。
 */
public interface ProviderDiagnosticsSource {

  /**
   * 按 Provider 名读取安全元信息。
   *
   * @param providerName {@code Profile.ProviderRef.name()}
   * @return 没有该 Provider 描述时为空；有描述时给出协议、登记与凭据配置态
   */
  Optional<ProviderMetadata> findConfigured(String providerName);
}
