package com.sableos.web.security;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.core.security.AuthenticationResolver;
import com.sableos.core.security.UnauthenticatedException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/** 031：凭证无效时过滤器直出 401，MVC 拦截器补不了头，因此过滤层必须自己禁止缓存。 */
class AuthenticationFilterTest {

  @Test
  @DisplayName("无效凭证访问诊断端点 → 401 且 Cache-Control: no-store")
  void invalidCredentialReturnsNoStoreUnauthorized() throws Exception {
    AuthenticationResolver rejecting =
        source -> {
          throw new UnauthenticatedException("bad token");
        };
    AuthenticationFilter filter = new AuthenticationFilter(rejecting, new ObjectMapper());
    MockHttpServletRequest request =
        new MockHttpServletRequest("GET", "/api/v1/agents/daily-a/diagnostics");
    MockHttpServletResponse response = new MockHttpServletResponse();

    filter.doFilter(request, response, new MockFilterChain());

    assertThat(response.getStatus()).isEqualTo(401);
    assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
    assertThat(response.getContentAsString()).contains("\"code\":401");
  }
}
