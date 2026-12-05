package com.sableos.core.mcp;

/** 凭据配置态（028）：只反映「是否配好」，绝不携带明文。 */
public enum CredentialStatus {
  /** 该服务不需要凭据。 */
  NOT_REQUIRED,
  /** 已配置引用且可解析。 */
  CONFIGURED,
  /** 配置了引用但当前解析不到。 */
  MISSING
}
