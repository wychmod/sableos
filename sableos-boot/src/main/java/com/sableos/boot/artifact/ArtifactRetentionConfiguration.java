package com.sableos.boot.artifact;

import com.sableos.boot.filechange.FileChangeProperties;
import com.sableos.core.artifact.ArtifactCategory;
import com.sableos.core.artifact.ArtifactCleanupGate;
import com.sableos.core.artifact.ArtifactCleanupService;
import com.sableos.core.artifact.ArtifactContentReader;
import com.sableos.core.artifact.ArtifactDerivedStateListener;
import com.sableos.core.artifact.ArtifactFileStore;
import com.sableos.core.artifact.ArtifactIds;
import com.sableos.core.artifact.ArtifactRetentionPolicy;
import com.sableos.core.artifact.ArtifactSourceRunLookup;
import com.sableos.core.artifact.ArtifactStore;
import com.sableos.core.artifact.DefaultArtifactCleanupServiceImpl;
import com.sableos.core.artifact.DefaultTemporaryArtifactRegistry;
import com.sableos.core.artifact.RegistrySnapshotArtifactRegistry;
import com.sableos.core.filechange.SnapshotArtifactRegistry;
import com.sableos.core.run.RunRecord;
import com.sableos.core.run.RunStatus;
import com.sableos.core.run.RunStore;
import com.sableos.core.security.AccessAuthorizer;
import com.sableos.storage.artifact.ArtifactCleanupItemRepository;
import com.sableos.storage.artifact.ArtifactCleanupRunRepository;
import com.sableos.storage.artifact.ArtifactProtectedReferenceRepository;
import com.sableos.storage.artifact.JpaArtifactStore;
import com.sableos.storage.artifact.TemporaryArtifactRepository;
import com.sableos.tool.artifact.ManagedArtifactStorage;
import com.sableos.tool.sandbox.Sandbox;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.EnumMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 034 临时产物保留与清理的装配根。
 *
 * <p>受管目录一律落在 {@code workspace.root} 下（{@code artifacts/...} 与 025 的快照根），不污染业务仓库目录。清理执行器独立于 Agent
 * 调用执行器，也不新增第二个 {@code TaskDecorator}：主体与链路在任务内部显式安装。
 */
@Configuration
@EnableConfigurationProperties(ArtifactRetentionProperties.class)
public class ArtifactRetentionConfiguration {

  private static final Logger LOG = LoggerFactory.getLogger(ArtifactRetentionConfiguration.class);

  /** 本进程实例标识：启动对账据此区分「旧实例遗留」与「本进程活动」资格。 */
  public record ArtifactRuntimeIdentity(String id) {}

  /** 工作区标识：配置优先，否则按工作区根推导（跨重启稳定；HTTP 请求不能提供该值）。 */
  public record ArtifactWorkspaceKey(String value) {}

  @Bean
  public ArtifactRuntimeIdentity artifactRuntimeIdentity() {
    return new ArtifactRuntimeIdentity("rt-" + UUID.randomUUID().toString().replace("-", ""));
  }

  @Bean
  public ArtifactWorkspaceKey artifactWorkspaceKey(
      ArtifactRetentionProperties properties, @Value("${workspace.root:.sableos}") String root) {
    if (properties.workspaceKey() != null && !properties.workspaceKey().isBlank()) {
      return new ArtifactWorkspaceKey(properties.workspaceKey().trim());
    }
    String normalized = Path.of(root).toAbsolutePath().normalize().toString();
    String digest = ArtifactIds.sha256Hex(normalized.getBytes(StandardCharsets.UTF_8));
    return new ArtifactWorkspaceKey("ws-" + digest.substring(0, 16));
  }

  @Bean
  public ArtifactRetentionPolicy artifactRetentionPolicy(
      ArtifactRetentionProperties properties, ObjectProvider<Clock> clockProvider) {
    Map<ArtifactCategory, Duration> ttls = new EnumMap<>(ArtifactCategory.class);
    ttls.put(ArtifactCategory.TOOL_RESULT_CACHE, properties.retention().toolResultCache());
    ttls.put(ArtifactCategory.TASK_SNAPSHOT, properties.retention().taskSnapshot());
    ttls.put(ArtifactCategory.PREFLIGHT_ARTIFACT, properties.retention().preflightArtifact());
    return new ArtifactRetentionPolicy(ttls, clockProvider.getIfAvailable(Clock::systemUTC));
  }

