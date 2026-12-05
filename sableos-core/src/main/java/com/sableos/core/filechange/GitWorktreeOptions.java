package com.sableos.core.filechange;

import java.time.Duration;
import java.util.List;

/**
 * 条件式 Git worktree 选项（025）。
 *
 * @param enabled 是否启用；关闭时 {@code GIT_WORKTREE} 请求直接 400
 * @param commandTimeout 单条 git 命令超时上限
 * @param branchPrefix 自动创建的工作树分支名前缀
 * @param allowedRepoRoots 允许作为源仓库的根目录白名单；**空列表 = 全部拒绝**（fail-closed）
 */
public record GitWorktreeOptions(
    boolean enabled, Duration commandTimeout, String branchPrefix, List<String> allowedRepoRoots) {

  public static final String DEFAULT_BRANCH_PREFIX = "sableos/task-";
  public static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(30);

  public GitWorktreeOptions {
    allowedRepoRoots = allowedRepoRoots == null ? List.of() : List.copyOf(allowedRepoRoots);
  }

  /** 兼容构造：未配置源仓库白名单（等于全部拒绝）。 */
  public GitWorktreeOptions(boolean enabled, Duration commandTimeout, String branchPrefix) {
    this(enabled, commandTimeout, branchPrefix, List.of());
  }

  /** 默认关闭。 */
  public static GitWorktreeOptions disabled() {
    return new GitWorktreeOptions(false, DEFAULT_TIMEOUT, DEFAULT_BRANCH_PREFIX, List.of());
  }
}
