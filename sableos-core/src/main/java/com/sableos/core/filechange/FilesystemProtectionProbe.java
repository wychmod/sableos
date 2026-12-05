package com.sableos.core.filechange;

import java.nio.file.Path;

/**
 * 探测目标路径所在文件系统的并发保护级别（025）。
 *
 * <p>可注入测试替身以确定性覆盖 TC-025-05 的「无法保护的路径」对照组。
 */
@FunctionalInterface
public interface FilesystemProtectionProbe {

  /**
   * 探测保护级别。
   *
   * @param targetOrExistingAncestor 目标路径，或目标不存在时其已存在的最近祖先目录
   */
  CommitProtectionLevel probe(Path targetOrExistingAncestor);
}
