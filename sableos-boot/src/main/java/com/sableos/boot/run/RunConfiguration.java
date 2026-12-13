package com.sableos.boot.run;

import com.sableos.core.hook.LifecycleHookEngine;
import com.sableos.core.run.RunAuditReader;
import com.sableos.core.run.RunCoordinator;
import com.sableos.core.run.RunEventBus;
import com.sableos.core.run.RunStore;
import com.sableos.core.security.AccessAuthorizer;
import com.sableos.core.security.DefaultAccessAuthorizer;
import com.sableos.core.security.SensitiveDataSanitizer;
import com.sableos.provider.ProvidersProperties;
import com.sableos.storage.JpaRunAuditReader;
import com.sableos.storage.JpaRunStore;
import com.sableos.storage.LlmCallRepository;
import com.sableos.storage.RunRepository;
import com.sableos.storage.ToolInvocationRepository;
import com.sableos.web.security.SecurityProperties;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 运行编排和授权的装配。 */
@Configuration
@EnableConfigurationProperties(RunProperties.class)
public class RunConfiguration {

  @Bean
  @ConditionalOnMissingBean(Clock.class)
  public Clock runClock() {
    return Clock.systemUTC();
  }

  @Bean
  public RunEventBus runEventBus(RunProperties properties) {
    return new RunEventBus(properties.subscriberQueueCapacity());
  }

  /**
   * 运行存储。
   *
   * <p>057：传入快照存储，启动对账时才能分辨「有最新快照、可尝试恢复」与「确实丢在现场」——前者保留快照并在 {@code error_message} 标 {@code
   * RECOVERABLE=UNKNOWN}，后者维持既有口径。用 {@code ObjectProvider} 可选注入：存储模块自身的 Spring 切片上下文没有这个 Bean，此时退化为
   * 018 的原始行为。
   */
  @Bean
  public RunStore runStore(
      RunRepository repository,
      org.springframework.beans.factory.ObjectProvider<
              com.sableos.core.checkpoint.RunCheckpointStore>
          checkpointStore) {
    return new JpaRunStore(repository, checkpointStore.getIfAvailable());
  }

  @Bean
  public SensitiveDataSanitizer sensitiveDataSanitizer(
      ProvidersProperties providers,
      SecurityProperties security,
      com.sableos.core.mcp.CredentialResolver credentialResolver) {
    List<String> secrets = new ArrayList<>();
    if (providers != null && providers.providers() != null) {
      for (ProvidersProperties.Provider provider : providers.providers()) {
        secrets.add(provider.apiKey());
      }
    }
    if (security != null) {
      for (SecurityProperties.Token token : security.tokens()) {
        secrets.add(token.token());
      }
      secrets.add(security.gateway().sharedSecret());
    }
    // 028：MCP 凭据解析出的活跃密钥也必须进脱敏集合，否则失败摘要与工具输出会带出明文。
    if (credentialResolver != null) {
      secrets.addAll(credentialResolver.activeSecretValues());
    }
    return new SensitiveDataSanitizer(secrets);
  }

  @Bean
  public AccessAuthorizer accessAuthorizer(SecurityProperties security) {
    return new DefaultAccessAuthorizer(!security.enforced());
  }

  @Bean
  public RunAuditReader runAuditReader(
      LlmCallRepository llmCalls,
      ToolInvocationRepository toolInvocations,
      SensitiveDataSanitizer sanitizer) {
    return new JpaRunAuditReader(llmCalls, toolInvocations, sanitizer);
  }

  @Bean
  public RunCoordinator runCoordinator(
      RunStore runStore,
      RunEventBus runEventBus,
      Clock runClock,
      RunProperties properties,
      SensitiveDataSanitizer sanitizer,
      LifecycleHookEngine lifecycleHookEngine) {
    return new RunCoordinator(
        runStore,
        runEventBus,
        runClock,
        properties.defaultTimeout(),
        sanitizer,
        true,
        lifecycleHookEngine);
  }

  @Bean
  public RunStartupReconciler runStartupReconciler(RunStore runStore, Clock runClock) {
    return new RunStartupReconciler(runStore, runClock);
  }
}
