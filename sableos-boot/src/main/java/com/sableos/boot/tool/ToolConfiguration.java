package com.sableos.boot.tool;

import com.sableos.core.notify.NotifyChannelStore;
import com.sableos.memory.tool.MemoryTools;
import com.sableos.tool.ToolRegistry;
import com.sableos.tool.builtin.FileTools;
import com.sableos.tool.builtin.HttpTools;
import com.sableos.tool.builtin.InteractionTools;
import com.sableos.tool.builtin.NotifyTools;
import com.sableos.tool.builtin.ShellTools;
import com.sableos.tool.builtin.TodoTools;
import com.sableos.tool.builtin.WebFetchTools;
import com.sableos.tool.builtin.WebSearchTools;
import com.sableos.tool.interaction.ConsoleUserInteraction;
import com.sableos.tool.interaction.UnsupportedUserInteraction;
import com.sableos.tool.interaction.UserInteraction;
import com.sableos.tool.mcp.McpClientService;
import com.sableos.tool.mcp.McpConfigLoader;
import com.sableos.tool.notify.WebhookNotifyAdapter;
import com.sableos.tool.sandbox.FileSandboxProperties;
import com.sableos.tool.sandbox.HttpSandboxProperties;
import com.sableos.tool.sandbox.Sandbox;
import com.sableos.tool.sandbox.ShellSandboxProperties;
import com.sableos.tool.web.DuckDuckGoSearchProvider;
import com.sableos.tool.web.SearchProvider;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.context.WebApplicationContext;

/**
 * Tool 装配（第 20 节）：把统一注册表接进运行时，替换 17 节的空工具目录（FR-007）。
 *
 * <p>{@link ToolRegistry} 同时作为 {@code ToolCatalog} bean 供 {@code PromptBuilder}/{@code
 * ToolExecutor} 注入（其嵌套 {@code EmptyToolCatalog} 已从 {@code ReactConfiguration} 删除）。三来源统一注册：五个内置工具走
 * {@code @Tool} 注解管道、 {@code NotifyTools} 直接实现（本节空渠道表）、MCP 走 {@code connectAll}（缺 {@code
 * mcp_servers.yaml} → 零 server、零副作用）。
 *
 * <p>{@link Sandbox} 由组件扫描注入 {@code WhitelistSandbox}（24 节唯一生产实现）；三个白名单属性记录在此显式启用。 {@code
 * UserInteraction} 按运行模式装配：{@code chat}（{@code WebApplicationType.NONE}）读控制台；{@code
 * serve/gateway}（Servlet web）无人值守，ask_user 立刻报不支持、绝不堵在服务端 {@code System.in} 上。
 */
@Configuration
@EnableConfigurationProperties({
  FileSandboxProperties.class,
  ShellSandboxProperties.class,
  HttpSandboxProperties.class,
  ToolParallelProperties.class,
  ToolBeanScanProperties.class,
  com.sableos.tool.builtin.SearchToolProperties.class,
  com.sableos.tool.builtin.ShellToolProperties.class,
  com.sableos.tool.sandbox.ShellArgumentPolicyProperties.class
})
public class ToolConfiguration {

  /** 021：单会话按需发现状态。内存态、按 sessionId 隔离，仅控制模型可见定义，不赋执行权。 */
  @Bean
  public com.sableos.core.tool.SessionToolDiscoveryState sessionToolDiscoveryState() {
    return new com.sableos.core.tool.SessionToolDiscoveryState();
  }

  /**
   * 043：参数级前置守卫。策略来自 {@code sableos.tools.shell.arguments.*}，空配置为 {@link
   * com.sableos.tool.sandbox.ShellArgumentPolicy#EMPTY}（不收紧，与原行为逐项等价）。
   *
   * <p>沙箱与守卫<b>共享同一实例</b>：{@link com.sableos.tool.sandbox.ShellArgumentPolicyProperties} 是
   * {@code @ConfigurationProperties} 的不可变 record，构造期已折成策略；两处引用同一策略，结论必然一致。
   */
  @Bean
  public com.sableos.core.tool.ToolPreExecutionGuard shellArgumentGuard(
      com.sableos.tool.sandbox.ShellArgumentPolicyProperties properties) {
    return new com.sableos.tool.sandbox.ShellArgumentGuard(properties.toPolicy());
  }

