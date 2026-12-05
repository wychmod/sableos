package com.sableos.tool.mcp;

import com.sableos.core.mcp.CredentialResolver;
import com.sableos.core.mcp.CredentialStatus;
import com.sableos.core.mcp.McpServerConfigStore;
import com.sableos.core.mcp.McpServerDefinition;
import com.sableos.core.mcp.McpServerRegistry;
import com.sableos.core.mcp.McpServerSource;
import com.sableos.core.mcp.McpServerStatus;
import com.sableos.core.mcp.McpStatusSnapshot;
import com.sableos.core.mcp.McpTransportType;
import com.sableos.tool.ToolRegistry;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.client.transport.ServerParameters;
import io.modelcontextprotocol.client.transport.StdioClientTransport;
import io.modelcontextprotocol.client.transport.customizer.McpSyncHttpClientRequestCustomizer;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.spec.McpSchema;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 按配置连接 MCP server，把 tools/list 返回的工具包装注册进 {@link ToolRegistry}（技术方案 §6.4）， 并作为全运行时唯一的 MCP
 * 分服务状态权威源实现 {@link McpServerRegistry}（028）。
 *
 * <p><b>失联不拖垮启动</b>：逐服务独立执行、逐服务捕获异常；单台失联只把该服务标记为 {@code UNREACHABLE}， 其余服务照常连接，{@code connectAll}
 * 永不抛出。
 *
 * <p><b>双道门</b>：远端 URL 在保存配置时由管理端点过沙箱，连接前本类再过一次（见 {@code urlAllowed} 钩子）， 且 {@code
 * HttpClient.Redirect.NEVER} 阻断 30x 绕过域名白名单。
 *
 * <p><b>凭据零泄露</b>：{@code credentialRef} 只在出站请求自定义器内部瞬时解析；状态快照只留引用名与配置态。
 *
 * <p><b>并发</b>：每个服务一把 {@link ReentrantLock} 保护连接 / 刷新 / 断连；状态快照放 {@link ConcurrentHashMap}。 严禁
 * {@code synchronized} 包住网络 IO。
 */
public class McpClientService implements McpServerRegistry {

  private static final Logger LOG = LoggerFactory.getLogger(McpClientService.class);
  private static final String TRANSPORT_STDIO = "stdio";
  private static final String REDIRECT_DISABLED_HINT = "http";
  private static final int MAX_RESPONSE_BYTES = 8 * 1024 * 1024;
  private static final int ENDPOINT_SUMMARY_LIMIT = 200;

  private final McpConfigLoader configLoader;
  private final Function<McpServerConfig, McpSyncClient> clientFactory;
  private final McpServerConfigStore configStore;
  private final CredentialResolver credentialResolver;
  private final McpFailureSummarizer failureSummarizer;
  private final com.sableos.core.security.SensitiveDataSanitizer sanitizer;
  private final HttpClientStreamableHttpTransportFactory httpTransportFactory;
  private final Clock clock;
  private final Consumer<String> urlSandboxCheck;

  /** 服务名 → 连接句柄（含归属工具名与状态）。 */
  private final ConcurrentMap<String, ManagedServer> servers = new ConcurrentHashMap<>();

  /** 服务名 → 分段锁。 */
  private final ConcurrentMap<String, ReentrantLock> locks = new ConcurrentHashMap<>();

  private final ToolRegistry registry;

  /** 生产装配：stdio 子进程工厂；远端传输由默认工厂构建。 */
  public McpClientService(McpConfigLoader configLoader, ToolRegistry registry) {
    this(
        configLoader,
        McpClientService::defaultStdioClient,
        registry,
        null,
        null,
        null,
        new HttpClientStreamableHttpTransportFactory(),
        Clock.systemUTC(),
        url -> {});
  }

  /** 测试装配：注入 mock 客户端工厂，不真起子进程、不碰网。 */
  public McpClientService(
      McpConfigLoader configLoader, Function<McpServerConfig, McpSyncClient> clientFactory) {
    this(
        configLoader,
        clientFactory,
        null,
        null,
        null,
        null,
        new HttpClientStreamableHttpTransportFactory(),
        Clock.systemUTC(),
        url -> {});
  }

