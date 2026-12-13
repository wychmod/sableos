package com.sableos.cli;

import com.sableos.channel.cli.CliChannel;
import com.sableos.channel.cli.CliChannelDependencies;
import com.sableos.cli.runtime.SandboxWhitelistBootstrap;
import com.sableos.core.agent.AgentService;
import com.sableos.core.filechange.FileChangeStore;
import com.sableos.core.filechange.TaskWorkspaceStore;
import com.sableos.core.filechange.UncoveredChangeDetector;
import com.sableos.core.hook.HookExecutionAuditor;
import com.sableos.core.hook.HookRuleStore;
import com.sableos.core.mcp.McpServerConfigStore;
import com.sableos.core.notify.NotifyChannelStore;
import com.sableos.core.profile.ProfileRegistry;
import com.sableos.core.run.RunCoordinator;
import com.sableos.core.run.RunEventBus;
import com.sableos.core.sandbox.SandboxWhitelistAdmin;
import com.sableos.core.sandbox.SandboxWhitelistStore;
import com.sableos.core.scheduler.ScheduledTaskStore;
import com.sableos.core.security.Principal;
import com.sableos.core.session.SessionManager;
import com.sableos.core.skill.SkillPackageStore;
import com.sableos.core.task.SessionTodoStore;
import com.sableos.core.task.TeamTaskStore;
import com.sableos.core.terminal.SequentialTerminalInputArbiter;
import com.sableos.core.terminal.ShortcutCommandRegistry;
import com.sableos.core.terminal.TerminalInputArbiter;
import com.sableos.core.terminal.WorkspacePathCompleter;
import com.sableos.core.tool.ToolAuthorizationService;
import com.sableos.core.tool.ToolInvocationAuditor;
import com.sableos.storage.ToolInvocationRepository;
import com.sableos.storage.hook.HookExecutionRepository;
import com.sableos.storage.hook.HookRuleRepository;
import com.sableos.storage.hook.JpaHookExecutionAuditor;
import com.sableos.storage.hook.JpaHookRuleStore;
import com.sableos.storage.mcp.JpaMcpServerConfigStore;
import com.sableos.storage.mcp.McpServerConfigRepository;
import com.sableos.storage.notify.JpaNotifyChannelStore;
import com.sableos.storage.notify.NotifyChannelRepository;
import com.sableos.storage.sandbox.JpaSandboxWhitelistStore;
import com.sableos.storage.sandbox.SandboxWhitelistEntryRepository;
import com.sableos.storage.sandbox.SandboxWhitelistSeedRepository;
import com.sableos.storage.scheduler.JpaScheduledTaskStore;
import com.sableos.storage.scheduler.ScheduledTaskRepository;
import com.sableos.storage.scheduler.TaskExecutionRepository;
import com.sableos.storage.skill.JpaSkillPackageStore;
import com.sableos.storage.skill.SkillPackageRepository;
import com.sableos.storage.task.JpaSessionTodoStore;
import com.sableos.storage.task.JpaTeamTaskStore;
import com.sableos.storage.task.SessionTodoRepository;
import com.sableos.storage.task.TeamTaskAuditRepository;
import com.sableos.storage.task.TeamTaskDependencyRepository;
import com.sableos.storage.task.TeamTaskRepository;
import com.sableos.tool.sandbox.FileSandboxProperties;
import com.sableos.tool.sandbox.HttpSandboxProperties;
import com.sableos.tool.sandbox.Sandbox;
import com.sableos.tool.sandbox.ShellSandboxProperties;
import com.sableos.tool.sandbox.WhitelistFileReadAllowance;
import com.sableos.tool.sandbox.WhitelistSandbox;
import java.nio.file.Path;
import java.time.Clock;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.core.env.Environment;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * 重命令（chat/serve/gateway）的 Spring 装配根（18 节，对齐 oryxos {@code OryxOsRuntime}）。轻命令不进这里。
 *
 * <p>课件坑四：{@code scanBasePackages} 只管普通 Bean，不会带动 JPA 仓库与实体扫描跟着跨模块——存储在独立模块 {@code
 * com.sableos.storage}， 必须显式 {@code @EnableJpaRepositories} + {@code @EntityScan}，否则 "Found 0 JPA
 * repository interfaces"、审计与会话静默写不进去。 这两个注解**只此一处**（boot 的 {@code SableOsApplication} 已剥掉，避免重复注册）。
 *
 * <p>{@code scanBasePackages="com.sableos"} 在运行期（fat JAR 含各模块）收编 boot 的 {@code
 * ReactConfiguration}/{@code ProviderConfiguration}/ {@code AgentConfiguration}/{@code
 * ObservabilityConfig} 等既有装配；本节只在此声明 cli/channel 侧新增的 {@link CliChannel} bean。
 */
