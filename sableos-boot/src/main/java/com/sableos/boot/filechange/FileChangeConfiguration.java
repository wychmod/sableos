package com.sableos.boot.filechange;

import com.sableos.core.filechange.DefaultFileRollbackServiceImpl;
import com.sableos.core.filechange.DefaultFileVersionTracker;
import com.sableos.core.filechange.DefaultFilesystemProtectionProbe;
import com.sableos.core.filechange.DefaultProtectedFileCommitterImpl;
import com.sableos.core.filechange.DefaultTaskWorkspaceServiceImpl;
import com.sableos.core.filechange.FileChangeAuditSink;
import com.sableos.core.filechange.FileChangePolicy;
import com.sableos.core.filechange.FileChangeStore;
import com.sableos.core.filechange.FileRollbackService;
import com.sableos.core.filechange.FileSnapshotManager;
import com.sableos.core.filechange.FileVersionTracker;
import com.sableos.core.filechange.FilesystemProtectionProbe;
import com.sableos.core.filechange.GitWorktreeOptions;
import com.sableos.core.filechange.PathBoundaryChecker;
import com.sableos.core.filechange.ProtectedFileCommitter;
import com.sableos.core.filechange.SnapshotArtifactRegistry;
import com.sableos.core.filechange.TaskWorkspaceService;
import com.sableos.core.filechange.TaskWorkspaceStore;
import com.sableos.core.filechange.ToolInvocationFileChangeAuditSink;
import com.sableos.core.filechange.UncoveredChangeDetector;
import com.sableos.core.filechange.WorkspaceReferenceChecker;
import com.sableos.core.run.RunStore;
import com.sableos.core.security.AccessAuthorizer;
import com.sableos.core.tool.ToolInvocationAuditor;
import com.sableos.tool.filechange.SandboxPathBoundaryChecker;
import com.sableos.tool.sandbox.Sandbox;
import java.nio.file.Path;
import java.time.Clock;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;

/**
 * 025 文件编辑保护、预览与回退的装配根。
 *
 * <p>锁文件、快照与任务目录一律落在 {@code .sableos/} 下（可被 {@code sableos.filechange.*-root} 覆盖），<b>不污染业务仓库目录</b>。
 *
 * <p>注：{@code ToolInvocationAuditor} 与 {@code RunStore} 用 {@link ObjectProvider} 可选注入——无审计 /
 * 无运行存储的轻量装配下仍能启动。
 */
@Configuration
@EnableConfigurationProperties(FileChangeProperties.class)
public class FileChangeConfiguration {

  @Bean
  public FileChangePolicy fileChangePolicy(
      FileChangeProperties properties,
      @org.springframework.beans.factory.annotation.Value("${workspace.root:.sableos}")
          String workspaceRoot) {
    Path base = Path.of(workspaceRoot).toAbsolutePath().normalize();
    return new FileChangePolicy(
        properties.isEnabled(),
        properties.isInteractiveWriteRequiresRead(),
        properties.getUnattendedOverwritePaths(),
        properties.getVersionCheckedGeneratedPaths(),
        properties.getUnprotectedPaths(),
        base,
        properties.getMaxSnapshotBytes(),
        properties.getOversizedSnapshotBehavior(),
        properties.getMaxDiffPreviewBytes(),
        properties.getMaxTrackedVersionsPerSession());
  }

  /**
   * 活动引用检查器（生产实现）。
   *
   * <p>工作区绑定的运行只要还处在可推进态（{@code ACCEPTED} / {@code RUNNING} / {@code WAITING_INPUT}），清理就必须 409——
   * 没有这个 bean 时清理会落到「零引用」默认实现，等于允许删掉运行中的任务目录。
   *
   * <p>{@code excludeRunId} 只是契约兼容位：生产实现**不排除属主运行**——运行还在推进时谁都不能删它的目录，终态后才放行。
   */
  @Bean
  public WorkspaceReferenceChecker workspaceReferenceChecker(
      TaskWorkspaceStore store, ObjectProvider<RunStore> runStoreProvider) {
    RunStore runStore = runStoreProvider.getIfAvailable();
    return (workspaceId, excludeRunId) -> {
      com.sableos.core.filechange.TaskWorkspace workspace =
          store.findById(workspaceId).orElse(null);
      if (workspace == null || workspace.runId() == null) {
        return java.util.List.of();
      }
      if (runStore == null) {
        // 没有运行存储时无法证明「无引用」，按 fail-closed 处理：拒绝清理。
        return java.util.List.of(workspace.runId());
      }
      return runStore
          .findById(workspace.runId())
          .filter(run -> isActive(run.status()))
          .map(run -> java.util.List.of(run.runId()))
          .orElseGet(java.util.List::of);
    };
  }

  private static boolean isActive(com.sableos.core.run.RunStatus status) {
    return status == com.sableos.core.run.RunStatus.ACCEPTED
        || status == com.sableos.core.run.RunStatus.RUNNING
        || status == com.sableos.core.run.RunStatus.WAITING_INPUT;
  }

  @Bean
  public FilesystemProtectionProbe filesystemProtectionProbe(
      FileChangePolicy policy, FileChangeProperties properties) {
    return new DefaultFilesystemProtectionProbe(policy, properties.getExtraTrustedFsTypes());
  }

  @Bean
  public PathBoundaryChecker pathBoundaryChecker(@Lazy Sandbox sandbox) {
    return new SandboxPathBoundaryChecker(sandbox);
  }

  /**
   * 044：组装期读取「磁盘当前版本」的端口。
   *
   * <p>读取前复用同一条 {@link PathBoundaryChecker}（沙箱白名单 ∩ 活动任务工作区）：权限已被收回时返回空， 由 {@link
   * com.sableos.core.prompt.ReadStalenessChecker} 标「无法确认版本」，不放大任何边界。
   */
  @Bean
  public com.sableos.core.filechange.ReadVersionProbe readVersionProbe(
      PathBoundaryChecker boundaryChecker) {
    return new com.sableos.core.filechange.FileSystemReadVersionProbe(boundaryChecker);
  }

