package com.sableos.core.filechange;

/**
 * 409 — {@code workspaceId} 已被另一份活动配置占用，或活动根目录已被其他工作区绑定（025）。
 *
 * <p>message 固定话术，不回显调用方参数。
 */
public class WorkspaceConflictException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  private final String workspaceId;

  public WorkspaceConflictException(String workspaceId) {
    super("任务工作区标识或根目录已被其他活动配置占用");
    this.workspaceId = workspaceId;
  }

  public String workspaceId() {
    return workspaceId;
  }
}
