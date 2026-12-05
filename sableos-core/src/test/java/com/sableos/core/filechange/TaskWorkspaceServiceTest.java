package com.sableos.core.filechange;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.sableos.core.security.DefaultAccessAuthorizer;
import com.sableos.core.security.ForbiddenException;
import com.sableos.core.security.Principal;
import com.sableos.core.security.PrincipalType;
import com.sableos.core.security.UnauthenticatedException;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 025 / TC-025-04：双任务目录隔离、活动引用与未提交改动清理拦截、条件式 Git worktree。
 *
 * <p>边界校验用测试内的任务根交集实现（与生产 {@code SandboxPathBoundaryChecker} 同语义），跨目录写入必须零落盘。
 */
class TaskWorkspaceServiceTest {

  private static final Clock CLOCK =
      Clock.fixed(Instant.parse("2026-03-01T10:00:00Z"), ZoneOffset.UTC);
  private static final Duration GIT_TIMEOUT = Duration.ofSeconds(30);
  private static final String OWNER_ID = "lead";
  private static final String OTHER_ID = "other";
  private static final String RUN_A = "run-a";
  private static final String RUN_B = "run-b";
  private static final String SESSION_A = "web:lead:a";
  private static final String SESSION_B = "web:lead:b";
  private static final String WS_A = "ws-task-a";
  private static final String WS_B = "ws-task-b";
  private static final String WS_GIT = "ws-git-1";
  private static final String README = "README.md";
  private static final String CONTENT_A = "from-A";
  private static final String CONTENT_B = "from-B";
  private static final String DETAIL_ALREADY_CLEANED = "ALREADY_CLEANED";
  private static final String DETAIL_FORCED = "FORCED_WITH_UNCOMMITTED_CHANGES";
  private static final String BRANCH_PREFIX = "sableos/task-";
  private static final long MAX_SNAPSHOT_BYTES = 1_048_576L;
  private static final int MAX_DIFF_PREVIEW_BYTES = 8192;
  private static final int MAX_TRACKED_VERSIONS = 64;

  private static final Principal OWNER = user(OWNER_ID);
  private static final Principal OTHER = user(OTHER_ID);
  private static final Principal ADMIN =
      new Principal("admin", PrincipalType.ADMIN, Set.of(), Set.of());

  @TempDir Path tempDir;

  private InMemoryTaskWorkspaceStore workspaceStore;
  private InMemoryFileChangeStore changeStore;
  private DefaultFileVersionTracker tracker;
  private FileSnapshotManager snapshotManager;
  private FileChangePolicy policy;
  private DefaultProtectedFileCommitterImpl committer;
  private Path root;
  private Path workspacesRoot;

  @BeforeEach
  void setUp() throws IOException {
    root = tempDir.toRealPath();
    workspacesRoot = root.resolve("workspaces");
    workspaceStore = new InMemoryTaskWorkspaceStore();
    changeStore = new InMemoryFileChangeStore();
    tracker = new DefaultFileVersionTracker(MAX_TRACKED_VERSIONS, CLOCK);
    snapshotManager =
        new FileSnapshotManager(
            root.resolve("snapshots"),
            MAX_SNAPSHOT_BYTES,
            OversizedSnapshotBehavior.REJECT_WRITE,
            null,
            CLOCK);
    policy =
        new FileChangePolicy(
            true,
            true,
            List.of(),
            List.of(),
            List.of(),
            root,
            MAX_SNAPSHOT_BYTES,
            OversizedSnapshotBehavior.REJECT_WRITE,
            MAX_DIFF_PREVIEW_BYTES,
            MAX_TRACKED_VERSIONS);
    committer =
        new DefaultProtectedFileCommitterImpl(
            changeStore,
            tracker,
            target -> CommitProtectionLevel.FULL_LOCAL_COOPERATIVE,
            new TaskRootBoundaryChecker(),
            snapshotManager,
            policy,
            root.resolve("locks"),
            CommitStageHook.NO_OP,
            CLOCK);
  }

  private static Principal user(String id) {
    return new Principal(id, PrincipalType.USER, Set.of(), Set.of());
  }

  private static WorkspaceReferenceChecker noReferences() {
    return (workspaceId, excludeRunId) -> List.of();
  }

  private DefaultTaskWorkspaceServiceImpl service(
      GitWorktreeOptions options, WorkspaceReferenceChecker checker) {
    return new DefaultTaskWorkspaceServiceImpl(
        workspaceStore,
        checker,
        new DefaultAccessAuthorizer(false),
        workspacesRoot,
        options,
        CLOCK);
  }

