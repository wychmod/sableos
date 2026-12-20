package com.sableos.boot.react;

import com.sableos.boot.prompt.ContextBudgetProperties;
import com.sableos.boot.provider.ProviderRecoveryProperties;
import com.sableos.core.agent.AgentService;
import com.sableos.core.context.ContextLoader;
import com.sableos.core.memory.MemoryProvider;
import com.sableos.core.profile.ProfileRegistry;
import com.sableos.core.prompt.PromptBuilder;
import com.sableos.core.provider.ProviderService;
import com.sableos.core.react.ReActLoop;
import com.sableos.core.recovery.InterruptibleRecoverySleeper;
import com.sableos.core.recovery.ProviderErrorClassifier;
import com.sableos.core.recovery.ProviderRecoveryCoordinator;
import com.sableos.core.recovery.RecoveryPolicy;
import com.sableos.core.recovery.RecoverySleeper;
import com.sableos.core.run.RunCoordinator;
import com.sableos.core.security.SensitiveDataSanitizer;
import com.sableos.core.session.SessionCursorCodec;
import com.sableos.core.session.SessionManager;
import com.sableos.core.session.SessionStore;
import com.sableos.core.tool.ToolCatalog;
import com.sableos.core.tool.ToolExecutor;
import com.sableos.core.tool.ToolInvocationAuditor;
import com.sableos.storage.JpaSessionManager;
import com.sableos.storage.JpaToolInvocationAuditor;
import com.sableos.storage.SessionRepository;
import com.sableos.storage.ToolInvocationRepository;
import java.nio.file.Path;
import java.time.ZoneId;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * ReAct 运行时装配：把 core 的循环组件与本节前向契约接成一条可运行的处理链。
 *
 * <p>{@link ToolCatalog} 由第 20 节的 {@code ToolConfiguration} 提供（{@code ToolRegistry}），本配置只消费不定义；
 * {@link MemoryProvider} 由第 22 节的 {@code MemoryConfiguration} 提供（{@code
 * MemoryServiceImpl}），本配置同样只消费不定义 —— 全容器只允许这一个 Provider 定义，在此再定义会因按名解析静默改变 {@code PromptBuilder}
 * 的注入来源。会话保存由 18 节的 {@link SessionManager}（{@code JpaSessionManager}）落地—— {@code SessionManager}
 * is-a {@link SessionStore}， 故 {@code agentService} 仍按 {@link SessionStore} 注入。审计落 {@link
 * JpaToolInvocationAuditor}（原则 VI）。
 *
 * <p><b>不新增第二个 {@code TaskDecorator}</b>：全容器只允许 {@code ObservabilityConfig} 那一个（AGENTS.md §5.2）。
 */
@Configuration
@org.springframework.boot.context.properties.EnableConfigurationProperties(
    com.sableos.boot.skill.SkillResourceProperties.class)
public class ReactConfiguration {

  @Bean
  public ToolInvocationAuditor toolInvocationAuditor(
      ToolInvocationRepository toolInvocationRepository,
      org.springframework.beans.factory.ObjectProvider<SensitiveDataSanitizer> sanitizerProvider) {
    // 048：审计入库前的最小化要与全容器唯一的脱敏器同源，否则保留字段里的秘密擦不掉。
    // 用 ObjectProvider 是因为 storage 模块自身的 Spring 测试上下文没有这个 bean。
    SensitiveDataSanitizer sanitizer = sanitizerProvider.getIfAvailable();
    return sanitizer == null
        ? new JpaToolInvocationAuditor(toolInvocationRepository)
        : JpaToolInvocationAuditor.withSanitizer(toolInvocationRepository, sanitizer);
  }

  @Bean
  public SessionManager sessionManager(
      SessionRepository sessionRepository, @Value("${spring.datasource.url:}") String url) {
    return new JpaSessionManager(
        sessionRepository, new SessionCursorCodec(), url.startsWith("jdbc:sqlite:"));
  }

  /**
   * 上下文来源加载（046 起带单文件上限与工作区级 bootstrap 默认清单；050 起带 Skill 资源上限）。
   *
   * <p>27 节：工作区根可被 {@code sableos.root} 系统属性整体改写（默认 {@code .sableos}），agents / bootstrap / skills
   * 一起跟随；046 的默认清单定位根与 {@code Profile.bootstrap()} 相同（都是该工作区根），不另起根目录语义。
   *
   * <p>默认清单为空时装配出的加载器与 046 之前逐字节一致（单文件上限除外，其默认值远高于正常规则文件）。
   */
  @Bean
  public ContextLoader contextLoader(
      @Value("${workspace.root:.sableos}") String workspaceRoot,
      ContextBudgetProperties properties,
      com.sableos.boot.skill.SkillResourceProperties skillResourceProperties) {
    Path root = Path.of(workspaceRoot);
    return new ContextLoader(
        root.resolve("agents"),
        root,
        root.resolve("skills"),
        properties.bootstrapDefaults(),
        properties.maxRuleFileBytes(),
        skillResourceProperties.maxResourceBytes());
  }

