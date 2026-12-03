package com.sableos.core.security;

/** 可信调用者的种类。匿名不是已验证身份。 */
public enum PrincipalType {
  USER,
  ADMIN,
  SERVICE,
  LOCAL_OPERATOR,
  ANONYMOUS
}
