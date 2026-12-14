package com.sableos.boot.checkpoint;

import com.sableos.core.checkpoint.DefaultResumePreflight;
import com.sableos.core.checkpoint.ResumePreflight;
import com.sableos.core.checkpoint.RunCheckpointService;
import com.sableos.core.checkpoint.RunCheckpointStore;
import com.sableos.core.checkpoint.RunResumePlanner;
import com.sableos.core.run.RunCoordinator;
import com.sableos.core.run.RunStore;
import com.sableos.core.security.SensitiveDataSanitizer;
import com.sableos.core.session.SessionManager;
import com.sableos.core.task.SessionTodoStore;
import com.sableos.storage.checkpoint.JpaRunCheckpointStore;
import com.sableos.storage.checkpoint.RunCheckpointRepository;
import java.time.Clock;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * 057 断点续执行的装配。
 *
 * <p><b>写快照的执行器是独立的</b>：不与 {@code agentCallTaskExecutor} 共用，也不注册第二个 {@code TaskDecorator}（AGENTS.md
 * §5.2）。跨线程的六份上下文由 {@link RunCheckpointService} 自己在提交前 {@code
 * RuntimeContextSnapshot.capture()}、在工作线程 {@code openInCurrentThread()} 恢复，因此这里的线程工厂不需要、也不允许再挂装饰器。
 *
 * <p>不用 {@code Executors.newVirtualThreadPerTaskExecutor()}：P3C 的 {@code ThreadPoolCreationRule}
 * 禁工厂方法。显式给参数——核心线程 0、{@link SynchronousQueue}（容量恒为 0、直接交接）、无上限最大线程——语义上就是「每任务一条虚拟线程、来即执行」，不会无界积压。
 */
@Configuration
public class CheckpointConfiguration {

  /** 快照写入执行器：短任务、可丢、绝不与主路径共享线程。 */
  @Bean(destroyMethod = "close")
  public ExecutorService checkpointExecutor() {
    return new ThreadPoolExecutor(
        0,
        Integer.MAX_VALUE,
        60L,
        TimeUnit.SECONDS,
        new SynchronousQueue<>(),
        Thread.ofVirtual().name("sableos-checkpoint-", 0).factory());
  }

  @Bean
  public RunCheckpointStore runCheckpointStore(
      RunCheckpointRepository repository, PlatformTransactionManager transactionManager) {
    return new JpaRunCheckpointStore(repository, transactionManager);
  }

  /**
   * 快照服务。
   *
   * <p>待办存储与协调器用 {@link ObjectProvider} 可选注入：storage / web 的轻量切片上下文里它们可能缺席，而快照本身仍要能写（只是待办与剩余预算
   * 退化为空值），否则整个上下文起不来。
   */
  @Bean
  public RunCheckpointService runCheckpointService(
      RunCheckpointStore runCheckpointStore,
      ObjectProvider<SessionTodoStore> sessionTodoStore,
      ObjectProvider<RunCoordinator> runCoordinator,
      SensitiveDataSanitizer sensitiveDataSanitizer,
      Clock clock,
      ExecutorService checkpointExecutor) {
    return new RunCheckpointService(
        runCheckpointStore,
        sessionTodoStore.getIfAvailable(),
        runCoordinator.getIfAvailable(),
        sensitiveDataSanitizer,
        clock,
        checkpointExecutor);
  }

  /**
   * 058：恢复前的现场核对（逐项检查 + 首个拦截短路）。
   *
   * <p>只有核对所需的**全部**事实来源都在时才启用真实核对：缺任何一个读取口都会让对应检查项退化为「跳过」，那时「核对通过」就不再等于
   * 「核对过」，恢复入口会误以为现场已被确认。因此依赖不全时整体回落到 057 的 {@link DefaultResumePreflight}，由它只判「能不能恢复」。
   *
   * <p>依赖全部用 {@link ObjectProvider} 取：storage / web 的轻量切片上下文里大部分读取口不存在，而本配置仍要能加载。
   *
   * @param verifierProvider 若上层另有核对器实现，优先使用它
   */
  @Bean
  public ResumePreflight resumePreflight(
      ObjectProvider<com.sableos.core.checkpoint.verify.ResumeVerifier> verifierProvider,
      ObjectProvider<RunStore> runStoreProvider,
      ObjectProvider<SessionManager> sessionManagerProvider,
      ObjectProvider<com.sableos.core.profile.ProfileRegistry> profileRegistryProvider,
      ObjectProvider<com.sableos.core.filechange.TaskWorkspaceStore> workspaceStoreProvider,
      ObjectProvider<com.sableos.core.filechange.FileChangeStore> fileChangeStoreProvider,
      ObjectProvider<com.sableos.core.delegation.WorkOrderStore> workOrderStoreProvider,
      ObjectProvider<SessionTodoStore> todoStoreProvider,
      ObjectProvider<com.sableos.core.tool.ToolAuthorizationService> authorizationProvider,
      ObjectProvider<com.sableos.core.filechange.ReadVersionProbe> probeProvider,
      ObjectProvider<com.sableos.tool.sandbox.Sandbox> sandboxProvider) {
    com.sableos.core.checkpoint.verify.ResumeVerifier verifier = verifierProvider.getIfAvailable();
    if (verifier == null) {
      verifier =
          buildVerifier(
              runStoreProvider.getIfAvailable(),
              sessionManagerProvider.getIfAvailable(),
              profileRegistryProvider.getIfAvailable(),
              workspaceStoreProvider.getIfAvailable(),
              fileChangeStoreProvider.getIfAvailable(),
              workOrderStoreProvider.getIfAvailable(),
              todoStoreProvider.getIfAvailable(),
              authorizationProvider.getIfAvailable(),
              probeProvider.getIfAvailable(),
              sandboxProvider.getIfAvailable());
    }
    return verifier == null
        ? new DefaultResumePreflight()
        : new com.sableos.core.checkpoint.VerifyingResumePreflight(verifier);
  }

