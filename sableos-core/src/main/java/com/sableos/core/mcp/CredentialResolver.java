package com.sableos.core.mcp;

import java.util.Collection;
import java.util.Optional;

/**
 * 受控凭据解析器（028）：只接受 {@code env:<VAR>} 或 {@code config:<KEY>} 引用，严禁明文入库或回显。
 *
 * <p>解析出的活跃凭据集合须同步注册至 018 {@code SensitiveDataSanitizer}，保证全链路零泄露。
 */
public interface CredentialResolver {

  /** 校验引用格式是否符合受控前缀规范（拒绝裸密钥字面量）。 */
  boolean isValidReference(String credentialRef);

  /** 按需解析凭据明文，仅在出站 HTTP 请求自定义器内部瞬时使用。 */
  Optional<String> resolve(String credentialRef);

  /** 供状态快照与诊断查询配置态，不返回任何明文。 */
  CredentialStatus inspectStatus(String credentialRef);

  /** 当前可解析的活跃密钥字面量集合，供 {@code SensitiveDataSanitizer} 注册脱敏规则。 */
  Collection<String> activeSecretValues();
}