@SpringBootApplication(scanBasePackages = "com.sableos")
@EnableJpaRepositories(basePackages = "com.sableos.storage")
@EntityScan(basePackages = "com.sableos.storage")
public class SableOsRuntime {

  /**
   * CLI 交互通道。
   *
   * <p>051：注入 {@code ContextLoader}，让 {@code --skill} 能在进入对话循环前按当前 Agent 的绑定集合校验。
   */
  @Bean
  public CliChannel cliChannel(
      AgentService agentService,
      SessionManager sessionManager,
      RunCoordinator runCoordinator,
      RunEventBus runEventBus,
      WorkspacePathCompleter workspacePathCompleter,
      ShortcutCommandRegistry shortcutCommandRegistry,
      ProfileRegistry profileRegistry,
      ToolInvocationAuditor toolInvocationAuditor,
      com.sableos.core.context.ContextLoader contextLoader) {
    return new CliChannel(
        agentService,
        sessionManager,
        new CliChannelDependencies(
            runCoordinator,
            runEventBus,
            workspacePathCompleter,
            shortcutCommandRegistry,
            profileRegistry,
            toolInvocationAuditor,
            Principal.ANONYMOUS,
            contextLoader));
  }

  /** 026：CLI 对话循环与 ask_user 共享的唯一终端读端。 */
  @Bean
  public TerminalInputArbiter terminalInputArbiter() {
    return new SequentialTerminalInputArbiter(CliChannel.stdinReader(), System.out);
  }

  /** 026：工作区文件补全，白名单取当前生效策略快照。 */
  @Bean
  public WorkspacePathCompleter workspacePathCompleter(
      @Value("${workspace.root:.sableos}") String workspaceRoot, WhitelistSandbox sandbox) {
    return new WorkspacePathCompleter(
        Path.of(workspaceRoot),
        new WhitelistFileReadAllowance(sandbox),
        WorkspacePathCompleter.DEFAULT_MAX_DEPTH,
        WorkspacePathCompleter.DEFAULT_MAX_CANDIDATES);
  }

  /** 026：内置 + {@code cli_commands.yaml} 自定义快捷命令。配置异常时降级为仅内置命令。 */
  @Bean
  public ShortcutCommandRegistry shortcutCommandRegistry(
      ToolAuthorizationService toolAuthorizationService,
      @Value("${workspace.root:.sableos}") String workspaceRoot) {
    return ShortcutCommandRegistry.load(
        Path.of(workspaceRoot, ShortcutCommandRegistry.COMMANDS_FILE), toolAuthorizationService);
  }

  /** 白名单存储（008）：JPA 实现，用显式 @Bean 而不是标注式注册，与 storage 模块其他适配器（会话/审计）保持一致—— storage 提供实现类，装配由装配根决定。 */
  @Bean
  public SandboxWhitelistStore sandboxWhitelistStore(
      SandboxWhitelistEntryRepository entryRepository,
      SandboxWhitelistSeedRepository seedRepository) {
    return new JpaSandboxWhitelistStore(entryRepository, seedRepository);
  }

  /** 会话任务清单持久化（024）：按 sessionId 隔离，跨重启可恢复；与共享任务三张表物理隔离。 */
  @Bean
  public SessionTodoStore sessionTodoStore(
      SessionTodoRepository repository,
      ObjectProvider<Clock> clockProvider,
      PlatformTransactionManager transactionManager) {
    return new JpaSessionTodoStore(
        repository, clockProvider.getIfAvailable(Clock::systemUTC), transactionManager);
  }

  /** 共享团队任务持久化（024）：条件版本 CAS + 依赖边 + 审计同事务落库。 */
  @Bean
  public TeamTaskStore teamTaskStore(
      TeamTaskRepository taskRepository,
      TeamTaskDependencyRepository dependencyRepository,
      TeamTaskAuditRepository auditRepository,
      PlatformTransactionManager transactionManager) {
    return new JpaTeamTaskStore(
        taskRepository, dependencyRepository, auditRepository, transactionManager);
  }

  /** 文件变更记录持久化（025）：按 runId 单调 changeSeq + 回退结果回写。 */
  @Bean
  public FileChangeStore fileChangeStore(
      com.sableos.storage.filechange.FileChangeRecordRepository repository,
      ObjectProvider<Clock> clockProvider,
      PlatformTransactionManager transactionManager) {
    return new com.sableos.storage.filechange.JpaFileChangeStore(
        repository, clockProvider.getIfAvailable(Clock::systemUTC), transactionManager);
  }