  /** 043：进程启动入口的生产实现（{@code ProcessBuilder} + 可选工作目录 + {@code start()}）。 */
  @Bean
  public com.sableos.tool.builtin.ShellProcessLauncher shellProcessLauncher() {
    return com.sableos.tool.builtin.ShellTools.defaultLauncher();
  }

  /**
   * 021：执行期授权交集。目录由 {@code ToolRegistry} 提供；本 bean 同时供 PromptBuilder 过滤可见工具。
   *
   * <p>{@code @Lazy}：{@code ToolRegistry} 装配时要注册 {@code discover_tools}（依赖本 bean），两者构成构造期环——
   * 延迟注入代理即打破，运行期调用时目录早已就绪。
   */
  @Bean
  public com.sableos.core.tool.ToolAuthorizationService toolAuthorizationService(
      @org.springframework.context.annotation.Lazy com.sableos.core.tool.ToolCatalog toolCatalog) {
    return new com.sableos.core.tool.ToolAuthorizationService.ToolAuthorizationServiceImpl(
        toolCatalog);
  }

  /**
   * 连接 / 读取超时：单次 HTTP 动作的上限，缺省 10s / 30s，可用 {@code sableos.http.*-timeout} 覆盖。
   *
   * <p>定时任务在调度线程池上跑（池大小 4），一个挂死的对端会长期占住池内线程，正是「一处卡死拖垮整根线程」的场景，故必须 有界（课件 28 节 §2.4）。同一实例供 {@code
   * http_get} / {@code http_post} / {@code notify} / web search 共用。
   *
   * <p><b>必须禁用自动重定向</b>：{@code http_*} 与 {@code notify} 只在发请求前校验一次域名白名单（ {@code
   * sandbox.enforce(HTTP_REQUEST, url)}）。若客户端自行跟随 30x，第二跳的 {@code Location} 就绕过了白名单——白名单域名可以 302 到
   * {@code 169.254.169.254} 或任意内网地址，沙箱形同虚设。 这与 provider 层口径一致（{@code ProviderChatModelFactory} /
   * {@code HttpProviderHealthProbe} 均为 {@code HttpClient.Redirect.NEVER}）。
   *
   * <p>不用 {@code SimpleClientHttpRequestFactory}：它基于 {@code HttpURLConnection}，其实例级 {@code
   * getInstanceFollowRedirects()} 默认就是 {@code true}，且必须逐请求在 {@code prepareConnection} 里关，容易漏。改用 JDK
   * {@code HttpClient} 后由客户端统一设定，一处生效。
   */
  @Bean
  public RestClient restClient(
      @Value("${sableos.http.connect-timeout:10s}") Duration connectTimeout,
      @Value("${sableos.http.read-timeout:30s}") Duration readTimeout) {
    HttpClient httpClient =
        HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(connectTimeout)
            .build();
    JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
    requestFactory.setReadTimeout(readTimeout);
    return RestClient.builder().requestFactory(requestFactory).build();
  }

  /**
   * chat（{@code WebApplicationType.NONE}）读控制台；serve/gateway（Servlet web）无人值守，ask_user
   * 必须立刻报不支持，绝不能堵在服务端 {@code System.in} 上。
   */
  @Bean
  public UserInteraction userInteraction(
      ApplicationContext applicationContext,
      org.springframework.beans.factory.ObjectProvider<
              com.sableos.core.terminal.TerminalInputArbiter>
          arbiterProvider,
      @Value("${sableos.interaction.unattended:false}") boolean unattended) {
    if (applicationContext instanceof WebApplicationContext || unattended) {
      return new UnsupportedUserInteraction();
    }
    com.sableos.core.terminal.TerminalInputArbiter shared = arbiterProvider.getIfAvailable();
    return shared == null
        ? new ConsoleUserInteraction()
        : new ConsoleUserInteraction(shared, System.out);
  }

