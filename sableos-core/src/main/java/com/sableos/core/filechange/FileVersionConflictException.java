package com.sableos.core.filechange;

/**
 * 409 — 文件已读版本与当前磁盘不匹配，或新建目标已被并发创建（025）。
 *
 * <p>message 固定话术，提示重新读取；<b>不含文件内容与调用方原始路径</b>。
 */
public class FileVersionConflictException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  private final String resolvedRealPath;
  private final String expectedHash;
  private final String actualHash;

  public FileVersionConflictException(
      String resolvedRealPath, String expectedHash, String actualHash) {
    super("目标文件版本已变化，请重新读取后再提交");
    this.resolvedRealPath = resolvedRealPath;
    this.expectedHash = expectedHash;
    this.actualHash = actualHash;
  }

  public String resolvedRealPath() {
    return resolvedRealPath;
  }

  public String expectedHash() {
    return expectedHash;
  }

  public String actualHash() {
    return actualHash;
  }
}
