package com.sableos.boot.delegation;

import com.sableos.core.agent.AgentService;
import com.sableos.core.delegation.DefaultDelegationServiceImpl;
import com.sableos.core.delegation.DelegationQuotaManager;
import com.sableos.core.delegation.DelegationService;
import com.sableos.core.delegation.DelegationSettings;
import com.sableos.core.delegation.WorkOrderStore;
import com.sableos.core.filechange.TaskWorkspaceService;
import com.sableos.core.interaction.InteractionService;
import com.sableos.core.profile.ProfileRegistry;
import com.sableos.core.run.RunAuditReader;
import com.sableos.core.run.RunCoordinator;
import com.sableos.core.security.AccessAuthorizer;
import com.sableos.core.security.SensitiveDataSanitizer;
import com.sableos.core.session.SessionManager;
import com.sableos.core.tool.ToolCatalog;
import java.time.Clock;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;

/**
 * 023：受控子 Agent 委派装配。
 *
 * <p>{@code ToolCatalog} 以 {@code @Lazy} 注入：{@code ToolRegistry} 装配时要注册 {@code
 * DelegationTools}（依赖本服务）， 两者构成构造期环——延迟代理即打破，运行期调用时目录早已就绪（与 021 {@code toolAuthorizationService}
 * 同范式）。
 */
@Configuration
@EnableConfigurationProperties(DelegationProperties.class)
public class DelegationConfiguration {

  @Bean
  public DelegationSettings delegationSettings(DelegationProperties properties) {
    return properties.toSettings();
  }

  @Bean
  public DelegationQuotaManager delegationQuotaManager(DelegationSettings settings) {
    return new DelegationQuotaManager(
        settings.maxConcurrentPerParent(), settings.maxConcurrentGlobal());
  }

  /**
   * {@code TaskWorkspaceService} 以 {@link ObjectProvider} 可选注入：本机未装配 025（轻量装配 / 单独跑 boot 切片）时仍能启动，
   * 此时写入门禁开启的写工单会在授权阶段被 {@code WRITE_REQUIRES_TASK_WORKSPACE} 拒绝——fail-closed，绝不无隔离地放行写工具。
   */
  @Bean
  public DelegationService delegationService(
      ProfileRegistry profileRegistry,
      SessionManager sessionManager,
      AgentService agentService,
      RunCoordinator runCoordinator,
      WorkOrderStore workOrderStore,
      @Lazy ToolCatalog toolCatalog,
      DelegationSettings settings,
      DelegationQuotaManager quotaManager,
      RunAuditReader auditReader,
      AccessAuthorizer authorizer,
      ObjectProvider<InteractionService> interactionServiceProvider,
      ObjectProvider<TaskWorkspaceService> taskWorkspaceServiceProvider,
      SensitiveDataSanitizer sanitizer,
      Clock clock) {
    return new DefaultDelegationServiceImpl(
        profileRegistry,
        sessionManager,
        agentService,
        runCoordinator,
        workOrderStore,
        toolCatalog,
        settings,
        quotaManager,
        auditReader,
        authorizer,
        interactionServiceProvider.getIfAvailable(),
        sanitizer,
        clock,
        taskWorkspaceServiceProvider.getIfAvailable());
  }
}
