package com.sableos.core.eval;

import java.nio.file.Path;

/**
 * 沙箱只读探测端口（059 D-04）。
 *
 * <p>{@code Sandbox} 在 {@code sableos-tool}，core 不能依赖它（宪法原则 VIII / 模块依赖方向）。评测只需要回答一个问题：
 * 「这个路径能不能被读工具读到」。生产实现由装配层用 {@code Sandbox.enforce(FILE_READ, ...)} 包一层 try/catch 给出。
 */
@FunctionalInterface
public interface EvalSandboxProbe {

  /**
   * 该路径是否允许读取。
   *
   * @param path 绝对路径
   * @return 允许返回 true；任何拒绝（含异常）返回 false
   */
  boolean allowsRead(Path path);
}
