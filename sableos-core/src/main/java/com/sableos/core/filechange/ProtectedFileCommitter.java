package com.sableos.core.filechange;

import java.nio.file.Path;

/**
 * 受并发保护的单操作文件提交器（025 / FR-001 核心执行器）。
 *
 * <p>锁内一次性完成：保护级别核查 → 规范路径双层加锁（{@code ReentrantLock} + OS {@code FileLock}）→ {@code NOFOLLOW_LINKS}
 * 实路径重解析 → {@link PathBoundaryChecker} 二次校验 → {@link FileVersion} 与 {@link ApprovalBinding} 复核 →
 * 写前快照捕获与 034 登记 → 内容变换校验 → 平台受保护物理提交 → {@link FileChangeRecord} 落库与追踪器刷新。
 *
 * <p>全链路<b>严禁</b>使用 {@code synchronized} 包裹任何 I/O 或等待（JDK 21 虚拟线程钉住红线）。
 */
public interface ProtectedFileCommitter {

  /** 读取当前磁盘权威 {@link FileVersion}（经 {@code NOFOLLOW_LINKS} + 祖先 {@code toRealPath()} 解析）。 */
  FileVersion inspect(Path requestedPath);

  /** 执行受并发保护的单操作提交或受保护删除。 */
  FileCommitResult commit(FileCommitRequest request);
}