  /** 依赖齐全时组装生产核对器；任一读取口缺席返回 null（调用方回落到 057 的默认校验）。 */
  private static com.sableos.core.checkpoint.verify.ResumeVerifier buildVerifier(
      RunStore runStore,
      SessionManager sessionManager,
      com.sableos.core.profile.ProfileRegistry profileRegistry,
      com.sableos.core.filechange.TaskWorkspaceStore workspaceStore,
      com.sableos.core.filechange.FileChangeStore fileChangeStore,
      com.sableos.core.delegation.WorkOrderStore workOrderStore,
      SessionTodoStore todoStore,
      com.sableos.core.tool.ToolAuthorizationService authorizationService,
      com.sableos.core.filechange.ReadVersionProbe probe,
      com.sableos.tool.sandbox.Sandbox sandbox) {
    if (runStore == null
        || sessionManager == null
        || profileRegistry == null
        || workspaceStore == null
        || fileChangeStore == null
        || workOrderStore == null
        || todoStore == null
        || authorizationService == null
        || probe == null) {
      return null;
    }
    return com.sableos.core.checkpoint.verify.DefaultResumeVerifier.standard(
        new com.sableos.core.checkpoint.verify.DefaultResumeFactsCollector(
            runStore,
            sessionManager,
            profileRegistry,
            workspaceStore,
            fileChangeStore,
            workOrderStore,
            todoStore),
        new com.sableos.core.checkpoint.verify.PermissionChecker(
            authorizationService, new SandboxResumeTargetGuard(sandbox)),
        new com.sableos.core.checkpoint.verify.ToolActionChecker(probe));
  }

  /** 057：恢复编排器（只读规划 + 预算继承 + 历史尾部合并）。 */
  @Bean
  public RunResumePlanner runResumePlanner(
      com.sableos.core.profile.ProfileRegistry profileRegistry,
      SessionManager sessionManager,
      RunStore runStore,
      RunCheckpointService runCheckpointService,
      ResumePreflight resumePreflight,
      SensitiveDataSanitizer sensitiveDataSanitizer,
      Clock clock) {
    return new RunResumePlanner(
        profileRegistry,
        sessionManager,
        runStore,
        runCheckpointService,
        resumePreflight,
        sensitiveDataSanitizer,
        clock);
  }

  /**
   * 把快照服务装进运行协调器。
   *
   * <p>协调器不能在自己的 {@code @Bean} 方法里取快照服务：快照服务依赖协调器（读剩余预算与运行元信息），那样就是构造期互引。改由这个 {@link
   * SmartInitializingSingleton} 在所有单例就绪后补装——协调器未安装时断点续执行整体不生效，既有的受理 / 终态 / 取消语义逐项不变。
   */
  @Bean
  public CheckpointInstaller checkpointInstaller(
      RunCoordinator runCoordinator, RunCheckpointService runCheckpointService) {
    return new CheckpointInstaller(runCoordinator, runCheckpointService);
  }

  /** 见 {@link #checkpointInstaller}。 */
  static final class CheckpointInstaller implements SmartInitializingSingleton {

    private final RunCoordinator runCoordinator;
    private final RunCheckpointService runCheckpointService;

    CheckpointInstaller(RunCoordinator runCoordinator, RunCheckpointService runCheckpointService) {
      this.runCoordinator = runCoordinator;
      this.runCheckpointService = runCheckpointService;
    }

    @Override
    public void afterSingletonsInstantiated() {
      runCoordinator.installCheckpointService(runCheckpointService);
    }
  }
}
