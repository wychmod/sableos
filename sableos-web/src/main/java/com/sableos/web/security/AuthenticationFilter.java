package com.sableos.web.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.core.security.AuthenticationResolver;
import com.sableos.core.security.Principal;
import com.sableos.core.security.PrincipalContext;
import com.sableos.core.security.UnauthenticatedException;
import com.sableos.web.common.ApiResponse;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.web.filter.OncePerRequestFilter;

/** 紧跟链路过滤器，把可信主体放进当前线程。无效凭证访问 API 时直接返回 401。 */
@SuppressFBWarnings(value = "EI_EXPOSE_REP2", justification = "ObjectMapper 是容器里的共享协作者，过滤器不向外返回它。")
public class AuthenticationFilter extends OncePerRequestFilter {

  private final AuthenticationResolver resolver;
  private final ObjectMapper objectMapper;

  public AuthenticationFilter(AuthenticationResolver resolver, ObjectMapper objectMapper) {
    this.resolver = resolver;
    this.objectMapper = objectMapper;
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
      throws ServletException, IOException {
    Principal principal;
    try {
      principal = resolver.resolve(new HeaderSource(request));
    } catch (UnauthenticatedException ex) {
      if (isApi(request)) {
        writeUnauthorized(response);
        return;
      }
      principal = Principal.ANONYMOUS;
    }
    try (PrincipalContext.Scope ignored = PrincipalContext.open(principal)) {
      filterChain.doFilter(request, response);
    }
  }

  private static boolean isApi(HttpServletRequest request) {
    String path = request.getRequestURI();
    return path != null && (path.equals("/api") || path.startsWith("/api/"));
  }

  private void writeUnauthorized(HttpServletResponse response) throws IOException {
    response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
    // 凭证无效时请求不会进入 DispatcherServlet，MVC 拦截器补不了头；401 本身也不应被缓存。
    response.setHeader("Cache-Control", "no-store");
    response.setContentType("application/json");
    objectMapper.writeValue(
        response.getOutputStream(), ApiResponse.error(401, "Authentication required"));
  }

  private record HeaderSource(HttpServletRequest request)
      implements AuthenticationResolver.CredentialSource {

    @Override
    public String header(String name) {
      return request.getHeader(name);
    }

    @Override
    public Object attribute(String name) {
      return request.getAttribute(name);
    }
  }
}
