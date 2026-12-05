package com.sableos.core.filechange;

/**
 * 409 — 目标所在文件系统或共享路径无法提供受并发保护的提交（025 / FR-001）。
 *
 * <p>fail-closed：网络 / 分布式 / FUSE 挂载、锁探测失败、部署者显式标记的受限路径一律拒绝写入， 要求切换至受保护的本地工作区或任务隔离目录。
 */
public class UnprotectedFilesystemException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  private final String reasonCode;

  public UnprotectedFilesystemException(String reasonCode) {
    super("目标所在文件系统或共享目录无法提供受并发保护的提交，请切换至受保护的本地工作区");
    this.reasonCode = reasonCode;
  }

  /**
   * 原因码，如 {@code NETWORK_OR_FUSE_FILESYSTEM} / {@code LOCK_PROBE_FAILED} / {@code
   * CONFIGURED_UNPROTECTED_PATH}。
   */
  public String reasonCode() {
    return reasonCode;
  }
}