  /**
   * 044：把旧 {@code read_file} 结果与当前文件内容比对的生产实现，注入 {@code PromptBuilder}。
   *
   * <p>未装配时 {@code PromptBuilder} 会把带版本元信息的结果统一标「无法确认版本」——安全侧默认，不会把旧内容当成当前事实。
   */
  @Bean
  public com.sableos.core.prompt.ReadStalenessChecker readStalenessChecker(
      com.sableos.core.filechange.ReadVersionProbe readVersionProbe) {
    return new com.sableos.tool.filechange.SandboxFileReadStalenessChecker(readVersionProbe);
  }

  @Bean
  public FileVersionTracker fileVersionTracker(
      FileChangeProperties properties, ObjectProvider<Clock> clockProvider) {
    return new DefaultFileVersionTracker(
        properties.getMaxTrackedVersionsPerSession(),
        clockProvider.getIfAvailable(Clock::systemUTC));
  }

  @Bean
  public FileSnapshotManager fileSnapshotManager(
      FileChangeProperties properties,
      ObjectProvider<SnapshotArtifactRegistry> registryProvider,
      ObjectProvider<Clock> clockProvider,
      @org.springframework.beans.factory.annotation.Value("${workspace.root:.sableos}")
          String workspaceRoot) {
    Path root =
        properties.getSnapshotsRoot() == null || properties.getSnapshotsRoot().isBlank()
            ? Path.of(workspaceRoot).resolve("file-change-snapshots")
            : Path.of(properties.getSnapshotsRoot());
    return new FileSnapshotManager(
        root.toAbsolutePath().normalize(),
        properties.getMaxSnapshotBytes(),
        properties.getOversizedSnapshotBehavior(),
        registryProvider.getIfAvailable(),
        clockProvider.getIfAvailable(Clock::systemUTC));
  }

  @Bean
  public ProtectedFileCommitter protectedFileCommitter(
      FileChangeStore changeStore,
      FileVersionTracker versionTracker,
      FilesystemProtectionProbe protectionProbe,
      PathBoundaryChecker boundaryChecker,
      FileSnapshotManager snapshotManager,
      FileChangePolicy policy,
      FileChangeProperties properties,
      ObjectProvider<Clock> clockProvider,
      @org.springframework.beans.factory.annotation.Value("${workspace.root:.sableos}")
          String workspaceRoot) {
    Path locksRoot =
        properties.getLocksRoot() == null || properties.getLocksRoot().isBlank()
            ? Path.of(workspaceRoot).resolve("file-change-locks")
            : Path.of(properties.getLocksRoot());
    return new DefaultProtectedFileCommitterImpl(
        changeStore,
        versionTracker,
        protectionProbe,
        boundaryChecker,
        snapshotManager,
        policy,
        locksRoot.toAbsolutePath().normalize(),
        com.sableos.core.filechange.CommitStageHook.NO_OP,
        clockProvider.getIfAvailable(Clock::systemUTC));
  }

  @Bean
  public FileChangeAuditSink fileChangeAuditSink(
      ObjectProvider<ToolInvocationAuditor> auditorProvider) {
    ToolInvocationAuditor auditor = auditorProvider.getIfAvailable();
    return auditor == null
        ? new com.sableos.core.filechange.NoOpFileChangePorts.AuditSink()
        : new ToolInvocationFileChangeAuditSink(auditor);
  }

  @Bean
  public FileRollbackService fileRollbackService(
      FileChangeStore changeStore,
      ProtectedFileCommitter committer,
      FileSnapshotManager snapshotManager,
      ObjectProvider<SnapshotArtifactRegistry> registryProvider,
      ObjectProvider<RunStore> runStoreProvider,
      AccessAuthorizer accessAuthorizer,
      FileChangeAuditSink auditSink,
      ObjectProvider<UncoveredChangeDetector> uncoveredProvider,
      ObjectProvider<Clock> clockProvider) {
    return new DefaultFileRollbackServiceImpl(
        changeStore,
        committer,
        snapshotManager,
        registryProvider.getIfAvailable(),
        runStoreProvider.getIfAvailable(),
        accessAuthorizer,
        auditSink,
        uncoveredProvider.getIfAvailable(),
        clockProvider.getIfAvailable(Clock::systemUTC));
  }

  @Bean
  public TaskWorkspaceService taskWorkspaceService(
      TaskWorkspaceStore store,
      WorkspaceReferenceChecker referenceChecker,
      AccessAuthorizer accessAuthorizer,
      FileChangeProperties properties,
      ObjectProvider<Clock> clockProvider,
      @org.springframework.beans.factory.annotation.Value("${workspace.root:.sableos}")
          String workspaceRoot) {
    Path workspacesRoot =
        properties.getWorkspacesRoot() == null || properties.getWorkspacesRoot().isBlank()
            ? Path.of(workspaceRoot).resolve("workspaces")
            : Path.of(properties.getWorkspacesRoot());
    FileChangeProperties.GitWorktree git = properties.getGitWorktree();
    GitWorktreeOptions options =
        new GitWorktreeOptions(
            git.isEnabled(),
            git.getCommandTimeout(),
            git.getBranchPrefix(),
            git.getAllowedRepoRoots());
    return new DefaultTaskWorkspaceServiceImpl(
        store,
        referenceChecker,
        accessAuthorizer,
        workspacesRoot.toAbsolutePath().normalize(),
        options,
        clockProvider.getIfAvailable(Clock::systemUTC));
  }
}