  /** 028 完整装配（远端 + 状态权威源）。 */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：全部参数均为注入的协作者引用（ToolRegistry / McpServerConfigStore 等），"
              + "本类不返回它们也不暴露其内部集合；共享同一实例是装配层的设计目标。"
              + "撤销条件：新增暴露这些字段的 getter 或 public 字段。")
  public McpClientService(
      McpConfigLoader configLoader,
      Function<McpServerConfig, McpSyncClient> clientFactory,
      ToolRegistry registry,
      McpServerConfigStore configStore,
      CredentialResolver credentialResolver,
      McpFailureSummarizer failureSummarizer,
      HttpClientStreamableHttpTransportFactory httpTransportFactory,
      Clock clock,
      Consumer<String> urlSandboxCheck) {
    this(
        configLoader,
        clientFactory,
        registry,
        configStore,
        credentialResolver,
        failureSummarizer,
        null,
        httpTransportFactory,
        clock,
        urlSandboxCheck);
  }

  /**
   * 028 完整装配 + 工具输出脱敏器。
   *
   * <p>{@code sanitizer} 必须与 {@code failureSummarizer} 用同一个实例：它同时服务于连接失败摘要与 {@link McpToolAdapter}
   * 的工具输出——否则远端 401/500 响应体里回显的 {@code Authorization} 头会原样进入 {@code ToolResult} 与模型上下文。
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：全部参数均为注入的协作者引用（ToolRegistry / McpServerConfigStore 等），"
              + "本类不返回它们也不暴露其内部集合；共享同一实例是装配层的设计目标。"
              + "撤销条件：新增暴露这些字段的 getter 或 public 字段。")
  public McpClientService(
      McpConfigLoader configLoader,
      Function<McpServerConfig, McpSyncClient> clientFactory,
      ToolRegistry registry,
      McpServerConfigStore configStore,
      CredentialResolver credentialResolver,
      McpFailureSummarizer failureSummarizer,
      com.sableos.core.security.SensitiveDataSanitizer sanitizer,
      HttpClientStreamableHttpTransportFactory httpTransportFactory,
      Clock clock,
      Consumer<String> urlSandboxCheck) {
    this.configLoader = configLoader;
    this.clientFactory = clientFactory;
    this.registry = registry;
    this.configStore = configStore;
    this.credentialResolver = credentialResolver;
    this.failureSummarizer =
        failureSummarizer == null ? new McpFailureSummarizer(null) : failureSummarizer;
    this.sanitizer = sanitizer;
    this.httpTransportFactory =
        httpTransportFactory == null
            ? new HttpClientStreamableHttpTransportFactory()
            : httpTransportFactory;
    this.clock = clock == null ? Clock.systemUTC() : clock;
    this.urlSandboxCheck = urlSandboxCheck == null ? url -> {} : urlSandboxCheck;
  }

  // ---------------------------------------------------------------- 启动连接（既有 API）

  /** 连接所有已配置 server 并注册其工具；单个 server 失败只 WARN 跳过，不影响其余与启动。 */
  public void connectAll(ToolRegistry targetRegistry) {
    if (targetRegistry == null) {
      LOG.warn("未装配 ToolRegistry，跳过全部 MCP 连接");
      return;
    }
    for (McpServerConfig config : loadYamlConfigs()) {
      McpServerDefinition definition = toDefinition(config, McpServerSource.YAML_FILE);
      ManagedServer managed = new ManagedServer(definition, null);
      servers.put(config.name(), managed);
      // 028：YAML 的 enabled 必须生效（旧实现硬编码 true，disabled 服务仍会启动子进程）。
      connect(targetRegistry, managed, definition.enabled());
    }
    // 再合并数据库配置（同名覆盖 YAML）。
    for (McpServerDefinition definition : loadDatabaseDefinitions()) {
      ManagedServer previous = servers.get(definition.name());
      if (previous != null) {
        // 同名的 YAML 定义被覆盖：先关掉它的连接，否则句柄永久泄漏。
        disconnectLocked(previous);
        LOG.info("MCP 服务 {} 由数据库配置覆盖 YAML 定义", safe(definition.name()));
      }
      ManagedServer managed = new ManagedServer(definition, null);
      servers.put(definition.name(), managed);
      connect(targetRegistry, managed, definition.enabled());
    }
  }

  /** {@code connectAll} 永不抛出：YAML 结构错或 DB 不可用只记 WARN，其余服务照常。 */
  private List<McpServerConfig> loadYamlConfigs() {
    try {
      List<McpServerConfig> configs = configLoader.load();
      return configs == null ? List.of() : configs;
    } catch (RuntimeException loadFailure) {
      LOG.warn("MCP YAML 配置读取失败，跳过文件来源：{}", safe(loadFailure.getMessage()));
      return List.of();
    }
  }

  /** 同上：数据库来源读取失败不外抛。 */
  private List<McpServerDefinition> loadDatabaseDefinitions() {
    if (configStore == null) {
      return List.of();
    }
    try {
      List<McpServerDefinition> definitions = configStore.listAll();
      return definitions == null ? List.of() : definitions;
    } catch (RuntimeException loadFailure) {
      LOG.warn("MCP 数据库配置读取失败，跳过数据库来源：{}", safe(loadFailure.getMessage()));
      return List.of();
    }
  }

  // ---------------------------------------------------------------- McpServerRegistry

  @Override
  public List<McpStatusSnapshot> listStatuses() {
    List<McpStatusSnapshot> snapshots = new ArrayList<>(servers.size());
    for (ManagedServer managed : servers.values()) {
      snapshots.add(managed.snapshot());
    }
    snapshots.sort(Comparator.comparing(McpStatusSnapshot::serverName));
    return List.copyOf(snapshots);
  }

  @Override
  public Optional<McpStatusSnapshot> findStatus(String serverName) {
    ManagedServer managed = servers.get(serverName);
    return managed == null ? Optional.empty() : Optional.of(managed.snapshot());
  }

  @Override
  public List<McpServerDefinition> listDefinitions() {
    List<McpServerDefinition> definitions = new ArrayList<>(servers.size());
    for (ManagedServer managed : servers.values()) {
      definitions.add(managed.definition);
    }
    definitions.sort(Comparator.comparing(McpServerDefinition::name));
    return List.copyOf(definitions);
  }

  @Override
  public Optional<McpServerDefinition> findDefinition(String serverName) {
    ManagedServer managed = servers.get(serverName);
    return managed == null ? Optional.empty() : Optional.of(managed.definition);
  }

  /**
   * 新增或更新数据库托管的配置。
   *
   * <p><b>先落库再连接</b>：库写失败直接抛，不建立「内存有、库里没有」的假配置（重启即丢）。{@code connectNow=false} 或 {@code
   * enabled=false} 时状态停在 {@code UNCHECKED}，不发起任何网络 IO。
   */
  @Override
  public McpStatusSnapshot upsertServer(McpServerDefinition definition, boolean connectNow) {
    if (configStore == null) {
      throw new IllegalStateException("MCP 配置存储未装配，无法保存服务定义");
    }
    McpServerDefinition persisted = configStore.save(definition);
    ManagedServer managed;
    ReentrantLock lock = lockFor(persisted.name());
    lock.lock();
    try {
      ManagedServer existing = servers.get(persisted.name());
      if (existing == null) {
        managed = new ManagedServer(persisted, null);
        servers.put(persisted.name(), managed);
      } else {
        // 换配置先断开旧连接，避免旧 client 泄漏。
        disconnectLocked(existing);
        existing.definition = persisted;
        existing.configVersion.incrementAndGet();
        existing.credentialStatus = CredentialStatus.NOT_REQUIRED;
        existing.status = McpServerStatus.UNCHECKED;
        existing.failure = null;
        managed = existing;
      }
    } finally {
      lock.unlock();
    }
    if (connectNow && persisted.enabled()) {
      connect(registry, managed, true);
    }
    return managed.snapshot();
  }

  @Override
  public McpStatusSnapshot refreshServer(String serverName) {
    ManagedServer managed = requireServer(serverName);
    managed.configVersion.incrementAndGet();
    connect(registry, managed, managed.definition.enabled());
    return managed.snapshot();
  }

  @Override
  public List<McpStatusSnapshot> refreshAll() {
    List<McpStatusSnapshot> snapshots = new ArrayList<>();
    for (ManagedServer managed : servers.values()) {
      snapshots.add(refreshServer(managed.definition.name()));
    }
    return List.copyOf(snapshots);
  }

  @Override
  public McpStatusSnapshot disconnectServer(String serverName) {
    ManagedServer managed = requireServer(serverName);
    ReentrantLock lock = lockFor(serverName);
    lock.lock();
    try {
      disconnectLocked(managed);
    } finally {
      lock.unlock();
    }
    return managed.snapshot();
  }

  /**
   * 断连、注销归属工具并删除数据库配置。
   *
   * <p>若 YAML 中仍有同名定义，删除覆盖层后回退到 YAML 定义并按需重连（research D-06：删除覆盖层可恢复 YAML）。
   */
  @Override
  public void removeServer(String serverName) {
    ReentrantLock lock = lockFor(serverName);
    lock.lock();
    try {
      ManagedServer managed = servers.get(serverName);
      if (managed == null) {
        return;
      }
      disconnectLocked(managed);
      if (registry != null) {
        registry.unregisterServerTools(serverName);
      }
      if (configStore != null) {
        configStore.deleteByName(serverName);
      }
      servers.remove(serverName);
    } finally {
      lock.unlock();
    }
    restoreYamlFallback(serverName);
  }

  /** 删除 DATABASE 覆盖层后，同名 YAML 定义重新生效（无则什么都不做）。 */
  private void restoreYamlFallback(String serverName) {
    for (McpServerConfig config : loadYamlConfigs()) {
      if (!serverName.equals(config.name())) {
        continue;
      }
      McpServerDefinition definition = toDefinition(config, McpServerSource.YAML_FILE);
      ManagedServer managed = new ManagedServer(definition, null);
      servers.put(serverName, managed);
      connect(registry, managed, definition.enabled());
      LOG.info("MCP 服务 {} 已回退到 YAML 定义", safe(serverName));
      return;
    }
  }

  @Override
  public Optional<String> ownerServerOfTool(String toolName) {
    if (registry == null) {
      return Optional.empty();
    }
    return registry.ownerServerOf(toolName);
  }

  // ---------------------------------------------------------------- 连接与断开

  private void connect(ToolRegistry targetRegistry, ManagedServer managed, boolean enabled) {
    ReentrantLock lock = lockFor(managed.definition.name());
    lock.lock();
    try {
      managed.touchChecked(clock.instant());
      if (!enabled) {
        disconnectLocked(managed);
        managed.status = McpServerStatus.UNCHECKED;
        managed.failure = null;
        return;
      }
      if (managed.definition.transport() == McpTransportType.STREAMABLE_HTTP) {
        connectRemote(targetRegistry, managed);
      } else {
        connectStdio(targetRegistry, managed);
      }
    } finally {
      lock.unlock();
    }
  }

  private void connectStdio(ToolRegistry targetRegistry, ManagedServer managed) {
    McpServerConfig config = toConfig(managed.definition);
    Integer toolCount = 0;
    try {
      McpSyncClient client = clientFactory.apply(config);
      client.initialize();
      List<McpSchema.Tool> tools = client.listTools().tools();
      managed.client = client;
      if (targetRegistry != null) {
        List<com.sableos.core.tool.SableTool> adapters = new ArrayList<>(tools.size());
        for (McpSchema.Tool tool : tools) {
          // 三参构造：工具输出与异常同样脱敏（远端错误体可能回显 Authorization 头）。
          adapters.add(new McpToolAdapter(client, tool, sanitizer));
        }
        List<String> registered =
            targetRegistry.registerMcpTools(managed.definition.name(), adapters);
        toolCount = registered.size();
      }
      managed.status = McpServerStatus.AVAILABLE;
      managed.failure = null;
      managed.loadedToolCount = toolCount;
      managed.loadedToolNames = toolNamesOf(targetRegistry, managed.definition.name());
      LOG.info("MCP server {} 已注册 {} 个工具", safe(managed.definition.name()), toolCount);
    } catch (RuntimeException e) {
      markFailed(managed, targetRegistry, e);
    }
  }

  private void connectRemote(ToolRegistry targetRegistry, ManagedServer managed) {
    String url = managed.definition.url();
    CredentialStatus credentialStatus = credentialStatusOf(managed.definition);
    if (credentialStatus == CredentialStatus.MISSING) {
      // 凭据引用配置了但解析不到：不发外部请求，直接判 UNCONFIGURED。
      disconnectLocked(managed);
      managed.status = McpServerStatus.UNCONFIGURED;
      managed.failure = failureSummarizer.summarize(new IllegalStateException("凭据引用未配置"));
      managed.credentialStatus = CredentialStatus.MISSING;
      managed.loadedToolCount = 0;
      managed.loadedToolNames = List.of();
      return;
    }
    try {
      urlSandboxCheck.accept(url);
    } catch (RuntimeException sandboxRejection) {
      markFailed(managed, targetRegistry, sandboxRejection);
      return;
    }
    try {
      HttpClientStreamableHttpTransport transport =
          httpTransportFactory.build(managed.definition, credentialResolver);
      McpSyncClient client =
          McpClient.sync(transport)
              .requestTimeout(Duration.ofMillis(managed.definition.readTimeoutMs()))
              .initializationTimeout(Duration.ofMillis(managed.definition.connectTimeoutMs()))
              .build();
      client.initialize();
      List<McpSchema.Tool> tools = client.listTools().tools();
      managed.client = client;
      int toolCount = 0;
      if (targetRegistry != null) {
        // env: 凭据只在连接时才能解析出明文；把本服务的 secret 追加进脱敏集合，
        // 保证远端 401/500 回显的 token 也会被替换成 [REDACTED]。
        com.sableos.core.security.SensitiveDataSanitizer effectiveSanitizer = sanitizer;
        if (sanitizer != null && credentialResolver != null) {
          Optional<String> secret = resolveSecret(managed.definition);
          if (secret.isPresent()) {
            effectiveSanitizer = sanitizer.withAdditionalSecrets(List.of(secret.get()));
          }
        }
        List<com.sableos.core.tool.SableTool> adapters = new ArrayList<>(tools.size());
        for (McpSchema.Tool tool : tools) {
          adapters.add(new McpToolAdapter(client, tool, effectiveSanitizer));
        }
        toolCount = targetRegistry.registerMcpTools(managed.definition.name(), adapters).size();
      }
      managed.status = McpServerStatus.AVAILABLE;
      managed.credentialStatus = credentialStatus;
      managed.failure = null;
      managed.loadedToolCount = toolCount;
      managed.loadedToolNames = toolNamesOf(targetRegistry, managed.definition.name());
      LOG.info("远端 MCP server {} 已注册 {} 个工具", safe(managed.definition.name()), toolCount);
    } catch (RuntimeException e) {
      markFailed(managed, targetRegistry, e);
    }
  }

  private void markFailed(ManagedServer managed, ToolRegistry targetRegistry, Throwable error) {
    managed.status = McpServerStatus.UNREACHABLE;
    managed.failure = failureSummarizer.summarize(error);
    // 401 / 403 说明凭据确实配了但被拒，快照应报 CONFIGURED 而不是沿用 NOT_REQUIRED。
    if (managed.definition.credentialRef() != null
        && !managed.definition.credentialRef().isBlank()) {
      managed.credentialStatus = credentialStatusOf(managed.definition);
    }
    managed.loadedToolCount = 0;
    managed.loadedToolNames = List.of();
    closeQuietly(managed.client);
    managed.client = null;
    if (targetRegistry != null) {
      targetRegistry.markServerUnavailable(managed.definition.name());
    }
    LOG.warn("MCP server {} 连接失败：{}", safe(managed.definition.name()), safe(managed.failure));
  }

  /** 调用方必须已持有 {@link #lockFor(String)} 的锁。 */
  private void disconnectLocked(ManagedServer managed) {
    closeQuietly(managed.client);
    managed.client = null;
    if (registry != null) {
      registry.markServerUnavailable(managed.definition.name());
    }
    if (managed.status == McpServerStatus.AVAILABLE) {
      managed.status = McpServerStatus.UNREACHABLE;
      managed.failure = "已手动断开连接";
    }
    managed.loadedToolCount = 0;
    managed.loadedToolNames = List.of();
  }

  private static void closeQuietly(McpSyncClient client) {
    if (client == null) {
      return;
    }
    try {
      client.closeGracefully();
    } catch (RuntimeException ignored) {
      LOG.debug("MCP 客户端关闭失败（忽略）");
    }
  }

  private ManagedServer requireServer(String serverName) {
    ManagedServer managed = servers.get(serverName);
    if (managed == null) {
      throw new IllegalArgumentException("MCP 服务不存在: " + serverName);
    }
    return managed;
  }

  private ReentrantLock lockFor(String serverName) {
    return locks.computeIfAbsent(serverName, name -> new ReentrantLock());
  }

  private CredentialStatus credentialStatusOf(McpServerDefinition definition) {
    if (credentialResolver == null
        || definition.credentialRef() == null
        || definition.credentialRef().isBlank()) {
      return CredentialStatus.NOT_REQUIRED;
    }
    return credentialResolver.inspectStatus(definition.credentialRef());
  }

  private Optional<String> resolveSecret(McpServerDefinition definition) {
    if (credentialResolver == null
        || definition.credentialRef() == null
        || definition.credentialRef().isBlank()) {
      return Optional.empty();
    }
    return credentialResolver.resolve(definition.credentialRef());
  }

  private static List<String> toolNamesOf(ToolRegistry registry, String serverName) {
    if (registry == null) {
      return List.of();
    }
    List<String> names = new ArrayList<>();
    for (String name : registry.toolsOfServer(serverName)) {
      if (registry.isAvailable(name)) {
        names.add(name);
      }
    }
    return List.copyOf(names);
  }

  // ---------------------------------------------------------------- 定义 <-> 旧配置

  /** 把 YAML 旧配置映射为统一定义（yaML 基线）。 */
  static McpServerDefinition toDefinition(McpServerConfig config, McpServerSource source) {
    McpTransportType transport;
    try {
      transport = McpTransportType.parse(config.transport());
    } catch (IllegalArgumentException unsupported) {
      transport = McpTransportType.STDIO;
    }
    Instant now = Instant.now();
    return new McpServerDefinition(
        config.name(),
        transport,
        config.enabled(),
        config.command(),
        config.env(),
        config.url(),
        config.credentialRef(),
        config.authHeaderName(),
        config.authScheme(),
        config.connectTimeoutMs(),
        config.readTimeoutMs(),
        source,
        "yaml",
        now,
        now);
  }

  private static McpServerConfig toConfig(McpServerDefinition definition) {
    return new McpServerConfig(
        definition.name(),
        definition.transport().configValue(),
        definition.command(),
        definition.env(),
        definition.url(),
        definition.credentialRef(),
        definition.authHeaderName(),
        definition.authScheme(),
        definition.enabled(),
        definition.connectTimeoutMs(),
        definition.readTimeoutMs());
  }

  /** 端点安全摘要：只保留 scheme://host[:port]/path，剥离 query 与 userinfo。管理视图与状态快照共用同一实现。 */
  public static String endpointSummary(McpServerDefinition definition) {
    if (definition.transport() == McpTransportType.STDIO) {
      String command = definition.command();
      if (command == null || command.isBlank()) {
        return "";
      }
      List<String> parts = List.of(command.trim().split("\\s+"));
      String executable = parts.get(0).replace('\\', '/');
      int slash = executable.lastIndexOf('/');
      String base = slash >= 0 ? executable.substring(slash + 1) : executable;
      return base.length() > ENDPOINT_SUMMARY_LIMIT
          ? base.substring(0, ENDPOINT_SUMMARY_LIMIT)
          : base;
    }
    String url = definition.url();
    if (url == null || url.isBlank()) {
      return "";
    }
    try {
      URI uri = URI.create(url);
      String host = uri.getHost();
      if (host == null) {
        return REDIRECT_DISABLED_HINT + "s";
      }
      int port = uri.getPort();
      String scheme = uri.getScheme() == null ? REDIRECT_DISABLED_HINT : uri.getScheme();
      String path = uri.getPath() == null ? "" : uri.getPath();
      String summary = scheme + "://" + host + (port > 0 ? ":" + port : "") + path;
      return summary.length() > ENDPOINT_SUMMARY_LIMIT
          ? summary.substring(0, ENDPOINT_SUMMARY_LIMIT)
          : summary;
    } catch (IllegalArgumentException malformed) {
      return "";
    }
  }

  /** 默认工厂：stdio 子进程（command 按空白拆分：首段可执行文件、其余为 args）。 */
  public static McpSyncClient defaultStdioClient(McpServerConfig config) {
    List<String> parts = List.of(config.command().split("\\s+"));
    ServerParameters parameters =
        ServerParameters.builder(parts.get(0))
            .args(parts.subList(1, parts.size()))
            .env(config.env())
            .build();
    return McpClient.sync(new StdioClientTransport(parameters, McpJsonDefaults.getMapper()))
        .build();
  }

  /** CRLF 净化（保持 replaceAll 字面形态，findsecbugs 只认这种写法，勿改用 Pattern/Matcher 或双反斜杠）。 */
  private static String safe(String value) {
    return value == null ? "" : value.replaceAll("[\r\n]", "_");
  }

  /** 单个服务的运行态容器。 */
  private static final class ManagedServer {
    private McpServerDefinition definition;
    private McpSyncClient client;
    private volatile McpServerStatus status = McpServerStatus.UNCHECKED;
    private volatile CredentialStatus credentialStatus = CredentialStatus.NOT_REQUIRED;
    private volatile String failure;
    private volatile int loadedToolCount;
    private volatile List<String> loadedToolNames = List.of();
    private volatile Instant lastCheckedAt;
    private final java.util.concurrent.atomic.AtomicLong configVersion =
        new java.util.concurrent.atomic.AtomicLong(1L);

    private ManagedServer(McpServerDefinition definition, McpSyncClient client) {
      this.definition = definition;
      this.client = client;
    }

    private void touchChecked(Instant now) {
      this.lastCheckedAt = now;
    }

    private McpStatusSnapshot snapshot() {
      return new McpStatusSnapshot(
          definition.name(),
          definition.transport(),
          definition.enabled(),
          definition.source(),
          endpointSummary(definition),
          credentialStatus,
          definition.credentialRef(),
          status,
          loadedToolCount,
          loadedToolNames,
          failure,
          lastCheckedAt,
          configVersion.get());
    }
  }

  /**
   * 远端 Streamable HTTP 传输构建器（可测替换点）。
   *
   * <p>{@code Redirect.NEVER} 阻断自动重定向（防 30x 绕过域名白名单）；{@code openConnectionOnStartup(false)} 避免
   * 无状态服务在初始化握手前因主动 GET 建流失败；凭据在请求自定义器内瞬时解析注入。
   */
  public static class HttpClientStreamableHttpTransportFactory {

    /** 构建传输。 */
    public HttpClientStreamableHttpTransport build(
        McpServerDefinition definition, CredentialResolver credentialResolver) {
      URI uri = URI.create(definition.url());
      String scheme = uri.getScheme() == null ? REDIRECT_DISABLED_HINT : uri.getScheme();
      String base = scheme + "://" + uri.getRawAuthority();
      String endpoint =
          (uri.getRawPath() == null || uri.getRawPath().isBlank()) ? "/mcp" : uri.getRawPath();
      if (uri.getRawQuery() != null) {
        endpoint = endpoint + "?" + uri.getRawQuery();
      }
      String endpointPath = endpoint;
      HttpClientStreamableHttpTransport.Builder builder =
          HttpClientStreamableHttpTransport.builder(base)
              .endpoint(endpointPath)
              .customizeClient(
                  http -> {
                    http.followRedirects(HttpClient.Redirect.NEVER);
                    http.connectTimeout(Duration.ofMillis(definition.connectTimeoutMs()));
                  })
              .connectTimeout(Duration.ofMillis(definition.connectTimeoutMs()))
              .openConnectionOnStartup(false)
              .jsonMapper(McpJsonDefaults.getMapper())
              .maxResponseSize(MAX_RESPONSE_BYTES)
              .httpRequestCustomizer(credentialCustomizer(definition, credentialResolver));
      return builder.build();
    }

    /** 每次出站请求时按需注入认证头；无凭据则不注入。 */
    private static McpSyncHttpClientRequestCustomizer credentialCustomizer(
        McpServerDefinition definition, CredentialResolver credentialResolver) {
      return new McpSyncHttpClientRequestCustomizer() {
        @Override
        public void customize(
            HttpRequest.Builder builder,
            String method,
            URI endpoint,
            String body,
            McpTransportContext context) {
          if (credentialResolver == null
              || definition.credentialRef() == null
              || definition.credentialRef().isBlank()) {
            return;
          }
          Optional<String> secret = credentialResolver.resolve(definition.credentialRef());
          if (secret.isEmpty()) {
            return;
          }
          String headerName =
              definition.authHeaderName() == null || definition.authHeaderName().isBlank()
                  ? McpServerDefinition.DEFAULT_AUTH_HEADER
                  : definition.authHeaderName();
          String scheme = definition.authScheme() == null ? "" : definition.authScheme();
          String value = scheme.isBlank() ? secret.get() : scheme + " " + secret.get();
          builder.header(headerName, value);
        }
      };
    }
  }
}
