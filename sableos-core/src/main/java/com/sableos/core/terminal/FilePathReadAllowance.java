package com.sableos.core.terminal;

import java.nio.file.Path;

/**
 * 文件只读白名单判定契约（026，依赖倒置）。
 *
 * <p>生产实现在 {@code sableos-tool}，复用 {@code WhitelistSandbox} 当前生效策略快照；核心阶段不做任何策略分叉。
 * 空配置、不可解析路径或任何异常一律返回 {@code false}（fail-closed）。
 */
@FunctionalInterface
public interface FilePathReadAllowance {

  /** 全部拒绝的默认实现。 */
  FilePathReadAllowance DENY_ALL = path -> false;

  /**
   * 给定绝对路径是否允许读取。
   *
   * @param absolutePath 待判定路径
   * @return 允许返回 true；不确定或异常返回 false
   */
  boolean isReadAllowed(Path absolutePath);
}
