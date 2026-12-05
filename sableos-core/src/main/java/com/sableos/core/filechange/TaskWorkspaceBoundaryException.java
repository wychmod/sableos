package com.sableos.core.filechange;

/**
 * 403 — 文件或目录访问试图越出当前活动任务工作区边界（025 / FR-006）。
 *
 * <p>message 固定话术，不回显调用方路径。
 */
public class TaskWorkspaceBoundaryException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  private final String workspaceId;

  public TaskWorkspaceBoundaryException(String workspaceId) {
    super("目标路径超出当前获准的任务工作区边界");
    this.workspaceId = workspaceId;
  }

  public String workspaceId() {
    return workspaceId;
  }
}
