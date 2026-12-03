package com.sableos.web.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.core.security.AuthenticationResolver;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;

/** 注册认证过滤器。顺序在 {@code TraceFilter}（HIGHEST_PRECEDENCE + 10）之后一位。 */
@Configuration
@EnableConfigurationProperties(SecurityProperties.class)
public class SecurityWebConfiguration {

  @Bean
  public AuthenticationResolver authenticationResolver(SecurityProperties properties) {
    return new WebAuthenticationResolver(properties);
  }

  @Bean
  public FilterRegistrationBean<AuthenticationFilter> authenticationFilterRegistration(
      AuthenticationResolver authenticationResolver, ObjectMapper objectMapper) {
    FilterRegistrationBean<AuthenticationFilter> registration =
        new FilterRegistrationBean<>(
            new AuthenticationFilter(authenticationResolver, objectMapper));
    registration.setName("authenticationFilter");
    registration.addUrlPatterns("/*");
    registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 11);
    return registration;
  }
}
