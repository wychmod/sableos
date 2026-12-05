package com.sableos.core.filechange;

import java.nio.file.Path;

/**
 * 依赖倒置边界校验接口：解耦 {@code sableos-core} 与 {@code sableos-tool} 的 {@code Sandbox}（025）。
 *
 * <p>生产实现位于 {@code com.sableos.tool.filechange.SandboxPathBoundaryChecker}，内部同时执行：
 *
 * <ol>
 *   <li>{@code sandbox.enforce(FILE_READ / FILE_WRITE, requested)} 与 {@code resolvedReal}；
 *   <li>若 {@code TaskWorkspaceContext.current()} 非空，强制交集落在活动任务目录内。
 * </ol>
 *
 * <p>该接口只允许**收紧**边界，绝不放大沙箱策略。
 */
public interface PathBoundaryChecker {

  /** 读取前校验：requested 与锁内重解析的 resolvedReal 都必须在边界内。 */
  void verifyRead(Path requestedPath, Path resolvedRealPath);

  /** 写入前校验：requested 与锁内重解析的 resolvedReal 都必须在边界内。 */
  void verifyWrite(Path requestedPath, Path resolvedRealPath);
}
