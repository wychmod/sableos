package com.sableos.boot.preflight;

import com.sableos.core.agent.AgentService;
import com.sableos.core.context.ContextLoader;
import com.sableos.core.hook.HookExecutionAuditor;
import com.sableos.core.notify.NotifyChannelStore;
import com.sableos.core.preflight.DefaultPreflightPolicy;
import com.sableos.core.preflight.PreflightAcceptancePort;
import com.sableos.core.preflight.PreflightPolicy;
import com.sableos.core.preflight.PreflightReportAssembler;
import com.sableos.core.preflight.PreflightService;
import com.sableos.core.preflight.PreflightServiceImpl;
import com.sableos.core.preflight.PreflightStore;
import com.sableos.core.preflight.PreflightTestDelivery;
import com.sableos.core.profile.ProfileRegistry;
import com.sableos.core.run.RunAuditReader;
import com.sableos.core.run.RunCoordinator;
import com.sableos.core.security.AccessAuthorizer;
import com.sableos.core.security.SensitiveDataSanitizer;
import com.sableos.core.session.SessionManager;
import com.sableos.storage.preflight.JpaPreflightStore;
import com.sableos.storage.preflight.PreflightRunRepository;
import com.sableos.tool.notify.WebhookNotifyAdapter;
import com.sableos.tool.preflight.ControlledTestDelivery;
import com.sableos.tool.sandbox.Sandbox;
import java.time.Clock;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

/**
 * 030 试跑装配：策略、存储、受控投递、报告与受理服务。
 *
 * <p><b>红线</b>：本配置不注册 {@code TaskDecorator}、不加 {@code @EnableAsync}。试跑执行线程由 {@link
 * PreflightServiceImpl} 以虚拟线程直接启动，跨线程上下文走 {@code RuntimeContextSnapshot} 显式安装（AGENTS.md §5.2）。
 *
 * <p>测试投递复用与 {@code NotifyTools} 同一个禁用自动重定向的 {@link RestClient}，但显式经过 {@link Sandbox} 与隔离
 * 目标映射——生产地址不可达，模型参数也无法指定目标。
 */
@Configuration
@EnableConfigurationProperties(PreflightBootProperties.class)
public class PreflightConfiguration {

  /** 试跑策略：只读白名单 + 受控 GET 来源 + 隔离测试目标。 */
  @Bean
  public PreflightPolicy preflightPolicy(PreflightBootProperties properties) {
    return new DefaultPreflightPolicy(properties.toConfig());
  }

  /**
   * 试跑工具闸口：位于 021 授权 / 022 审批 / 029 PRE_TOOL 之后、真实执行之前。
   *
   * <p>没有试跑上下文时 {@code evaluate} 直接返回空，普通运行的工具语义完全不变。
   */
  @Bean
  public com.sableos.core.preflight.PreflightToolGate preflightToolGate(
      PreflightPolicy preflightPolicy,
      PreflightStore preflightStore,
      PreflightTestDelivery preflightTestDelivery,
      SensitiveDataSanitizer sensitiveDataSanitizer,
      Clock clock) {
    return new com.sableos.core.preflight.PreflightToolGate(
        preflightPolicy, preflightStore, preflightTestDelivery, sensitiveDataSanitizer, clock);
  }

  /** 受权会话的受理事务端口：018 接受行与 V18 扩展行同事务落库。 */
  @Bean
  public PreflightAcceptancePort preflightAcceptancePort(
      RunCoordinator runCoordinator,
      JpaPreflightStore jpaPreflightStore,
      org.springframework.transaction.PlatformTransactionManager transactionManager) {
    return new com.sableos.storage.preflight.JpaPreflightAcceptancePort(
        runCoordinator, jpaPreflightStore, transactionManager);
  }

  /** 启动对账：上个进程遗留的在途测试投递收敛为 {@code UNKNOWN}，绝不重发。 */
  @Bean
  public org.springframework.boot.ApplicationRunner preflightDeliveryReconciler(
      PreflightStore preflightStore) {
    return args -> preflightStore.reconcileUnfinishedDeliveries();
  }

  /** 受控测试投递：生产渠道解析语义 + 部署映射 + 沙箱，真实地址不出现在报告。 */
  @Bean
  public PreflightTestDelivery preflightTestDelivery(
      NotifyChannelStore notifyChannelStore,
      Sandbox sandbox,
      RestClient restClient,
      PreflightBootProperties properties) {
    return new ControlledTestDelivery(
        notifyChannelStore, new WebhookNotifyAdapter(restClient), sandbox, properties::toConfig);
  }

  /** 报告组装：按 runId 读取 018 审计与 029 Hook 审计。 */
  @Bean
  public PreflightReportAssembler preflightReportAssembler(
      RunCoordinator runCoordinator,
      PreflightStore preflightStore,
      RunAuditReader runAuditReader,
      HookExecutionAuditor hookExecutionAuditor,
      SensitiveDataSanitizer sensitiveDataSanitizer,
      SessionManager sessionManager,
      Clock clock) {
    return new PreflightReportAssembler(
        runCoordinator,
        preflightStore,
        runAuditReader,
        hookExecutionAuditor,
        sensitiveDataSanitizer,
        clock,
        (runId, sessionId) -> lastAssistantOutput(sessionManager, sessionId));
  }

  /** 试跑受理与报告查询。 */
  @Bean
  public PreflightService preflightService(
      AccessAuthorizer accessAuthorizer,
      ProfileRegistry profileRegistry,
      ContextLoader contextLoader,
      SessionManager sessionManager,
      RunCoordinator runCoordinator,
      PreflightStore preflightStore,
      PreflightAcceptancePort preflightAcceptancePort,
      AgentService agentService,
      PreflightPolicy preflightPolicy,
      PreflightReportAssembler preflightReportAssembler,
      SensitiveDataSanitizer sensitiveDataSanitizer,
      Clock clock) {
    return new PreflightServiceImpl(
        accessAuthorizer,
        profileRegistry,
        contextLoader,
        sessionManager,
        runCoordinator,
        preflightStore,
        preflightAcceptancePort,
        agentService,
        preflightPolicy,
        preflightReportAssembler,
        sensitiveDataSanitizer,
        clock);
  }

  private static String lastAssistantOutput(SessionManager sessionManager, String sessionId) {
    if (sessionManager == null || sessionId == null || sessionId.isBlank()) {
      return null;
    }
    try {
      return sessionManager
          .get(sessionId)
          .map(PreflightConfiguration::lastAssistantContent)
          .orElse(null);
    } catch (RuntimeException unreadable) {
      return null;
    }
  }

  private static String lastAssistantContent(com.sableos.core.session.Session session) {
    var messages = session.messages();
    for (int index = messages.size() - 1; index >= 0; index--) {
      var message = messages.get(index);
      if (message.role() == com.sableos.core.session.MessageRole.ASSISTANT
          && message.content() != null
          && !message.content().isBlank()) {
        return message.content();
      }
    }
    return null;
  }

  /** JPA 存储 Bean 在此声明：storage 只提供实现类，装配由装配根决定（与既有先例一致）。 */
  @Bean
  public JpaPreflightStore jpaPreflightStore(
      PreflightRunRepository repository,
      org.springframework.transaction.PlatformTransactionManager transactionManager) {
    return new JpaPreflightStore(repository, transactionManager);
  }

  /** 契约类型入口：与 {@link #jpaPreflightStore} 是同一实例。 */
  @Bean
  public PreflightStore preflightStore(JpaPreflightStore store) {
    return store;
  }
}
