package com.sableos.core.task;

/** 404 — 目标共享任务不存在（024）。message 固定话术，不回显调用方输入。 */
public final class TaskNotFoundException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  private final String taskId;

  public TaskNotFoundException(String taskId) {
    super("共享任务不存在");
    this.taskId = taskId;
  }

  /** 目标任务标识（只进日志，不进响应体）。 */
  public String taskId() {
    return taskId;
  }
}
