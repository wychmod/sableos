package com.sableos.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * 031：诊断读取结果禁止缓存。
 *
 * <p>报告包含一次性的配置与依赖观测，必须让每次读取都回到服务端；所有结果（含 400/401/403/404/409）都携带 {@code Cache-Control: no-store}，
 * 因此在 {@code preHandle} 即写入响应头，异常路径同样生效。
 */
public final class NoStoreCacheInterceptor implements HandlerInterceptor {

  /** 响应头名。 */
  public static final String CACHE_CONTROL = "Cache-Control";

  /** 禁止缓存的值。 */
  public static final String NO_STORE = "no-store";

  @Override
  public boolean preHandle(
      HttpServletRequest request, HttpServletResponse response, Object handler) {
    response.setHeader(CACHE_CONTROL, NO_STORE);
    return true;
  }
}