  /** 可见给单测：单参重载保持既有装配语义（unattended=false）。 */
  static UserInteraction resolveUserInteraction(boolean servletWeb) {
    return resolveUserInteraction(servletWeb, false);
  }

  /** 可见给单测：Servlet web 或无人值守 → 不支持交互；否则 → 控制台。 */
  static UserInteraction resolveUserInteraction(boolean servletWeb, boolean unattended) {
    if (servletWeb || unattended) {
      return new UnsupportedUserInteraction();
    }
    return new ConsoleUserInteraction();
  }

  @Bean
  public SearchProvider searchProvider(Sandbox sandbox, RestClient restClient) {
    return new DuckDuckGoSearchProvider(sandbox, restClient);
  }

  /**
   * 028：MCP 客户端服务 —— 同时是全运行时唯一的 MCP 分服务状态权威源。
   *
   * <p>{@code ToolRegistry} 用 {@code @Lazy} 打断构造期环（Registry 需要在装配完成后调用 {@code connectAll}）。 远端 URL
   * 在连接前再过一次沙箱（保存时已过一道），构成双道门。
   */
  @Bean
  public McpClientService mcpClientService(
      @Value("${workspace.root:.sableos}") String workspaceRoot,
      @org.springframework.context.annotation.Lazy ToolRegistry toolRegistry,
      com.sableos.core.mcp.McpServerConfigStore mcpServerConfigStore,
      com.sableos.core.mcp.CredentialResolver credentialResolver,
      com.sableos.core.security.SensitiveDataSanitizer sensitiveDataSanitizer,
      Sandbox sandbox) {
    // 27 节：MCP 配置跟随工作区根（默认 .sableos），供 sableos.root 覆盖整机工作区。
    return new McpClientService(
        new McpConfigLoader(Path.of(workspaceRoot, "mcp_servers.yaml")),
        McpClientService::defaultStdioClient,
        toolRegistry,
        mcpServerConfigStore,
        credentialResolver,
        new com.sableos.tool.mcp.McpFailureSummarizer(sensitiveDataSanitizer),
        sensitiveDataSanitizer,
        new com.sableos.tool.mcp.McpClientService.HttpClientStreamableHttpTransportFactory(),
        java.time.Clock.systemUTC(),
        url ->
            sandbox.enforce(
                new com.sableos.tool.sandbox.SandboxAction(
                    com.sableos.tool.sandbox.ActionType.HTTP_REQUEST, url)));
  }

  /**
   * 028：受控凭据解析器。
   *
   * <p>{@code config:<KEY>} 的键来自 {@code sableos.mcp.credentials.<KEY>}；解析出的值由 {@code
   * RunConfiguration.sensitiveDataSanitizer} 并入脱敏集合，故这里不能忽略前缀配置（否则 {@code config:} 引用恒为
   * MISSING）。用前缀扫描而非绑定 Map：Spring Boot 松散绑定会小写归一，而脱敏需要原始值。
   */
  @Bean
  public com.sableos.core.mcp.CredentialResolver credentialResolver(
      org.springframework.core.env.ConfigurableEnvironment environment) {
    java.util.Map<String, String> configValues = new java.util.LinkedHashMap<>();
    for (org.springframework.core.env.PropertySource<?> source : environment.getPropertySources()) {
      if (!(source
          instanceof org.springframework.core.env.EnumerablePropertySource<?> enumerable)) {
        continue;
      }
      for (String name : enumerable.getPropertyNames()) {
        if (name == null
            || !name.startsWith(
                com.sableos.core.mcp.EnvAndPropertyCredentialResolver.CONFIG_PROPERTY_PREFIX)) {
          continue;
        }
        String key =
            name.substring(
                com.sableos.core.mcp.EnvAndPropertyCredentialResolver.CONFIG_PROPERTY_PREFIX
                    .length());
        String value = environment.getProperty(name);
        if (!key.isEmpty() && value != null && !value.isBlank()) {
          configValues.put(key, value);
        }
      }
    }
    return new com.sableos.core.mcp.EnvAndPropertyCredentialResolver(
        System::getenv, java.util.Map.copyOf(configValues));
  }

