package com.sableos.core.provider;

import java.util.Optional;

/**
 * 模型能力注册表（core 接口；实现位于 provider 模块）。
 *
 * <p>解析优先级固定为「显式配置 &gt; 内置已知模型基线 &gt; 保守兜底」，{@link #resolve} 恒返回非 null。
 */
public interface ModelCapabilityRegistry {

  /**
   * 解析模型能力。
   *
   * @param providerName {@code sableos.providers[].name}
   * @param modelName {@code Profile.ProviderRef.model()}
   * @return 非空能力描述
   */
  ModelCapability resolve(String providerName, String modelName);

  /** 仅返回显式配置声明的能力；未配置时为空。 */
  Optional<ModelCapability> findConfigured(String providerName, String modelName);
}
