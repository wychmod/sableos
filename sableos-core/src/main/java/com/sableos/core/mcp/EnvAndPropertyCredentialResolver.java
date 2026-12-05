package com.sableos.core.mcp;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Function;

/**
 * 默认凭据解析器（028）：{@code env:<VAR>} 读环境变量，{@code config:<KEY>} 读由部署者提供的配置映射。
 *
 * <p>拒绝一切未带前缀的裸密钥字面量；{@code config:} 的键在配置映射中按原样与小写双重查找，兼容 Spring 属性名风格。
 */
public final class EnvAndPropertyCredentialResolver implements CredentialResolver {

  private static final String ENV_PREFIX = "env:";
  private static final String CONFIG_PREFIX = "config:";
  private static final char UNDERSCORE = '_';

  private final Function<String, String> envLookup;
  private final java.util.Map<String, String> configValues;

  /** 生产装配：读真实环境变量 + {@code sableos.mcp.credentials.*}。 */
  public EnvAndPropertyCredentialResolver(java.util.Map<String, String> configValues) {
    this(System::getenv, configValues);
  }

  /** 测试装配：可注入环境变量查找函数。 */
  public EnvAndPropertyCredentialResolver(
      Function<String, String> envLookup, java.util.Map<String, String> configValues) {
    this.envLookup = envLookup;
    this.configValues =
        configValues == null ? java.util.Map.of() : java.util.Map.copyOf(configValues);
  }

  /** 前缀：部署者以 {@code sableos.mcp.credentials.<KEY>=<value>} 提供 {@code config:<KEY>}。 */
  public static final String CONFIG_PROPERTY_PREFIX = "sableos.mcp.credentials.";

  @Override
  public boolean isValidReference(String credentialRef) {
    if (credentialRef == null || credentialRef.isBlank()) {
      return false;
    }
    String ref = credentialRef.trim();
    if (ref.startsWith(ENV_PREFIX)) {
      return isValidEnvName(ref.substring(ENV_PREFIX.length()));
    }
    if (ref.startsWith(CONFIG_PREFIX)) {
      return isValidConfigKey(ref.substring(CONFIG_PREFIX.length()));
    }
    return false;
  }

  @Override
  public Optional<String> resolve(String credentialRef) {
    if (!isValidReference(credentialRef)) {
      return Optional.empty();
    }
    String ref = credentialRef.trim();
    String value;
    if (ref.startsWith(ENV_PREFIX)) {
      value = envLookup.apply(ref.substring(ENV_PREFIX.length()));
    } else {
      String key = ref.substring(CONFIG_PREFIX.length());
      value = configValues.get(key);
      if (value == null) {
        value = configValues.get(key.toLowerCase(Locale.ROOT));
      }
    }
    return (value == null || value.isBlank()) ? Optional.empty() : Optional.of(value);
  }

  @Override
  public CredentialStatus inspectStatus(String credentialRef) {
    if (credentialRef == null || credentialRef.isBlank()) {
      return CredentialStatus.NOT_REQUIRED;
    }
    return resolve(credentialRef).isPresent()
        ? CredentialStatus.CONFIGURED
        : CredentialStatus.MISSING;
  }

  @Override
  public Collection<String> activeSecretValues() {
    List<String> values = new ArrayList<>();
    for (String value : configValues.values()) {
      if (value != null && !value.isBlank()) {
        values.add(value);
      }
    }
    return List.copyOf(values);
  }

  private static boolean isValidEnvName(String name) {
    if (name == null || name.isEmpty()) {
      return false;
    }
    char first = name.charAt(0);
    if (!(Character.isLetter(first) || first == UNDERSCORE)) {
      return false;
    }
    for (int i = 1; i < name.length(); i++) {
      char c = name.charAt(i);
      if (!(Character.isLetterOrDigit(c) || c == UNDERSCORE)) {
        return false;
      }
    }
    return true;
  }

  private static boolean isValidConfigKey(String key) {
    if (key == null || key.isEmpty()) {
      return false;
    }
    for (int i = 0; i < key.length(); i++) {
      char c = key.charAt(i);
      if (!(Character.isLetterOrDigit(c) || c == '_' || c == '.' || c == '-')) {
        return false;
      }
    }
    return true;
  }
}