  /** 028：Skill 按需正文工具（仅当前 Agent 已绑定 Skill，路径由 ContextLoader 强校验）。 */
  @Bean
  public com.sableos.tool.builtin.SkillTools skillTools(
      com.sableos.core.context.ContextLoader contextLoader) {
    return new com.sableos.tool.builtin.SkillTools(contextLoader);
  }

  /** 028：Skill 分发编排（存储 + 校验 + 绑定扫描 + 018 管理员鉴权）。 */
  @Bean
  public com.sableos.core.skill.SkillDistributionService skillDistributionService(
      com.sableos.core.skill.SkillPackageStore skillPackageStore,
      com.sableos.core.security.AccessAuthorizer accessAuthorizer,
      @Value("${workspace.root:.sableos}") String workspaceRoot) {
    Path root = Path.of(workspaceRoot);
    return new com.sableos.core.skill.DefaultSkillDistributionServiceImpl(
        skillPackageStore,
        new com.sableos.core.skill.SkillStagingValidator(),
        new com.sableos.core.skill.SkillBindingScanner(
            root.resolve("agents"), root.resolve("skills")),
        accessAuthorizer,
        root.resolve("skills"),
        root.resolve(".staging").resolve("skills"),
        java.time.Clock.systemUTC());
  }

  @Bean
  public ToolRegistry toolRegistry(
      Sandbox sandbox,
      RestClient restClient,
      UserInteraction userInteraction,
      SearchProvider searchProvider,
      McpClientService mcpClientService,
      MemoryTools memoryTools,
      com.sableos.knowledge.KnowledgeTools knowledgeTools,
      com.sableos.tool.builtin.SkillTools skillTools,
      NotifyChannelStore notifyChannelStore,
      com.sableos.core.prompt.ToolResultRefStore toolResultRefStore,
      com.sableos.core.tool.ToolAuthorizationService toolAuthorizationService,
      com.sableos.core.tool.SessionToolDiscoveryState sessionToolDiscoveryState,
      com.sableos.core.task.SessionTodoStore sessionTodoStore,
      com.sableos.core.task.TeamTaskService teamTaskService,
      // 025 三个参数刻意不加 @Lazy：它们与 ToolRegistry 无构造期环，而 FileChangePolicy 是 final 类，
      // 延迟注入会走 CGLIB 代理并直接启动失败（Cannot subclass final class）。
      com.sableos.core.filechange.ProtectedFileCommitter protectedFileCommitter,
      com.sableos.core.filechange.FileVersionTracker fileVersionTracker,
      com.sableos.core.filechange.FileChangePolicy fileChangePolicy,
      com.sableos.tool.builtin.SearchToolProperties searchToolProperties,
      com.sableos.tool.builtin.ShellToolProperties shellToolProperties,
      com.sableos.tool.builtin.ShellProcessLauncher shellProcessLauncher,
      @org.springframework.context.annotation.Lazy
          com.sableos.core.delegation.DelegationService delegationService) {
    ToolRegistry registry = new ToolRegistry();
    // 037 US4：grep / glob 共用的目录排除规则由 sableos.tools.search.exclude 提供，默认空 = 零行为变化。
    registry.registerAnnotated(
        new FileTools(
            sandbox,
            protectedFileCommitter,
            fileVersionTracker,
            fileChangePolicy,
            searchToolProperties.exclusions()));
    // 039：整次调用的截止时间与两路输出上限由 sableos.tools.shell.* 提供，默认仍是 30 秒 / 每路 64 KiB。
    // 043：进程启动改走可注入的 ShellProcessLauncher（生产即 ProcessBuilder，测试可换计数替身）。
    registry.registerAnnotated(new ShellTools(sandbox, shellToolProperties, shellProcessLauncher));
    registry.registerAnnotated(new HttpTools(sandbox, restClient));
    registry.registerAnnotated(new InteractionTools(userInteraction));
    registry.registerAnnotated(new WebSearchTools(searchProvider));
    // 手动跟随重定向，每一跳都再 enforce；客户端本身仍禁止自动跳转。
    registry.registerAnnotated(new WebFetchTools(sandbox, restClient));
    // 024：任务清单按当前会话持久化到 session_todos（跨重启可恢复）；工具自己拒绝缺失的会话 / Profile。
    registry.registerAnnotated(new TodoTools(sessionTodoStore));
    // 024：共享团队任务与 todo_write 严格隔离，只按单项 taskId 读写，绝不整表覆盖。
    registry.registerAnnotated(new com.sableos.tool.builtin.TeamTaskTools(teamTaskService));
    // 019：按当前会话读取被预算压缩的大工具结果原文（只读、会话硬锁定）。
    registry.registerAnnotated(new com.sableos.tool.builtin.ToolResultRefTools(toolResultRefStore));
    // 021：按需发现工具，候选集永远经授权过滤；未启用发现的 Profile 不会把它发给模型。
    registry.registerAnnotated(
        new com.sableos.tool.builtin.DiscoveryTools(
            toolAuthorizationService, sessionToolDiscoveryState));
    // 023：受控子 Agent 委派；派工权由 DelegationService 逐次校验（默认门禁关闭时任何派工都被拒）。
    registry.registerAnnotated(new com.sableos.tool.builtin.DelegationTools(delegationService));
    // 028：按需披露当前 Agent 已绑定 Skill 的正文（只读、路径由 ContextLoader 强制校验）。
    registry.registerAnnotated(skillTools);
    // 063：只读知识检索；绑定隔离在工具入口校验，结果由 019 统一按上下文预算裁剪。
    registry.registerAnnotated(knowledgeTools);
    // 28 节：notify 每次执行从全局注册表解析渠道，改渠道无需重启 Agent。
    registry.register(
        new NotifyTools(sandbox, new WebhookNotifyAdapter(restClient), notifyChannelStore));
    registry.registerAnnotated(memoryTools);
    mcpClientService.connectAll(registry);
    return registry;
  }

