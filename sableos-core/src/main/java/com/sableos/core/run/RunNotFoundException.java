package com.sableos.core.run;

/**
 * 404 — 运行不存在。
 *
 * <p>025 的变更查询 / 预览 / 回退需要按 {@code runId} 先定位运行；此前只有 web 侧的 {@code ResourceNotFoundException} 能表达
 * 404，而 core 不能依赖 web。
 */
public class RunNotFoundException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  private final String runId;

  public RunNotFoundException(String runId) {
    super("运行不存在");
    this.runId = runId;
  }

  public String runId() {
    return runId;
  }
}