  /** 启用 Git worktree 且只把临时根列入源仓库白名单（空白名单 = 全部拒绝）。 */
  private static GitWorktreeOptions gitOptions(Path allowedRoot) {
    return new GitWorktreeOptions(
        true, GIT_TIMEOUT, BRANCH_PREFIX, List.of(allowedRoot.toString()));
  }

  private static CreateTaskWorkspaceCommand command(
      String workspaceId, String runId, String sessionId, TaskWorkspaceType type) {
    return new CreateTaskWorkspaceCommand(workspaceId, null, runId, sessionId, type, null, null);
  }

  private static FileCommitRequest writeRequest(
      Path target, String runId, String sessionId, String workspaceId, String content) {
    return new FileCommitRequest(
        runId,
        sessionId,
        workspaceId,
        null,
        "write_file",
        FileOperationType.WRITE,
        target,
        VersionCheckMode.MUST_NOT_EXIST,
        null,
        null,
        false,
        before -> new ContentTransformResult(content, "已写入"));
  }

  private void writeInWorkspace(
      TaskWorkspace workspace, String runId, String sessionId, String content) {
    try (TaskWorkspaceContext.Scope ignored = TaskWorkspaceContext.open(workspace)) {
      committer.commit(
          writeRequest(
              workspace.rootPath().resolve(README),
              runId,
              sessionId,
              workspace.workspaceId(),
              content));
    }
  }

