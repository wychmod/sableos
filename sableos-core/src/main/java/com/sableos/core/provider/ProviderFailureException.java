package com.sableos.core.provider;

import com.sableos.core.recovery.ClassifiedProviderFailure;

/**
 * 模型提供方调用失败（26 节）：网络不可达、鉴权失败、远端 5xx 等统一归入此类型，由 Web 层映射为 503。
 *
 * <p>放在 core 而不是 web：provider 实现模块不能反向依赖 web；core 是双方都能看到的唯一层。原始异常保留在 {@code cause}
 * 中供日志排查，对外响应只使用通用话术，不得回显 {@code message} 里的连接串/密钥等内部细节。
 *
 * <p>032：可选携带确定性分类结果，供步骤级恢复策略在不重复解析异常的情况下做决策。
 */
public class ProviderFailureException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  private final ClassifiedProviderFailure classifiedFailure;

  public ProviderFailureException(String message, Throwable cause) {
    this(message, cause, null);
  }

  public ProviderFailureException(
      String message, Throwable cause, ClassifiedProviderFailure classifiedFailure) {
    super(message, cause);
    this.classifiedFailure = classifiedFailure;
  }

  /** 确定性分类结果；未分类时为 null。 */
  public ClassifiedProviderFailure classifiedFailure() {
    return classifiedFailure;
  }
}