  /**
   * 019：注入预算策略、估算器、引用 / 摘要存储与摘要器。后四个均由 {@code ContextBudgetConfiguration} 提供；无 provider 的轻量上下文里
   * 摘要器可缺席（按可空注入），预算与引用照常生效。
   */
  @Bean
  public PromptBuilder promptBuilder(
      ContextLoader contextLoader,
      ToolCatalog toolCatalog,
      MemoryProvider memoryProvider,
      @Value("${sableos.timezone:}") String timezone,
      com.sableos.core.prompt.ContextBudgetPolicy contextBudgetPolicy,
      com.sableos.core.prompt.TokenEstimator tokenEstimator,
      com.sableos.core.prompt.ToolResultRefStore toolResultRefStore,
      com.sableos.core.prompt.SessionSummaryStore sessionSummaryStore,
      com.sableos.core.tool.ToolAuthorizationService toolAuthorizationService,
      com.sableos.core.tool.SessionToolDiscoveryState sessionToolDiscoveryState,
      org.springframework.beans.factory.ObjectProvider<com.sableos.core.prompt.SessionSummarizer>
          sessionSummarizer,
      // 044：旧 read_file 结果的核验器。用 ObjectProvider 可选注入——无文件保护装配的轻量上下文
      // （如只跑提示词的单测切片）仍能启动，此时按「无法确认版本」的安全默认处理。
      org.springframework.beans.factory.ObjectProvider<com.sableos.core.prompt.ReadStalenessChecker>
          readStalenessChecker,
      // 047：取舍诊断的暂存与开关。默认关闭；即使关闭也注入存储，读端点据此区分「没有诊断」与「运行不存在」。
      org.springframework.beans.factory.ObjectProvider<
              com.sableos.core.prompt.ContextDiagnosticsStore>
          contextDiagnosticsStore,
      com.sableos.boot.prompt.ContextBudgetProperties contextBudgetProperties) {
    // 未配置时回落 JVM 默认时区（兼容现有部署）；配置了就按 IANA 名解析。
    // 不用 TimeZone.getTimeZone——它对非法 ID 静默回落 GMT，配错时区却毫无提示（同 AgentScheduler 的踩坑记录）。
    ZoneId zone =
        (timezone == null || timezone.isBlank())
            ? ZoneId.systemDefault()
            : ZoneId.of(timezone.trim());
    return new PromptBuilder(
        contextLoader,
        toolCatalog,
        memoryProvider,
        zone,
        contextBudgetPolicy,
        tokenEstimator,
        toolResultRefStore,
        sessionSummaryStore,
        sessionSummarizer.getIfAvailable(),
        toolAuthorizationService,
        sessionToolDiscoveryState,
        readStalenessChecker.getIfAvailable(),
        contextDiagnosticsStore.getIfAvailable(),
        contextBudgetProperties.diagnosticsEnabled());
  }

  /**
   * 021：执行期授权交集。022 起再接入审批目标解析、沙箱预检与执行阶段 CAS。
   *
   * <p>057：可选注入快照服务，在工具真正执行前 / 结果回填后写 {@code PRE_TOOL} / {@code POST_TOOL_RESULT}。用 {@code
   * ObjectProvider} 是因为只跑 ReAct 循环的轻量切片没有这个 Bean，此时执行语义与 043 逐项一致。
   */
  @Bean
  public ToolExecutor toolExecutor(
      ToolCatalog toolCatalog,
      ToolInvocationAuditor toolInvocationAuditor,
      SensitiveDataSanitizer sensitiveDataSanitizer,
      com.sableos.core.tool.ToolAuthorizationService toolAuthorizationService,
      com.sableos.core.interaction.InteractionPolicy interactionPolicy,
      com.sableos.core.interaction.TargetVersionResolver targetVersionResolver,
      com.sableos.core.interaction.InteractionSandboxChecker interactionSandboxChecker,
      com.sableos.core.interaction.InteractionStore interactionStore,
      java.time.Clock clock,
      com.sableos.core.tool.ToolInvocationIdLookup toolInvocationIdLookup,
      com.sableos.core.filechange.TaskWorkspaceStore taskWorkspaceStore,
      com.sableos.core.hook.LifecycleHookEngine lifecycleHookEngine,
      com.sableos.core.preflight.PreflightToolGate preflightToolGate,
      com.sableos.core.tool.ToolPreExecutionGuard toolPreExecutionGuard,
      org.springframework.beans.factory.ObjectProvider<
              com.sableos.core.checkpoint.RunCheckpointService>
          checkpointService) {
    return new ToolExecutor(
        toolCatalog,
        toolInvocationAuditor,
        sensitiveDataSanitizer,
        toolAuthorizationService,
        interactionPolicy,
        targetVersionResolver,
        interactionSandboxChecker,
        interactionStore,
        clock,
        toolInvocationIdLookup,
        taskWorkspaceStore,
        lifecycleHookEngine,
        preflightToolGate,
        toolPreExecutionGuard,
        checkpointService.getIfAvailable());
  }