  /**
   * 业务 {@code @Tool} Bean 自动发现（P3 独立 Java 工具扩展）。
   *
   * <p><b>默认零行为</b>：{@code sableos.tools.bean-scan.enabled} 默认 false、{@code base-packages} 默认空，两者任一
   * 不满足就完全不扫描——既有部署的可见工具集与顺序分毫不动（021 的按需发现依赖顺序稳定）。
   *
   * <p><b>追加在内置之后</b>：本 bean 是 {@link
   * org.springframework.beans.factory.SmartInitializingSingleton}，在容器 全部单例（含 {@link
   * #toolRegistry}）就绪后才执行，因此扫描结果只会追加，不会插到内置工具前面。
   *
   * <p><b>既有工具 Bean 显式排除</b>：{@code memoryTools} / {@code skillTools} 已在上面的注册表里登记过，若业务方把 {@code
   * base-packages} 写成 {@code com.sableos} 就会被再扫一遍（同实例重复注册 → 重名启动失败）。这里按实例身份排除，
   * 而不是按类名，避免误伤业务方自己写的同名类。
   */
  @Bean
  public ToolBeanScanner toolBeanScanner(
      org.springframework.beans.factory.ListableBeanFactory beanFactory,
      ToolRegistry toolRegistry,
      ToolBeanScanProperties properties,
      MemoryTools memoryTools,
      com.sableos.tool.builtin.SkillTools skillTools) {
    return new ToolBeanScanner(
        beanFactory,
        toolRegistry,
        properties.isEnabled(),
        properties.getBasePackages(),
        java.util.List.of(memoryTools, skillTools));
  }
}
