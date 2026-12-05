package com.sableos.core.diagnostics;

/** Provider 配置生效状态（031）：描述显式实例映射中的登记情况，不做连通探测。 */
public enum ProviderConfigState {
  /** 显式映射中已有可用实例。 */
  EFFECTIVE,
  /** 配置清单中没有该 Provider 描述。 */
  UNCONFIGURED,
  /** 有描述但没有可用的实例（或描述无法安全读取）。 */
  INVALID
}