  /** 类别受管根与受控删除实现；沙箱缺省一律拒绝（fail-closed）。 */
  @Bean
  public ArtifactFileStore artifactFileStore(
      ObjectProvider<FileChangeProperties> fileChangePropertiesProvider,
      ObjectProvider<Sandbox> sandboxProvider,
      @Value("${workspace.root:.sableos}") String workspaceRoot) {
    Path workspace = Path.of(workspaceRoot).toAbsolutePath().normalize();
    return new ManagedArtifactStorage(
        workspace,
        snapshotRoot(fileChangePropertiesProvider.getIfAvailable(), workspace),
        sandboxProvider.getIfAvailable());
  }

  @Bean
  public ArtifactStore artifactStore(
      TemporaryArtifactRepository artifactRepository,
      ArtifactProtectedReferenceRepository referenceRepository,
      ArtifactCleanupRunRepository runRepository,
      ArtifactCleanupItemRepository itemRepository,
      ObjectProvider<ArtifactDerivedStateListener> listenerProvider,
      ArtifactWorkspaceKey workspaceKey,
      ArtifactRuntimeIdentity runtimeIdentity,
      ObjectProvider<Clock> clockProvider) {
    return new JpaArtifactStore(
        artifactRepository,
        referenceRepository,
        runRepository,
        itemRepository,
        listenerProvider.getIfAvailable(),
        workspaceKey.value(),
        runtimeIdentity.id(),
        clockProvider.getIfAvailable(Clock::systemUTC));
  }

  @Bean
  public DefaultTemporaryArtifactRegistry temporaryArtifactRegistry(
      ArtifactStore artifactStore,
      ArtifactFileStore artifactFileStore,
      ArtifactWorkspaceKey workspaceKey,
      ObjectProvider<Clock> clockProvider) {
    return new DefaultTemporaryArtifactRegistry(
        artifactStore,
        artifactFileStore,
        workspaceKey.value(),
        clockProvider.getIfAvailable(Clock::systemUTC));
  }

  /** 025 窄端口：写前快照登记与回退引用走同一门禁。 */
  @Bean
  public SnapshotArtifactRegistry snapshotArtifactRegistry(
      DefaultTemporaryArtifactRegistry registry,
      ObjectProvider<FileChangeProperties> fileChangePropertiesProvider,
      @Value("${workspace.root:.sableos}") String workspaceRoot) {
    Path workspace = Path.of(workspaceRoot).toAbsolutePath().normalize();
    return new RegistrySnapshotArtifactRegistry(
        registry, snapshotRoot(fileChangePropertiesProvider.getIfAvailable(), workspace));
  }

  /** 019 外置派生缓存读取口。 */
  @Bean
  public ArtifactContentReader artifactContentReader(DefaultTemporaryArtifactRegistry registry) {
    return registry::readText;
  }

  /** 019 外置派生缓存发布口：超过阈值的工具结果落盘为 {@code TOOL_RESULT_CACHE} 产物后登记。 */
  @Bean
  public com.sableos.core.prompt.ToolResultCachePublisher artifactToolResultCachePublisher(
      ArtifactFileStore artifactFileStore,
      DefaultTemporaryArtifactRegistry registry,
      ArtifactRetentionPolicy policy,
      org.springframework.transaction.PlatformTransactionManager transactionManager) {
    return new ArtifactToolResultCachePublisher(
        artifactFileStore, registry, policy, transactionManager);
  }

  /**
   * 生产端派生状态回写：确认缺失后把 019 的派生缓存标 {@code CACHE_EXPIRED}，原引用与原会话历史保留。
   *
   * <p>用 {@link ObjectProvider} 延迟取 {@code ToolResultRefStore}，避免「登记 → 读取口 → 引用存储」的构造环。
   */
  @Bean
  public ArtifactDerivedStateListener artifactDerivedStateListener(
      ObjectProvider<com.sableos.core.prompt.ToolResultRefStore> refStoreProvider) {
    return artifact -> {
      if (artifact.category() != ArtifactCategory.TOOL_RESULT_CACHE) {
        return;
      }
      com.sableos.core.prompt.ToolResultRefStore refStore = refStoreProvider.getIfAvailable();
      if (refStore != null) {
        refStore.markCacheExpiredByArtifactId(artifact.artifactId());
      }
    };
  }

