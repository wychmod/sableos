package com.sableos.boot.hook;

import com.sableos.core.hook.AuditLogHookHandler;
import com.sableos.core.hook.DefaultLifecycleHookEngine;
import com.sableos.core.hook.HookContextProjector;
import com.sableos.core.hook.HookEngineProperties;
import com.sableos.core.hook.HookExecutionAuditor;
import com.sableos.core.hook.HookNotifyDispatcher;
import com.sableos.core.hook.HookRuleStore;
import com.sableos.core.hook.LifecycleHookEngine;
import com.sableos.core.hook.NotifyChannelHookHandler;
import com.sableos.core.hook.RuleValidateHookHandler;
import com.sableos.core.notify.NotifyChannelStore;
import com.sableos.core.security.SensitiveDataSanitizer;
import com.sableos.tool.notify.SandboxCheckedHookNotifyDispatcher;
import com.sableos.tool.notify.WebhookNotifyAdapter;
import com.sableos.tool.sandbox.Sandbox;
import java.time.Clock;
import java.util.List;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

/**
 * 029 生命周期 Hook 装配：引擎、外发适配、投影器与三个内置动作处理器。
 *
 * <p><b>红线</b>：本配置不注册任何 {@code TaskDecorator}、不加 {@code @EnableAsync}。后置 Hook 的虚拟线程执行器由 {@link
 * DefaultLifecycleHookEngine} 内部持有，跨线程上下文通过 {@code RuntimeContextSnapshot} 显式传播（AGENTS.md §5.2 / 契约
 * hooks-core.md §5）。规则快照在引擎构造时加载，加载失败只 WARN，不阻断启动。
 */
@Configuration
@EnableConfigurationProperties(HookBootProperties.class)
public class HookConfiguration {

  /** 绑定后的不可变引擎配置快照，同时供管理 API 计算超时默认值。 */
  @Bean
  public HookEngineProperties hookEngineProperties(HookBootProperties properties) {
    return properties.toEngineProperties();
  }

  /**
   * 外发通知依赖倒置实现：先现查渠道注册表，再 {@code Sandbox.enforce(HTTP_REQUEST, url)}，最后才发送。
   *
   * <p>与 {@code NotifyTools} 复用同一 {@link RestClient}（已禁用自动重定向），不复用其 Bean 实例是为了让 Hook
   * 外发链路显式经过沙箱适配器，而不是绕过它直接调用适配器。
   */
  @Bean
  public HookNotifyDispatcher hookNotifyDispatcher(
      NotifyChannelStore notifyChannelStore, Sandbox sandbox, RestClient restClient) {
    return new SandboxCheckedHookNotifyDispatcher(
        notifyChannelStore, new WebhookNotifyAdapter(restClient), sandbox);
  }

  /** 白名单投影 + 脱敏 + CRLF 净化的唯一入口，供引擎与管理侧共用同一口径。 */
  @Bean
  public HookContextProjector hookContextProjector(
      SensitiveDataSanitizer sensitiveDataSanitizer, HookEngineProperties properties) {
    return new HookContextProjector(sensitiveDataSanitizer, properties);
  }

  @Bean
  public RuleValidateHookHandler ruleValidateHookHandler(HookEngineProperties properties) {
    return new RuleValidateHookHandler(properties);
  }

  @Bean
  public AuditLogHookHandler auditLogHookHandler(SensitiveDataSanitizer sensitiveDataSanitizer) {
    return new AuditLogHookHandler(sensitiveDataSanitizer);
  }

  @Bean
  public NotifyChannelHookHandler notifyChannelHookHandler(
      HookNotifyDispatcher hookNotifyDispatcher,
      HookEngineProperties properties,
      SensitiveDataSanitizer sensitiveDataSanitizer) {
    return new NotifyChannelHookHandler(hookNotifyDispatcher, properties, sensitiveDataSanitizer);
  }

  /**
   * 生命周期 Hook 引擎。构造时即加载规则快照；存储异常在引擎内部捕获并只 WARN，启动不因规则库问题中断。
   *
   * <p>{@code destroyMethod="close"} 关闭内部虚拟线程执行器。传入的三个处理器与上方 {@code @Bean} 是同一实例，
   * 既保证内置动作只有一套实现，也让测试装配可显式覆盖。
   */
  @Bean(destroyMethod = "close")
  public LifecycleHookEngine lifecycleHookEngine(
      HookRuleStore hookRuleStore,
      HookExecutionAuditor hookExecutionAuditor,
      HookNotifyDispatcher hookNotifyDispatcher,
      HookEngineProperties properties,
      SensitiveDataSanitizer sensitiveDataSanitizer,
      RuleValidateHookHandler ruleValidateHookHandler,
      AuditLogHookHandler auditLogHookHandler,
      NotifyChannelHookHandler notifyChannelHookHandler,
      Clock clock) {
    return new DefaultLifecycleHookEngine(
        hookRuleStore,
        hookExecutionAuditor,
        hookNotifyDispatcher,
        properties,
        sensitiveDataSanitizer,
        List.of(ruleValidateHookHandler, auditLogHookHandler, notifyChannelHookHandler),
        clock);
  }
}
