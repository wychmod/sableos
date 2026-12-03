package com.sableos.core.security;

/**
 * 把部署方提供的凭证解析成可信主体。
 *
 * <p>没有凭证时返回匿名。凭证存在但校验失败时抛 {@link UnauthenticatedException}，不能当成匿名放行。
 */
public interface AuthenticationResolver {

  Principal resolve(CredentialSource source);

  /** 一次请求上能读到的凭证材料。 */
  interface CredentialSource {

    String header(String name);

    Object attribute(String name);
  }
}