  private static void git(Path cwd, String... args) {
    List<String> argv = new ArrayList<>();
    argv.add("git");
    argv.addAll(List.of(args));
    try {
      Process process =
          new ProcessBuilder(argv).directory(cwd.toFile()).redirectErrorStream(true).start();
      String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
      boolean finished = process.waitFor(GIT_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
      if (!finished) {
        process.destroyForcibly();
        throw new IllegalStateException("git 命令超时");
      }
      if (process.exitValue() != 0) {
        throw new IllegalStateException("git 命令失败: " + output);
      }
    } catch (IOException e) {
      throw new UncheckedIOException("git 命令无法启动", e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("git 命令被中断", e);
    }
  }

  private static Path initRepository(Path repo) throws IOException {
    Files.createDirectories(repo);
    git(repo, "init");
    git(repo, "config", "user.email", "sableos-test@example.com");
    git(repo, "config", "user.name", "sableos-test");
    git(repo, "config", "commit.gpgsign", "false");
    Files.writeString(repo.resolve(README), "base");
    git(repo, "add", ".");
    git(repo, "commit", "-m", "init");
    return repo.toRealPath();
  }

  @Test
  @DisplayName("TC-025-04：双任务目录隔离——各自只写获准目录，跨目录写入零落盘")
  void twoTaskWorkspacesStayIsolated() throws Exception {
    DefaultTaskWorkspaceServiceImpl service =
        service(GitWorktreeOptions.disabled(), noReferences());
    TaskWorkspace a =
        service.createOrBind(command(WS_A, RUN_A, SESSION_A, TaskWorkspaceType.DIRECTORY), OWNER);
    TaskWorkspace b =
        service.createOrBind(command(WS_B, RUN_B, SESSION_B, TaskWorkspaceType.DIRECTORY), OWNER);
    assertThat(a.rootPath()).isNotEqualTo(b.rootPath());

    try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
      Future<?> first = workers.submit(() -> writeInWorkspace(a, RUN_A, SESSION_A, CONTENT_A));
      Future<?> second = workers.submit(() -> writeInWorkspace(b, RUN_B, SESSION_B, CONTENT_B));
      first.get(GIT_TIMEOUT.toSeconds(), TimeUnit.SECONDS);
      second.get(GIT_TIMEOUT.toSeconds(), TimeUnit.SECONDS);
    }

    assertThat(Files.readString(a.rootPath().resolve(README))).isEqualTo(CONTENT_A);
    assertThat(Files.readString(b.rootPath().resolve(README))).isEqualTo(CONTENT_B);

    Path escape = a.rootPath().resolve("..").resolve(WS_B).resolve(README);
    try (TaskWorkspaceContext.Scope ignored = TaskWorkspaceContext.open(a)) {
      assertThatThrownBy(
              () ->
                  committer.commit(
                      writeRequest(escape, RUN_A, SESSION_A, WS_A, "overwritten-by-a")))
          .isInstanceOf(TaskWorkspaceBoundaryException.class);
    }
    assertThat(Files.readString(b.rootPath().resolve(README))).isEqualTo(CONTENT_B);
  }

  @Test
  @DisplayName("TC-025-04：其他活动运行仍引用工作区——force=false 与 force=true 均 409 且目录完整保留")
  void activeReferenceBlocksCleanupEvenWhenForced() throws IOException {
    DefaultTaskWorkspaceServiceImpl service =
        service(GitWorktreeOptions.disabled(), (workspaceId, excludeRunId) -> List.of("run-other"));
    TaskWorkspace workspace =
        service.createOrBind(command(WS_A, RUN_A, SESSION_A, TaskWorkspaceType.DIRECTORY), OWNER);
    Files.writeString(workspace.rootPath().resolve(README), CONTENT_A);

    for (boolean force : new boolean[] {false, true}) {
      assertThatThrownBy(() -> service.cleanup(WS_A, force, OWNER))
          .isInstanceOf(WorkspaceCleanupBlockedException.class)
          .satisfies(
              thrown -> {
                WorkspaceCleanupBlockedException blocked =
                    (WorkspaceCleanupBlockedException) thrown;
                assertThat(blocked.reasonCode())
                    .isEqualTo(WorkspaceCleanupBlockedException.ACTIVE_REFERENCES_EXIST);
                assertThat(blocked.result().activeReferenceIds()).containsExactly("run-other");
              });
    }

    assertThat(Files.readString(workspace.rootPath().resolve(README))).isEqualTo(CONTENT_A);
    assertThat(workspaceStore.findById(WS_A).orElseThrow().status())
        .isEqualTo(TaskWorkspaceStatus.ACTIVE);
  }

  @Test
  @DisplayName("TC-025-04：Git worktree 未提交改动——force=false 409 保留改动，force=true 才干净移除并审计")
  void uncommittedChangesBlockCleanupUntilForced() throws Exception {
    assumeTrue(GitWorktreeOperations.isGitAvailable(GIT_TIMEOUT), "本机不可执行 git");
    Path repo = initRepository(root.resolve("repo"));
    DefaultTaskWorkspaceServiceImpl service = service(gitOptions(root), noReferences());
    TaskWorkspace workspace =
        service.createOrBind(
            new CreateTaskWorkspaceCommand(
                WS_GIT,
                null,
                RUN_A,
                SESSION_A,
                TaskWorkspaceType.GIT_WORKTREE,
                repo.toString(),
                null),
            OWNER);
    assertThat(workspace.type()).isEqualTo(TaskWorkspaceType.GIT_WORKTREE);
    assertThat(workspace.branchName()).isEqualTo(BRANCH_PREFIX + WS_GIT);

    Path tracked = workspace.rootPath().resolve(README);
    Files.writeString(tracked, "dirty-change");

    assertThatThrownBy(() -> service.cleanup(WS_GIT, false, OWNER))
        .isInstanceOf(WorkspaceCleanupBlockedException.class)
        .satisfies(
            thrown -> {
              WorkspaceCleanupBlockedException blocked = (WorkspaceCleanupBlockedException) thrown;
              assertThat(blocked.reasonCode())
                  .isEqualTo(WorkspaceCleanupBlockedException.UNCOMMITTED_CHANGES_EXIST);
              assertThat(blocked.result().uncommittedFiles()).isNotEmpty();
            });
    assertThat(Files.readString(tracked)).isEqualTo("dirty-change");

    WorkspaceCleanupResult forced = service.cleanup(WS_GIT, true, OWNER);
    assertThat(forced.cleaned()).isTrue();
    assertThat(forced.status()).isEqualTo(TaskWorkspaceStatus.CLEANED);
    assertThat(Files.exists(workspace.rootPath())).isFalse();
    assertThat(workspaceStore.findById(WS_GIT).orElseThrow().cleanupReason())
        .isEqualTo(DETAIL_FORCED);
  }

  @Test
  @DisplayName("TC-025-04：Git worktree 未启用——GIT_WORKTREE 请求直接 400 且不落任何登记")
  void gitWorktreeDisabledIsRejected() {
    DefaultTaskWorkspaceServiceImpl service =
        service(GitWorktreeOptions.disabled(), noReferences());

    assertThatThrownBy(
            () ->
                service.createOrBind(
                    new CreateTaskWorkspaceCommand(
                        WS_GIT,
                        null,
                        RUN_A,
                        SESSION_A,
                        TaskWorkspaceType.GIT_WORKTREE,
                        root.toString(),
                        null),
                    OWNER))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("未启用");
    assertThat(workspaceStore.findById(WS_GIT)).isEmpty();
  }

  @Test
  @DisplayName("TC-025-04：源目录不是 Git 仓库——启用后仍 400 且不创建工作区目录")
  void nonRepositorySourceIsRejected() throws IOException {
    assumeTrue(GitWorktreeOperations.isGitAvailable(GIT_TIMEOUT), "本机不可执行 git");
    Path plain = Files.createDirectories(root.resolve("plain"));
    DefaultTaskWorkspaceServiceImpl service = service(gitOptions(root), noReferences());

    assertThatThrownBy(
            () ->
                service.createOrBind(
                    new CreateTaskWorkspaceCommand(
                        WS_GIT,
                        null,
                        RUN_A,
                        SESSION_A,
                        TaskWorkspaceType.GIT_WORKTREE,
                        plain.toString(),
                        null),
                    OWNER))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("Git 仓库");
    assertThat(workspaceStore.findById(WS_GIT)).isEmpty();
    assertThat(Files.exists(workspacesRoot.resolve(WS_GIT))).isFalse();
  }

  @Test
  @DisplayName("TC-025-05：源仓库不在白名单内——直接 400（git worktree 会以该仓库为 cwd 并触发其钩子）")
  void sourceRepoOutsideAllowlistIsRejected() throws IOException {
    assumeTrue(GitWorktreeOperations.isGitAvailable(GIT_TIMEOUT), "本机不可执行 git");
    Path repo = initRepository(root.resolve("repo"));
    Path allowedElsewhere = Files.createDirectories(root.resolve("trusted"));
    DefaultTaskWorkspaceServiceImpl service =
        service(
            new GitWorktreeOptions(
                true, GIT_TIMEOUT, BRANCH_PREFIX, List.of(allowedElsewhere.toString())),
            noReferences());

    assertThatThrownBy(
            () ->
                service.createOrBind(
                    new CreateTaskWorkspaceCommand(
                        WS_GIT,
                        null,
                        RUN_A,
                        SESSION_A,
                        TaskWorkspaceType.GIT_WORKTREE,
                        repo.toString(),
                        null),
                    OWNER))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("allowed-repo-roots");
    assertThat(workspaceStore.findById(WS_GIT)).isEmpty();
    assertThat(Files.exists(workspacesRoot.resolve(WS_GIT))).isFalse();
  }

  @Test
  @DisplayName("TC-025-05：空白名单即全部拒绝（fail-closed）")
  void emptyAllowlistDeniesEveryRepository() throws IOException {
    assumeTrue(GitWorktreeOperations.isGitAvailable(GIT_TIMEOUT), "本机不可执行 git");
    Path repo = initRepository(root.resolve("repo"));
    DefaultTaskWorkspaceServiceImpl service =
        service(new GitWorktreeOptions(true, GIT_TIMEOUT, BRANCH_PREFIX), noReferences());

    assertThatThrownBy(
            () ->
                service.createOrBind(
                    new CreateTaskWorkspaceCommand(
                        WS_GIT,
                        null,
                        RUN_A,
                        SESSION_A,
                        TaskWorkspaceType.GIT_WORKTREE,
                        repo.toString(),
                        null),
                    OWNER))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(workspaceStore.findById(WS_GIT)).isEmpty();
  }

  @Test
  @DisplayName("TC-025-05：baseRef 选项注入被拒——以 - 开头的 token 不得当 git 选项")
  void baseRefOptionInjectionIsRejected() throws IOException {
    assumeTrue(GitWorktreeOperations.isGitAvailable(GIT_TIMEOUT), "本机不可执行 git");
    Path repo = initRepository(root.resolve("repo"));
    DefaultTaskWorkspaceServiceImpl service = service(gitOptions(root), noReferences());

    for (String hostile : List.of("--upload-pack=touch /tmp/pwned", "-c", "HEAD; rm -rf /")) {
      assertThatThrownBy(
              () ->
                  service.createOrBind(
                      new CreateTaskWorkspaceCommand(
                          WS_GIT,
                          null,
                          RUN_A,
                          SESSION_A,
                          TaskWorkspaceType.GIT_WORKTREE,
                          repo.toString(),
                          hostile),
                      OWNER))
          .isInstanceOf(IllegalArgumentException.class);
    }
    assertThat(workspaceStore.findById(WS_GIT)).isEmpty();
  }

  @Test
  @DisplayName("TC-025-04：普通目录清理后目录树删除，重复清理幂等返回 ALREADY_CLEANED")
  void directoryCleanupRemovesTreeAndIsIdempotent() throws IOException {
    DefaultTaskWorkspaceServiceImpl service =
        service(GitWorktreeOptions.disabled(), noReferences());
    TaskWorkspace workspace =
        service.createOrBind(command(WS_A, RUN_A, SESSION_A, TaskWorkspaceType.DIRECTORY), OWNER);
    Files.writeString(workspace.rootPath().resolve(README), CONTENT_A);

    WorkspaceCleanupResult first = service.cleanup(WS_A, false, OWNER);
    assertThat(first.cleaned()).isTrue();
    assertThat(first.status()).isEqualTo(TaskWorkspaceStatus.CLEANED);
    assertThat(Files.exists(workspace.rootPath())).isFalse();

    WorkspaceCleanupResult second = service.cleanup(WS_A, false, OWNER);
    assertThat(second.cleaned()).isTrue();
    assertThat(second.detail()).isEqualTo(DETAIL_ALREADY_CLEANED);
  }

  @Test
  @DisplayName("TC-025-04：同 workspaceId 幂等重绑；绑定参数不同则 409")
  void rebindIsIdempotentAndRejectsDifferentBinding() {
    DefaultTaskWorkspaceServiceImpl service =
        service(GitWorktreeOptions.disabled(), noReferences());
    TaskWorkspace created =
        service.createOrBind(command(WS_A, RUN_A, SESSION_A, TaskWorkspaceType.DIRECTORY), OWNER);
    TaskWorkspace rebound =
        service.createOrBind(command(WS_A, RUN_A, SESSION_A, TaskWorkspaceType.DIRECTORY), OWNER);

    assertThat(rebound.rootPath()).isEqualTo(created.rootPath());
    assertThatThrownBy(
            () ->
                service.createOrBind(
                    command(WS_A, RUN_B, SESSION_B, TaskWorkspaceType.DIRECTORY), OWNER))
        .isInstanceOf(WorkspaceConflictException.class);
  }

  @Test
  @DisplayName("TC-025-04：非属主 403、匿名 401、管理员放行")
  void ownershipIsEnforced() {
    DefaultTaskWorkspaceServiceImpl service =
        service(GitWorktreeOptions.disabled(), noReferences());
    service.createOrBind(command(WS_A, RUN_A, SESSION_A, TaskWorkspaceType.DIRECTORY), OWNER);

    assertThatThrownBy(() -> service.get(WS_A, OTHER)).isInstanceOf(ForbiddenException.class);
    assertThatThrownBy(() -> service.cleanup(WS_A, false, OTHER))
        .isInstanceOf(ForbiddenException.class);
    assertThatThrownBy(() -> service.get(WS_A, Principal.ANONYMOUS))
        .isInstanceOf(UnauthenticatedException.class);
    assertThat(service.get(WS_A, ADMIN)).isPresent();
  }

  @Test
  @DisplayName("TC-025-04：workspaceId 必须落在安全目录段内，越界标识直接 400 且零目录创建")
  void unsafeWorkspaceIdIsRejected() {
    DefaultTaskWorkspaceServiceImpl service =
        service(GitWorktreeOptions.disabled(), noReferences());

    for (String candidate : List.of("../escape", "a/b", "", "-leading")) {
      assertThatThrownBy(
              () ->
                  service.createOrBind(
                      new CreateTaskWorkspaceCommand(
                          candidate,
                          null,
                          RUN_A,
                          SESSION_A,
                          TaskWorkspaceType.DIRECTORY,
                          null,
                          null),
                      OWNER))
          .isInstanceOf(IllegalArgumentException.class);
    }
    assertThat(Files.exists(workspacesRoot)).isFalse();
  }

  /** 与生产 {@code SandboxPathBoundaryChecker} 同语义：存在活动任务工作区时强制交集落在其根目录内。 */
  private static final class TaskRootBoundaryChecker implements PathBoundaryChecker {

    @Override
    public void verifyRead(Path requestedPath, Path resolvedRealPath) {
      require(requestedPath);
      require(resolvedRealPath);
    }

    @Override
    public void verifyWrite(Path requestedPath, Path resolvedRealPath) {
      require(requestedPath);
      require(resolvedRealPath);
    }

    private static void require(Path candidate) {
      TaskWorkspace workspace = TaskWorkspaceContext.current();
      if (workspace == null) {
        return;
      }
      Path workspaceRoot = workspace.rootPath().toAbsolutePath().normalize();
      if (!candidate.toAbsolutePath().normalize().startsWith(workspaceRoot)) {
        throw new TaskWorkspaceBoundaryException(workspace.workspaceId());
      }
    }
  }
}