  /** 任务隔离工作区持久化（025）：活动根路径在表内唯一。 */
  @Bean
  public TaskWorkspaceStore taskWorkspaceStore(
      com.sableos.storage.filechange.TaskWorkspaceRepository repository,
      ObjectProvider<Clock> clockProvider) {
    return new com.sableos.storage.filechange.JpaTaskWorkspaceStore(
        repository, clockProvider.getIfAvailable(Clock::systemUTC));
  }

  /** 未确认归属变更探测（025）：按 tool_invocations 找出 Shell / MCP 等非文件工具的改动。 */
  @Bean
  public UncoveredChangeDetector uncoveredChangeDetector(ToolInvocationRepository repository) {
    return new com.sableos.storage.filechange.JpaUncoveredChangeDetector(repository);
  }

  /**
   * 白名单沙箱（008）：白名单以库为运行时事实源，首次启动时按配置导入一次。
   *
   * <p>返回具体类型而非 {@code Sandbox} 接口：同一实例既被工具按 {@code Sandbox} 注入，也被管理服务按具体类型刷新策略。 Spring
   * 会按实际返回类型注册，因此声明为 {@code Sandbox} 的注入点也能拿到本实例。
   */
  @Bean
  public WhitelistSandbox whitelistSandbox(
      SandboxWhitelistStore store,
      FileSandboxProperties fileProperties,
      ShellSandboxProperties shellProperties,
      HttpSandboxProperties httpProperties,
      Environment environment,
      com.sableos.tool.sandbox.ShellArgumentPolicyProperties shellArgumentPolicy) {
    return SandboxWhitelistBootstrap.buildSandbox(
        store,
        fileProperties,
        shellProperties,
        httpProperties,
        environment,
        shellArgumentPolicy.toPolicy());
  }

  /** 与 {@link #whitelistSandbox} 同一实例，按 {@code Sandbox} 接口暴露（工具侧注入点用这个类型）。 */
  @Bean
  @Primary
  public Sandbox sandbox(WhitelistSandbox whitelistSandbox) {
    return whitelistSandbox;
  }

  /** 白名单管理服务：写库成功后重建并发布策略快照。 */
  @Bean
  public SandboxWhitelistAdmin sandboxWhitelistAdmin(
      SandboxWhitelistStore store, WhitelistSandbox whitelistSandbox) {
    return SandboxWhitelistBootstrap.buildAdmin(store, whitelistSandbox);
  }

  /** 定时任务运行态与执行历史（28 节）：契约在 core、JPA 实现在 storage，装配根显式接线。 */
  @Bean
  public ScheduledTaskStore scheduledTaskStore(
      ScheduledTaskRepository taskRepository, TaskExecutionRepository executionRepository) {
    return new JpaScheduledTaskStore(taskRepository, executionRepository);
  }

  /** 全局通知渠道注册表（28 节补齐 19 节后置项）：契约在 core、JPA 实现在 storage。 */
  @Bean
  public NotifyChannelStore notifyChannelStore(NotifyChannelRepository repository) {
    return new JpaNotifyChannelStore(repository);
  }

  /** Skill 包登记表（028）：契约在 core、JPA 实现在 storage，装配根显式接线。 */
  @Bean
  public SkillPackageStore skillPackageStore(SkillPackageRepository repository) {
    return new JpaSkillPackageStore(repository);
  }

  /** MCP 服务配置表（028）：远端/stdio 服务定义，运行期事实源。 */
  @Bean
  public McpServerConfigStore mcpServerConfigStore(McpServerConfigRepository repository) {
    return new JpaMcpServerConfigStore(repository);
  }

  /** Hook 规则表（029）：契约在 core、JPA 实现在 storage，装配根显式接线。 */
  @Bean
  public HookRuleStore hookRuleStore(HookRuleRepository repository) {
    return new JpaHookRuleStore(repository);
  }

  /** Hook 执行审计表（029）：两段式短事务 + UNIQUE (hook_id, event_id) 原子去重。 */
  @Bean
  public HookExecutionAuditor hookExecutionAuditor(
      HookExecutionRepository repository, PlatformTransactionManager transactionManager) {
    return new JpaHookExecutionAuditor(repository, transactionManager);
  }

  /**
   * 035：按 runId 的运行摘要。创建时即装进唯一的 {@link RunCoordinator}，让每次运行的 {@code RUN_TERMINAL} 负载自带五项计数 （SSE /
   * JSONL / CLI 消费方无需再查审计接口）。
   */
  @Bean
  public com.sableos.core.run.RunSummaryReader runSummaryReader(
      com.sableos.core.run.RunAuditReader runAuditReader,
      com.sableos.core.run.RunCoordinator runCoordinator) {
    com.sableos.core.run.RunSummaryReader reader =
        new com.sableos.core.run.AuditRunSummaryReader(runAuditReader);
    runCoordinator.installRunSummaryReader(reader);
    return reader;
  }
}
