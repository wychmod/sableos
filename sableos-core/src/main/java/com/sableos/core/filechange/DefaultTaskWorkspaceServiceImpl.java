package com.sableos.core.filechange;

import com.sableos.core.security.AccessAuthorizer;
import com.sableos.core.security.ForbiddenException;
import com.sableos.core.security.Principal;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * {@link TaskWorkspaceService} 的默认实现（025 / FR-006）。
 *
 * <p>默认交付独立受沙箱约束的目录；{@code GIT_WORKTREE} 只在配置启用、源目录是合法本地 Git 仓库且本机可执行 {@code git} 时生效，否则明确 400
 * 告知启用条件。
 *
 * <p>清理前先核查「其他活动引用」与「未提交改动 / 未合入提交」：前者即使 {@code force=true} 也拒绝（不得打断运行中的任务）， 后者只在显式 {@code
 * force=true} 时才强制清理并审计。
 */
public final class DefaultTaskWorkspaceServiceImpl implements TaskWorkspaceService {

  private static final Logger LOG = LoggerFactory.getLogger(DefaultTaskWorkspaceServiceImpl.class);

  private static final Pattern WORKSPACE_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_.-]{0,63}");
  private static final Pattern BASE_REF = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._/+-]{0,127}");
  private static final String GIT_WORKTREE_DISABLED =
      "未启用 Git worktree 隔离工作区（sableos.filechange.git-worktree.enabled=false）";
  private static final String MISSING = "任务工作区不存在";
  private static final String DETAIL_CLEANED = "CLEANED";
  private static final String DETAIL_FORCED = "FORCED_WITH_UNCOMMITTED_CHANGES";
  private static final String DETAIL_CLEANUP_FAILED = "CLEANUP_FAILED";
  private static final String DETAIL_NOTHING_TO_DO = "ALREADY_CLEANED";

  private final TaskWorkspaceStore store;
  private final WorkspaceReferenceChecker referenceChecker;
  private final AccessAuthorizer accessAuthorizer;
  private final Path workspacesRoot;
  private final GitWorktreeOptions gitOptions;
  private final Clock clock;

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification = "确认误报：全部参数都是注入的协作者，本类不暴露它们、也不返回其内部集合。" + "撤销条件：新增暴露这些字段的 getter。")
  public DefaultTaskWorkspaceServiceImpl(
      TaskWorkspaceStore store,
      WorkspaceReferenceChecker referenceChecker,
      AccessAuthorizer accessAuthorizer,
      Path workspacesRoot,
      GitWorktreeOptions gitOptions,
      Clock clock) {
    this.store = Objects.requireNonNull(store, "store 不能为空");
    this.referenceChecker =
        referenceChecker == null ? (workspaceId, excludeRunId) -> List.of() : referenceChecker;
    this.accessAuthorizer = Objects.requireNonNull(accessAuthorizer, "accessAuthorizer 不能为空");
    this.workspacesRoot = Objects.requireNonNull(workspacesRoot, "workspacesRoot 不能为空");
    this.gitOptions = gitOptions == null ? GitWorktreeOptions.disabled() : gitOptions;
    this.clock = clock == null ? Clock.systemUTC() : clock;
  }

  @Override
  public TaskWorkspace createOrBind(CreateTaskWorkspaceCommand command, Principal principal) {
    Objects.requireNonNull(command, "command 不能为空");
    Principal owner = accessAuthorizer.requireAuthenticated(principal);
    String workspaceId = requireWorkspaceId(command.workspaceId());
    TaskWorkspaceType type =
        command.requestedType() == null ? TaskWorkspaceType.DIRECTORY : command.requestedType();
    Optional<TaskWorkspace> existing = store.findById(workspaceId);
    if (existing.isPresent()) {
      return rebind(existing.get(), command, type);
    }
    if (type == TaskWorkspaceType.GIT_WORKTREE) {
      requireGitWorktreeEnabled();
    }
    Path root = createRoot(workspaceId, type, command);
    Instant now = Instant.now(clock);
    TaskWorkspace workspace =
        new TaskWorkspace(
            workspaceId,
            command.workOrderId(),
            command.runId(),
            command.sessionId(),
            owner.id(),
            type,
            root,
            type == TaskWorkspaceType.GIT_WORKTREE ? realOrNull(command.sourceRepoPath()) : null,
            type == TaskWorkspaceType.GIT_WORKTREE ? baseRef(command) : null,
            type == TaskWorkspaceType.GIT_WORKTREE ? branchName(workspaceId) : null,
            TaskWorkspaceStatus.ACTIVE,
            null,
            null,
            now,
            now,
            null);
    store.insert(workspace);
    LOG.info(
        "任务工作区已创建: workspaceId={} type={} root={}",
        sanitize(workspaceId),
        sanitize(type.name()),
        sanitize(FilePaths.normalize(root)));
    return workspace;
  }

  @Override
  public Optional<TaskWorkspace> get(String workspaceId, Principal principal) {
    Principal current = accessAuthorizer.requireAuthenticated(principal);
    Optional<TaskWorkspace> found = store.findById(workspaceId);
    found.ifPresent(workspace -> requireOwner(workspace, current));
    return found;
  }

  @Override
  public WorkspaceCleanupResult cleanup(String workspaceId, boolean force, Principal principal) {
    Principal current = accessAuthorizer.requireAuthenticated(principal);
    TaskWorkspace workspace =
        store.findById(workspaceId).orElseThrow(() -> new IllegalArgumentException(MISSING));
    requireOwner(workspace, current);
    if (workspace.status() == TaskWorkspaceStatus.CLEANED) {
      return new WorkspaceCleanupResult(
          workspaceId,
          TaskWorkspaceStatus.CLEANED,
          true,
          List.of(),
          List.of(),
          0,
          DETAIL_NOTHING_TO_DO);
    }
    List<String> references = referenceChecker.findActiveReferences(workspaceId, workspace.runId());
    if (!references.isEmpty()) {
      throw blocked(
          workspace,
          WorkspaceCleanupBlockedException.ACTIVE_REFERENCES_EXIST,
          references,
          List.of(),
          0);
    }
    List<String> dirty = dirtyFiles(workspace);
    int unmerged = unmergedCommits(workspace);
    boolean pendingChanges = !dirty.isEmpty() || unmerged > 0;
    if (!force && pendingChanges) {
      throw blocked(
          workspace,
          WorkspaceCleanupBlockedException.UNCOMMITTED_CHANGES_EXIST,
          List.of(),
          dirty,
          unmerged);
    }
    return performCleanup(workspace, force, dirty, unmerged, pendingChanges, current);
  }

  private WorkspaceCleanupResult performCleanup(
      TaskWorkspace workspace,
      boolean force,
      List<String> dirty,
      int unmerged,
      boolean pendingChanges,
      Principal current) {
    try {
      if (workspace.type() == TaskWorkspaceType.GIT_WORKTREE
          && workspace.sourceRepoPath() != null) {
        GitWorktreeOperations.removeWorktree(
            workspace.sourceRepoPath(), workspace.rootPath(), true, gitOptions.commandTimeout());
      }
      deleteRecursively(workspace.rootPath());
      store.updateStatus(
          workspace.workspaceId(),
          TaskWorkspaceStatus.CLEANED,
          force && pendingChanges ? DETAIL_FORCED : DETAIL_CLEANED,
          current.id(),
          Instant.now(clock));
      return new WorkspaceCleanupResult(
          workspace.workspaceId(),
          TaskWorkspaceStatus.CLEANED,
          true,
          List.of(),
          dirty,
          unmerged,
          DETAIL_CLEANED);
    } catch (IOException | IllegalStateException e) {
      store.updateStatus(
          workspace.workspaceId(),
          TaskWorkspaceStatus.CLEANUP_FAILED,
          DETAIL_CLEANUP_FAILED,
          current.id(),
          Instant.now(clock));
      LOG.warn("任务工作区清理失败: workspaceId={}", sanitize(workspace.workspaceId()));
      return new WorkspaceCleanupResult(
          workspace.workspaceId(),
          TaskWorkspaceStatus.CLEANUP_FAILED,
          false,
          List.of(),
          dirty,
          unmerged,
          DETAIL_CLEANUP_FAILED);
    }
  }

  private WorkspaceCleanupBlockedException blocked(
      TaskWorkspace workspace,
      String reasonCode,
      List<String> references,
      List<String> dirty,
      int unmerged) {
    WorkspaceCleanupResult result =
        new WorkspaceCleanupResult(
            workspace.workspaceId(),
            workspace.status(),
            false,
            references,
            dirty,
            unmerged,
            reasonCode);
    return new WorkspaceCleanupBlockedException(workspace.workspaceId(), reasonCode, result);
  }

  private TaskWorkspace rebind(
      TaskWorkspace existing, CreateTaskWorkspaceCommand command, TaskWorkspaceType type) {
    boolean same =
        existing.type() == type
            && Objects.equals(existing.workOrderId(), command.workOrderId())
            && Objects.equals(existing.runId(), command.runId())
            && Objects.equals(existing.sessionId(), command.sessionId());
    if (!same || existing.status() != TaskWorkspaceStatus.ACTIVE) {
      throw new WorkspaceConflictException(existing.workspaceId());
    }
    return existing;
  }

  private Path createRoot(
      String workspaceId, TaskWorkspaceType type, CreateTaskWorkspaceCommand command) {
    try {
      Files.createDirectories(workspacesRoot);
      Path root = workspacesRoot.resolve(workspaceId);
      if (type == TaskWorkspaceType.GIT_WORKTREE) {
        Path repo = realOrNull(command.sourceRepoPath());
        if (repo == null) {
          throw new IllegalArgumentException("GIT_WORKTREE 工作区必须提供 sourceRepoPath");
        }
        requireRepoAllowed(repo);
        requireBaseRefSafe(baseRef(command));
        GitWorktreeOperations.addWorktree(
            repo, root, branchName(workspaceId), baseRef(command), gitOptions.commandTimeout());
      } else {
        Files.createDirectories(root);
      }
      Path real = root.toRealPath();
      if (store.findActiveByRootPath(FilePaths.normalize(real)).isPresent()) {
        throw new WorkspaceConflictException(workspaceId);
      }
      return real;
    } catch (IOException e) {
      throw new IllegalStateException("创建任务工作区目录失败", e);
    }
  }

  /**
   * 源仓库必须在部署者显式白名单内。
   *
   * <p>{@code git worktree add} 会以该仓库为 cwd 执行，并触发它的 {@code post-checkout} 钩子——把任意路径交给已认证主体等于
   * 主机上的任意仓库读取 + 钩子执行。白名单为空即全部拒绝（fail-closed）。
   */
  private void requireRepoAllowed(Path repo) {
    String normalized = FilePaths.normalize(repo.toAbsolutePath().normalize());
    for (String allowed : gitOptions.allowedRepoRoots()) {
      if (allowed == null || allowed.isBlank()) {
        continue;
      }
      String prefix = FilePaths.normalize(Path.of(allowed).toAbsolutePath().normalize());
      if (normalized.equals(prefix) || normalized.startsWith(prefix + "/")) {
        return;
      }
    }
    throw new IllegalArgumentException(
        "sourceRepoPath 不在 sableos.filechange.git-worktree.allowed-repo-roots 白名单内");
  }

  /** 基线引用是独立 argv token，必须挡掉「以 {@code -} 开头」这种 git 选项注入，并限制字符集。 */
  private static void requireBaseRefSafe(String baseRef) {
    if (!BASE_REF.matcher(baseRef).matches()) {
      throw new IllegalArgumentException("baseRef 只允许字母、数字与 . _ / - 且不得以 - 开头");
    }
  }

  private List<String> dirtyFiles(TaskWorkspace workspace) {
    if (workspace.type() != TaskWorkspaceType.GIT_WORKTREE) {
      return List.of();
    }
    return GitWorktreeOperations.statusPorcelain(workspace.rootPath(), gitOptions.commandTimeout());
  }

  private int unmergedCommits(TaskWorkspace workspace) {
    if (workspace.type() != TaskWorkspaceType.GIT_WORKTREE) {
      return 0;
    }
    return GitWorktreeOperations.unmergedCommitCount(
        workspace.rootPath(), workspace.baseRef(), gitOptions.commandTimeout());
  }

  private void requireGitWorktreeEnabled() {
    if (!gitOptions.enabled()) {
      throw new IllegalArgumentException(GIT_WORKTREE_DISABLED);
    }
    if (!GitWorktreeOperations.isGitAvailable(gitOptions.commandTimeout())) {
      throw new IllegalArgumentException("本机不可执行 git，无法创建 Git worktree 工作区");
    }
  }

  private static void requireOwner(TaskWorkspace workspace, Principal current) {
    if (current.isAdmin()) {
      return;
    }
    if (!Objects.equals(workspace.ownerPrincipalId(), current.id())) {
      throw new ForbiddenException("Access denied");
    }
  }

  private static String requireWorkspaceId(String workspaceId) {
    if (workspaceId == null || !WORKSPACE_ID.matcher(workspaceId).matches()) {
      throw new IllegalArgumentException("workspaceId 必须匹配 [A-Za-z0-9][A-Za-z0-9_.-]{0,63}");
    }
    return workspaceId;
  }

  private static Path realOrNull(String path) {
    if (path == null || path.isBlank()) {
      return null;
    }
    try {
      return Path.of(path).toRealPath();
    } catch (IOException e) {
      return null;
    }
  }

  private static String baseRef(CreateTaskWorkspaceCommand command) {
    return command.baseRef() == null || command.baseRef().isBlank() ? "HEAD" : command.baseRef();
  }

  private String branchName(String workspaceId) {
    return gitOptions.branchPrefix() + workspaceId;
  }

  private static void deleteRecursively(Path root) throws IOException {
    if (!Files.exists(root)) {
      return;
    }
    try (Stream<Path> walk = Files.walk(root)) {
      for (Path path : walk.sorted(Comparator.reverseOrder()).toList()) {
        Files.deleteIfExists(path);
      }
    }
  }

  private static String sanitize(String value) {
    return value == null ? null : value.replaceAll("[\r\n]", "_");
  }
}
