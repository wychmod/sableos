package com.sableos.boot.task;

import com.sableos.core.delegation.WorkOrder;
import com.sableos.core.delegation.WorkOrderStore;
import com.sableos.core.run.RunStore;
import com.sableos.core.security.AccessAuthorizer;
import com.sableos.core.security.Principal;
import com.sableos.core.task.DefaultTaskScopeAuthorizer;
import com.sableos.core.task.DefaultTeamTaskServiceImpl;
import com.sableos.core.task.TaskScopeAuthorizer;
import com.sableos.core.task.TaskScopeMembershipResolver;
import com.sableos.core.task.TaskScopeRole;
import com.sableos.core.task.TaskScopeType;
import com.sableos.core.task.TeamTaskService;
import com.sableos.core.task.TeamTaskStore;
import java.time.Clock;
import java.util.Optional;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 共享团队任务装配（024）。
 *
 * <p>{@code SessionTodoStore} / {@code TeamTaskStore} 由 {@code SableOsRuntime}（{@code
 * sableos-cli}）显式声明，这里不重复定义； 编排服务、范围授权器与成员解析器在本模块装配。{@code WorkOrderStore} / {@code RunStore} 用
 * {@link ObjectProvider} 可选注入（缺省时对账视图不填工单与子运行摘要）。
 */
@Configuration
@EnableConfigurationProperties(TaskScopeProperties.class)
public class TaskConfiguration {

  /** 范围成员角色解析：配置显式登记优先，其次 023 工单归属继承。 */
  @Bean
  public TaskScopeMembershipResolver taskScopeMembershipResolver(
      TaskScopeProperties properties, ObjectProvider<WorkOrderStore> workOrderStoreProvider) {
    WorkOrderStore workOrderStore = workOrderStoreProvider.getIfAvailable();
    return new ConfiguredTaskScopeMembershipResolver(properties, workOrderStore);
  }

  /** 范围级对象授权：复用 018 可信身份 + 角色矩阵。 */
  @Bean
  public TaskScopeAuthorizer taskScopeAuthorizer(
      AccessAuthorizer accessAuthorizer, TaskScopeMembershipResolver membershipResolver) {
    return new DefaultTaskScopeAuthorizer(accessAuthorizer, membershipResolver);
  }

  /** 共享任务编排服务。 */
  @Bean
  public TeamTaskService teamTaskService(
      TeamTaskStore teamTaskStore,
      TaskScopeAuthorizer taskScopeAuthorizer,
      ObjectProvider<WorkOrderStore> workOrderStoreProvider,
      ObjectProvider<RunStore> runStoreProvider,
      ObjectProvider<Clock> clockProvider) {
    Clock clock = clockProvider.getIfAvailable(Clock::systemUTC);
    return new DefaultTeamTaskServiceImpl(
        teamTaskStore,
        taskScopeAuthorizer,
        workOrderStoreProvider.getIfAvailable(),
        runStoreProvider.getIfAvailable(),
        clock);
  }

  /** 配置 + 工单归属的成员解析实现。 */
  static final class ConfiguredTaskScopeMembershipResolver implements TaskScopeMembershipResolver {

    private final TaskScopeProperties properties;
    private final WorkOrderStore workOrderStore;

    ConfiguredTaskScopeMembershipResolver(
        TaskScopeProperties properties, WorkOrderStore workOrderStore) {
      this.properties = properties;
      this.workOrderStore = workOrderStore;
    }

    @Override
    public Optional<TaskScopeRole> resolveRole(
        Principal principal, String scopeId, TaskScopeType scopeType) {
      if (principal == null || principal.id() == null) {
        return Optional.empty();
      }
      TaskScopeProperties.ScopeMembers configured = properties.getScopes().get(scopeId);
      if (configured != null) {
        TaskScopeRole role = configured.roleOf(principal.id());
        if (role != null) {
          return Optional.of(role);
        }
      }
      if (scopeType == TaskScopeType.WORK_ORDER && workOrderStore != null) {
        return workOrderStore
            .findById(scopeId)
            .filter(order -> ownsWorkOrder(principal, order))
            .map(order -> TaskScopeRole.LEAD);
      }
      return Optional.empty();
    }

    private static boolean ownsWorkOrder(Principal principal, WorkOrder order) {
      return principal.id().equals(order.ownerPrincipalId());
    }
  }
}
