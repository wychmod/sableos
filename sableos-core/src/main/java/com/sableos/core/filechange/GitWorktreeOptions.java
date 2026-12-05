package com.sableos.core.filechange;

import java.time.Duration;

/**
 * 条件式 Git worktree 选项（025）。
 *
 * @param enabled 是否启用；关闭时 {@code GIT_WORKTREE} 请求直接 400
 * @param commandTimeout 单条 git 命令超时上限
 * @param branchPrefix 自动创建的工作树分支名前缀
 */
public record GitWorktreeOptions(boolean enabled, Duration commandTimeout, String branchPrefix) {

  public static final String DEFAULT_BRANCH_PREFIX = "sableos/task-";
  public static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(30);

  /** 默认关闭。 */
  public static GitWorktreeOptions disabled() {
    return new GitWorktreeOptions(false, DEFAULT_TIMEOUT, DEFAULT_BRANCH_PREFIX);
  }
}
