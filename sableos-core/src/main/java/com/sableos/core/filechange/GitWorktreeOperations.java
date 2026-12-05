package com.sableos.core.filechange;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 本机 {@code git} 的最小封装（025）：全部用 {@code ProcessBuilder} argv 数组调用，<b>不拼 shell 字符串</b>。
 *
 * <p>只在 {@code sableos.filechange.git-worktree.enabled=true} 且源目录是合法本地 Git 仓库、本机可执行 {@code git}
 * 时生效。
 */
public final class GitWorktreeOperations {

  private static final Logger LOG = LoggerFactory.getLogger(GitWorktreeOperations.class);
  private static final String GIT = "git";
  private static final String NOT_A_REPOSITORY = "源目录不是合法的本地 Git 仓库";
  private static final String GIT_UNAVAILABLE = "本机不可执行 git，无法创建 Git worktree 工作区";

  private GitWorktreeOperations() {}

  /** 本机是否可执行 {@code git}。 */
  public static boolean isGitAvailable(Duration timeout) {
    try {
      return run(List.of(GIT, "--version"), null, timeout).exitCode() == 0;
    } catch (IOException | InterruptedException e) {
      Thread.currentThread().interrupt();
      return false;
    }
  }

  /** 源目录是否为合法本地 Git 仓库（{@code git rev-parse --is-inside-work-tree}）。 */
  public static boolean isGitRepository(Path repo, Duration timeout) {
    if (repo == null || !Files.isDirectory(repo)) {
      return false;
    }
    try {
      GitResult result = run(List.of(GIT, "rev-parse", "--is-inside-work-tree"), repo, timeout);
      return result.exitCode() == 0 && "true".equals(result.stdout().trim());
    } catch (IOException e) {
      return false;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return false;
    }
  }

  /** 创建工作树：{@code git worktree add -b <branch> <root> <baseRef>}。 */
  public static void addWorktree(
      Path repo, Path root, String branch, String baseRef, Duration timeout) {
    requireGitAvailable(timeout);
    if (!isGitRepository(repo, timeout)) {
      throw new IllegalArgumentException(NOT_A_REPOSITORY);
    }
    List<String> argv = new ArrayList<>();
    argv.add(GIT);
    argv.add("worktree");
    argv.add("add");
    argv.add("-b");
    argv.add(branch);
    argv.add(root.toString());
    argv.add(baseRef);
    exec(argv, repo, timeout, "创建 Git worktree 失败");
  }

  /**
   * 未提交改动清单（{@code git status --porcelain} 逐行）。
   *
   * <p>fail-closed：仓库异常（非零退出 / 无法执行）时抛 {@link IllegalStateException}，绝不能把「读不到状态」当成「干净」 ——那样非 force
   * 清理会静默删掉未提交改动。
   */
  public static List<String> statusPorcelain(Path root, Duration timeout) {
    GitResult result =
        runOrThrow(List.of(GIT, "status", "--porcelain"), root, timeout, "读取 git status 失败");
    return result.stdout().lines().filter(line -> !line.isBlank()).toList();
  }

  /**
   * 工作树相对基线的未合入提交数（{@code git rev-list --count <baseRef>..HEAD}）。
   *
   * <p>同样 fail-closed：读不到就抛，不返回 0。
   */
  public static int unmergedCommitCount(Path root, String baseRef, Duration timeout) {
    if (baseRef == null || baseRef.isBlank()) {
      return 0;
    }
    GitResult result =
        runOrThrow(
            List.of(GIT, "rev-list", "--count", baseRef + "..HEAD"), root, timeout, "统计未合入提交失败");
    return Integer.parseInt(result.stdout().trim());
  }

  /** 执行并要求退出码为 0，失败即抛（把「读不到」与「干净」严格区分开）。 */
  private static GitResult runOrThrow(
      List<String> argv, Path cwd, Duration timeout, String failureMessage) {
    try {
      GitResult result = run(argv, cwd, timeout);
      if (result.exitCode() != 0) {
        LOG.warn(
            "{}: exit={} stderr={}",
            sanitize(failureMessage),
            result.exitCode(),
            sanitize(result.stderr()));
        throw new IllegalStateException(failureMessage);
      }
      return result;
    } catch (IOException e) {
      throw new IllegalStateException(failureMessage, e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(failureMessage, e);
    }
  }

  /** 移除工作树：{@code git worktree remove [--force] <root>}。 */
  public static void removeWorktree(Path repo, Path root, boolean force, Duration timeout) {
    List<String> argv = new ArrayList<>();
    argv.add(GIT);
    argv.add("worktree");
    argv.add("remove");
    if (force) {
      argv.add("--force");
    }
    argv.add(root.toString());
    exec(argv, repo, timeout, "移除 Git worktree 失败");
  }

  private static void requireGitAvailable(Duration timeout) {
    if (!isGitAvailable(timeout)) {
      throw new IllegalArgumentException(GIT_UNAVAILABLE);
    }
  }

  private static void exec(List<String> argv, Path cwd, Duration timeout, String failureMessage) {
    try {
      GitResult result = run(argv, cwd, timeout);
      if (result.exitCode() != 0) {
        LOG.warn(
            "{}: exit={} stderr={}",
            sanitize(failureMessage),
            result.exitCode(),
            sanitize(result.stderr()));
        throw new IllegalStateException(failureMessage);
      }
    } catch (IOException e) {
      throw new IllegalStateException(failureMessage, e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(failureMessage, e);
    }
  }

  @SuppressFBWarnings(
      value = "COMMAND_INJECTION",
      justification =
          "确认误报：argv 是固定 git 子命令 + 服务端生成的路径/分支名数组，经 ProcessBuilder 直接 exec，"
              + "不经过 shell、不拼命令字符串，路径里带空格或元字符也只是单个参数。"
              + "撤销条件：改为字符串拼接或经 Runtime.exec(String) 调用。")
  private static GitResult run(List<String> argv, Path cwd, Duration timeout)
      throws IOException, InterruptedException {
    ProcessBuilder builder = new ProcessBuilder(argv);
    if (cwd != null) {
      builder.directory(cwd.toFile());
    }
    Process process = builder.start();
    // 先起两个读取线程再 waitFor：管道缓冲写满时子进程会阻塞，直接 waitFor 会死锁。
    StreamReader stdout = new StreamReader(process.getInputStream());
    StreamReader stderr = new StreamReader(process.getErrorStream());
    Thread outThread = Thread.ofVirtual().start(stdout);
    Thread errThread = Thread.ofVirtual().start(stderr);
    boolean finished = process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS);
    if (!finished) {
      process.destroyForcibly();
      throw new IOException("git 命令超时");
    }
    outThread.join();
    errThread.join();
    return new GitResult(process.exitValue(), stdout.text(), stderr.text());
  }

  /** 把子进程输出流读成字符串（跑在独立虚拟线程上，避免管道写满导致子进程阻塞）。 */
  private static final class StreamReader implements Runnable {

    private final java.io.InputStream stream;
    private volatile String text = "";

    private StreamReader(java.io.InputStream stream) {
      this.stream = stream;
    }

    @Override
    public void run() {
      try (java.io.InputStream in = stream) {
        text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
      } catch (IOException e) {
        text = "";
      }
    }

    private String text() {
      return text;
    }
  }

  private static String sanitize(String value) {
    return value == null ? null : value.replaceAll("[\r\n]", "_");
  }

  private record GitResult(int exitCode, String stdout, String stderr) {}
}