  /** 021：单轮工具并行调度器（连续只读有界并发 + 写屏障 + 原序回填 + 取消门禁）。 */
  @Bean
  public com.sableos.core.tool.ParallelToolDispatcher parallelToolDispatcher(
      ToolExecutor toolExecutor,
      ToolCatalog toolCatalog,
      com.sableos.boot.tool.ToolParallelProperties parallelProperties,
      java.time.Clock clock) {
    return new com.sableos.core.tool.ParallelToolDispatcher(
        toolExecutor, toolCatalog, parallelProperties.getMaxConcurrency(), clock);
  }

  /** 032：恢复策略（默认关闭；启动期失败快校验配置合法性）。 */
  @Bean
  public RecoveryPolicy recoveryPolicy(ProviderRecoveryProperties recoveryProperties) {
    return recoveryProperties.toPolicy();
  }

  /** 032：虚拟线程安全的可取消等待实现（ReentrantLock + Condition，严禁 synchronized）。 */
  @Bean
  public RecoverySleeper recoverySleeper(java.time.Clock clock) {
    return new InterruptibleRecoverySleeper(clock);
  }

  /** 032：步骤级模型故障恢复协调器；策略关闭时仍负责分类与审计，但不发起追加调用。 */
  @Bean
  public ProviderRecoveryCoordinator providerRecoveryCoordinator(
      ProviderService providerService,
      PromptBuilder promptBuilder,
      ProviderErrorClassifier providerErrorClassifier,
      RecoveryPolicy recoveryPolicy,
      com.sableos.core.prompt.ContextBudgetPolicy contextBudgetPolicy,
      RecoverySleeper recoverySleeper,
      java.time.Clock clock,
      SensitiveDataSanitizer sensitiveDataSanitizer) {
    return new ProviderRecoveryCoordinator(
        providerService,
        promptBuilder,
        providerErrorClassifier,
        recoveryPolicy,
        contextBudgetPolicy,
        recoverySleeper,
        clock,
        sensitiveDataSanitizer);
  }

  @Bean
  public ReActLoop reActLoop(
      ProviderService providerService,
      PromptBuilder promptBuilder,
      ToolExecutor toolExecutor,
      com.sableos.core.tool.ParallelToolDispatcher parallelToolDispatcher,
      ProviderRecoveryCoordinator providerRecoveryCoordinator) {
    return new ReActLoop(
        providerService,
        promptBuilder,
        toolExecutor,
        parallelToolDispatcher,
        providerRecoveryCoordinator);
  }

  @Bean
  public AgentService agentService(
      ProfileRegistry profileRegistry,
      ReActLoop reActLoop,
      SessionStore sessionStore,
      RunCoordinator runCoordinator,
      com.sableos.core.interaction.InteractionStore interactionStore,
      java.time.Clock clock,
      org.springframework.beans.factory.ObjectProvider<com.sableos.core.memory.MemoryExtractor>
          memoryExtractor) {
    // 027：把终态后候选提取挂成单向监听器；提取器缺席时监听器为 null，既有行为不变。
    com.sableos.core.memory.MemoryExtractor extractor = memoryExtractor.getIfAvailable();
    com.sableos.core.memory.PostRunMemoryExtractionListener listener =
        extractor == null ? null : extractor::submitAsync;
    return new AgentService(
        profileRegistry,
        reActLoop,
        sessionStore,
        runCoordinator,
        interactionStore,
        clock,
        listener);
  }
}
