package com.sableos.core.eval;

import com.sableos.core.filechange.CreateTaskWorkspaceCommand;
import com.sableos.core.filechange.TaskWorkspace;
import com.sableos.core.filechange.TaskWorkspaceService;
import com.sableos.core.filechange.TaskWorkspaceType;
import com.sableos.core.security.Principal;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

/**
 * 单题的隔离工作区（059 FR-003 / FR-004）。
 *
 * <p>每题一个独立目录，经 025 {@code TaskWorkspaceService} 的<b>普通目录模式</b>创建并绑定到本题 {@code runId}； 目录根由 {@code
 * sableos.filechange.workspaces-root}（缺省 {@code
 * <workspace.root>/workspaces}）决定，不另设评测专用根——配置两份只会造出「配了却没生效」。 该根必须同时纳入沙箱文件白名单，否则评测整集记 {@code
 * ERROR}。样本从仓库只读复制进来，源文件不写、不移动。
 *
 * <p>为什么不用 Git worktree：样本是「复制进去的只读文件」，没有版本控制语义；普通目录同样受 {@code Sandbox} 与 {@code
 * TaskWorkspaceContext} 约束，隔离强度足够且不需要真实仓库。
 */
final class EvalWorkspace implements AutoCloseable {

  private final Path root;
  private final TaskWorkspace workspace;
  private final TaskWorkspaceService workspaces;
  private final Principal owner;
  private final String sampleSha256;

  private EvalWorkspace(
      Path root,
      TaskWorkspace workspace,
      TaskWorkspaceService workspaces,
      Principal owner,
      String sampleSha256) {
    this.root = root;
    this.workspace = workspace;
    this.workspaces = workspaces;
    this.owner = owner;
    this.sampleSha256 = sampleSha256;
  }

  /**
   * 为一道题准备独立工作区并复制样本。
   *
   * @param question 题目
   * @param runId 本题运行标识（工作区绑定到它）
   * @param sessionId 本题会话标识
   * @param repositoryRoot 样本来源解析根
   * @param service 025 工作区服务
   * @param owner 工作区属主（本地操作者）
   * @return 已就绪的隔离工作区
   * @throws EvalFixtureException 源文件缺失或超限（环境故障，题目记 {@code ERROR}）
   * @throws RuntimeException 工作区目录创建失败（同样记 {@code ERROR}）
   */
  static EvalWorkspace prepare(
      EvalQuestion question,
      String runId,
      String sessionId,
      Path repositoryRoot,
      TaskWorkspaceService service,
      Principal owner) {
    Objects.requireNonNull(question, "question 不能为空");
    Objects.requireNonNull(service, "TaskWorkspaceService 不能为空");
    String workspaceId = "eval-" + safeSegment(runId);
    TaskWorkspace workspace =
        service.createOrBind(
            new CreateTaskWorkspaceCommand(
                workspaceId, null, runId, sessionId, TaskWorkspaceType.DIRECTORY, null, null),
            owner);
    Path root = workspace.rootPath().toAbsolutePath().normalize();
    try {
      String fingerprint = copyFixtures(question.fixtures(), repositoryRoot, root);
      return new EvalWorkspace(root, workspace, service, owner, fingerprint);
    } catch (RuntimeException failure) {
      // 工作区行与目录在复制失败前就已创建：必须在这里收回，否则 fixture ERROR 会留下孤儿工作区。
      release(workspace, service, owner, root);
      throw failure;
    }
  }

  /** 工作区根目录（绝对路径）。 */
  Path root() {
    return root;
  }

  /** 复制进去的样本的 SHA-256 拼接指纹；无样本时为空字符串。 */
  String sampleSha256() {
    return sampleSha256;
  }

  /** 025 行记录（供 {@code RuntimeContextSnapshot} 安装任务边界）。 */
  TaskWorkspace record() {
    return workspace;
  }

  /**
   * 复制样本到工作区。源文件只读复制：先检查字节上限，再写目标，绝不写源。
   *
   * @param fixtures 样本声明
   * @param repositoryRoot 源解析根
   * @param workspaceRoot 目标根
   * @return 复制后样本的 SHA-256 拼接指纹
   * @throws EvalFixtureException 源文件缺失或超限
   */
  private static String copyFixtures(
      List<EvalFixture> fixtures, Path repositoryRoot, Path workspaceRoot) {
    if (fixtures == null || fixtures.isEmpty()) {
      return "";
    }
    StringBuilder fingerprint = new StringBuilder();
    for (EvalFixture fixture : fixtures) {
      Path source = repositoryRoot.resolve(fixture.source()).toAbsolutePath().normalize();
      if (!Files.isRegularFile(source)) {
        throw new EvalFixtureException(fixture.source(), "fixture 源文件不存在：" + fixture.source());
      }
      long size;
      byte[] bytes;
      try {
        size = Files.size(source);
        if (fixture.hasMaxBytes() && size > fixture.maxBytes()) {
          throw new EvalFixtureException(
              fixture.source(), "fixture 源文件超过字节上限（" + size + " > " + fixture.maxBytes() + "）");
        }
        bytes = Files.readAllBytes(source);
      } catch (IOException unreadable) {
        throw new EvalFixtureException(fixture.source(), "fixture 源文件不可读：" + fixture.source());
      }
      Path target = workspaceRoot.resolve(fixture.path()).normalize();
      if (!target.startsWith(workspaceRoot)) {
        throw new EvalFixtureException(fixture.path(), "fixture 目标路径越界：" + fixture.path());
      }
      try {
        Path parent = target.getParent();
        if (parent != null) {
          Files.createDirectories(parent);
        }
        Files.write(target, bytes);
      } catch (IOException writeFailure) {
        throw new EvalFixtureException(fixture.path(), "fixture 复制失败：" + fixture.path());
      }
      fingerprint
          .append(fixture.path())
          .append('=')
          .append(EvalFingerprints.sha256(bytes))
          .append(';');
    }
    return fingerprint.toString();
  }

  @Override
  public void close() {
    release(workspace, workspaces, owner, root);
  }

  private static void release(
      TaskWorkspace workspace, TaskWorkspaceService workspaces, Principal owner, Path root) {
    // 先尽力清理任务工作区（会删目录），失败不抛：清理不能掩盖判定结果。
    if (workspace != null && workspaces != null) {
      try {
        workspaces.cleanup(workspace.workspaceId(), true, owner);
      } catch (RuntimeException ignored) {
        // 目录残留由运维按 workspaceId 处理。
      }
    }
    if (root != null && Files.isDirectory(root)) {
      deleteQuietly(root);
    }
  }

  private static void deleteQuietly(Path directory) {
    try (var stream = Files.walk(directory)) {
      stream
          .sorted(java.util.Comparator.reverseOrder())
          .forEach(
              path -> {
                try {
                  Files.deleteIfExists(path);
                } catch (IOException ignored) {
                  // 单个文件删不掉不影响其余。
                }
              });
    } catch (IOException ignored) {
      // 目录不可遍历：交给运维。
    }
  }

  private static String safeSegment(String value) {
    String cleaned = value == null ? "unknown" : value.replaceAll("[^A-Za-z0-9_.-]", "-");
    return cleaned.isBlank() ? "unknown" : cleaned;
  }

  /** 样本准备失败（源缺失 / 超限）：属于环境故障，题目记 {@code ERROR}。 */
  static final class EvalFixtureException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    EvalFixtureException(String fixture, String message) {
      super("EVAL_FIXTURE_UNAVAILABLE: " + message);
    }
  }
}
