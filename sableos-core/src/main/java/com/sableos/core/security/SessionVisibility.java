package com.sableos.core.security;

/** 会话可见性。受保护会话必须带服务端写入的属主。 */
public enum SessionVisibility {
  PROTECTED,
  UNPROTECTED;

  private static final String PROTECTED_VALUE = "protected";
  private static final String UNPROTECTED_VALUE = "unprotected";

  /** 落库取值：{@code protected} 或 {@code unprotected}。 */
  public String dbValue() {
    return this == PROTECTED ? PROTECTED_VALUE : UNPROTECTED_VALUE;
  }

  /** 从库里的取值还原；空或未知值按未受保护处理，兼容 V8 之前的行。 */
  public static SessionVisibility fromDb(String value) {
    if (value != null && PROTECTED_VALUE.equals(value.trim())) {
      return PROTECTED;
    }
    return UNPROTECTED;
  }
}
