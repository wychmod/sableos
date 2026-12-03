package com.sableos.core.provider;

/**
 * 所选模型不支持本次调用必需能力时，在首次发往上游前抛出的可诊断异常（020 TC-020-02）。
 *
 * <p>消息由系统构造、不含密钥或用户输入；Web 层映射为 HTTP 400（5 字段信封）。上游调用次数必须为 0。
 */
public class ModelCapabilityViolationException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  private final String providerName;
  private final String modelName;
  private final String requiredCapability;

  /**
   * @param providerName provider 名
   * @param modelName 模型名
   * @param requiredCapability 缺失的能力标识，如 {@code nativeToolCalling}
   * @param message 可读诊断文案
   */
  public ModelCapabilityViolationException(
      String providerName, String modelName, String requiredCapability, String message) {
    super(message);
    this.providerName = providerName;
    this.modelName = modelName;
    this.requiredCapability = requiredCapability;
  }

  public String providerName() {
    return providerName;
  }

  public String modelName() {
    return modelName;
  }

  public String requiredCapability() {
    return requiredCapability;
  }
}
