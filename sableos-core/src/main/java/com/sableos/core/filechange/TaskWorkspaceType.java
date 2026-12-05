package com.sableos.core.filechange;

/** 任务隔离工作区类型（025）。 */
public enum TaskWorkspaceType {
  /** 独立受沙箱约束的目录（默认）。 */
  DIRECTORY,
  /** 条件启用的 Git worktree（需配置开关 + 合法本地 Git 仓库 + 本机 {@code git}）。 */
  GIT_WORKTREE
}