  /** 无运行存储时 fail-closed：来源运行一律按受保护处理；未知运行同样保留。 */
  @Bean
  public ArtifactSourceRunLookup artifactSourceRunLookup(
      ObjectProvider<RunStore> runStoreProvider) {
    RunStore runStore = runStoreProvider.getIfAvailable();
    if (runStore == null) {
      return ArtifactSourceRunLookup.PROTECT_ALL;
    }
    return runId ->
        runId == null
            || runId.isBlank()
            || runStore
                .findById(runId)
                .map(RunRecord::status)
                .map(ArtifactRetentionConfiguration::isActive)
                .orElse(true);
  }

  @Bean
  public ArtifactCleanupGate artifactCleanupGate() {
    return ArtifactCleanupGate.NONE;
  }

  /**
   * 清理执行器：每批次一个虚拟线程，不与 Agent 调用执行器共享。
   *
   * <p>不用 {@code Executors.newVirtualThreadPerTaskExecutor()}：P3C 的 {@code ThreadPoolCreationRule}
   * 禁工厂方法。 这里显式给定参数——核心线程 0、队列 {@link SynchronousQueue}（容量恒为 0、直接交接）、无上限最大线程，语义等价于
   * 「每任务一条虚拟线程、来即执行」，且不会出现无界积压。
   */
  @Bean(destroyMethod = "close")
  public ExecutorService artifactCleanupExecutor() {
    return new ThreadPoolExecutor(
        0,
        Integer.MAX_VALUE,
        60L,
        TimeUnit.SECONDS,
        new SynchronousQueue<>(),
        Thread.ofVirtual().name("sableos-artifact-cleanup-", 0).factory());
  }

  @Bean
  public ArtifactCleanupService artifactCleanupService(
      ArtifactStore artifactStore,
      ArtifactFileStore artifactFileStore,
      ArtifactRetentionPolicy artifactRetentionPolicy,
      ArtifactSourceRunLookup artifactSourceRunLookup,
      AccessAuthorizer accessAuthorizer,
      ExecutorService artifactCleanupExecutor,
      ArtifactCleanupGate artifactCleanupGate,
      ArtifactRuntimeIdentity runtimeIdentity) {
    return new DefaultArtifactCleanupServiceImpl(
        artifactStore,
        artifactFileStore,
        artifactRetentionPolicy,
        artifactSourceRunLookup,
        accessAuthorizer,
        artifactCleanupExecutor,
        artifactCleanupGate,
        runtimeIdentity.id());
  }

  /**
   * 启动对账：只补记旧实例遗留的批次与删除资格，不再删除文件。
   *
   * <p>与 018 的 {@code reconcileOrphanedRuns} 同口径：单实例启动即视为上一进程已退出。
   */
  @Bean
  public ApplicationRunner artifactRetentionStartupReconciler(
      ArtifactCleanupService cleanupService) {
    return args -> {
      if (cleanupService instanceof DefaultArtifactCleanupServiceImpl reconciler) {
        int interrupted = reconciler.reconcileOnStartup();
        if (interrupted > 0) {
          LOG.info("临时产物清理启动对账: interruptedRuns={}", interrupted);
        }
      }
    };
  }

  /** 可推进态：只这三种状态会阻止清理。 */
  private static boolean isActive(RunStatus status) {
    return status == RunStatus.ACCEPTED
        || status == RunStatus.RUNNING
        || status == RunStatus.WAITING_INPUT;
  }

  /** 025 快照根：配置优先，缺省与 {@code FileChangeConfiguration} 同一口径。 */
  private static Path snapshotRoot(FileChangeProperties properties, Path workspace) {
    Path snapshots =
        properties == null
                || properties.getSnapshotsRoot() == null
                || properties.getSnapshotsRoot().isBlank()
            ? workspace.resolve(ArtifactCategory.TASK_SNAPSHOT.managedRelativeRoot())
            : Path.of(properties.getSnapshotsRoot());
    return snapshots.toAbsolutePath().normalize();
  }
}
