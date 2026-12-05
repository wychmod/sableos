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
        properties.isInteractiveWriteRequiresRead(),
        properties.getUnattendedOverwritePaths(),
        properties.getVersionCheckedGeneratedPaths(),
        properties.getUnprotectedPaths(),
        properties.getApprovalRequiredTools(),
        base,
        properties.getMaxSnapshotBytes(),
        properties.getOversizedSnapshotBehavior(),
        properties.getMaxDiffPreviewBytes(),
        properties.getMaxTrackedVersionsPerSession());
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
      ObjectProvider<RunStore> runStoreProvider,
      AccessAuthorizer accessAuthorizer,
      FileChangeAuditSink auditSink,
      ObjectProvider<UncoveredChangeDetector> uncoveredProvider,
      ObjectProvider<Clock> clockProvider) {
    return new DefaultFileRollbackServiceImpl(
        changeStore,
        committer,
        snapshotManager,
        runStoreProvider.getIfAvailable(),
        accessAuthorizer,
        auditSink,
        uncoveredProvider.getIfAvailable(),
        clockProvider.getIfAvailable(Clock::systemUTC));
  }

  @Bean
  public TaskWorkspaceService taskWorkspaceService(
      TaskWorkspaceStore store,
      ObjectProvider<WorkspaceReferenceChecker> referenceProvider,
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
        new GitWorktreeOptions(git.isEnabled(), git.getCommandTimeout(), git.getBranchPrefix());
    return new DefaultTaskWorkspaceServiceImpl(
        store,
        referenceProvider.getIfAvailable(),
        accessAuthorizer,
        workspacesRoot.toAbsolutePath().normalize(),
        options,
        clockProvider.getIfAvailable(Clock::systemUTC));
  }
}
