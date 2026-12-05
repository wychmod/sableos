package com.sableos.core.filechange;

/** 当前路径所在文件系统可提供的并发提交保护级别（025）。 */
public enum CommitProtectionLevel {

  /** Windows 本地 NTFS / ReFS：进程内 {@code ReentrantLock} + 跨进程锁文件 + 目标文件句柄强制排他 {@code FileLock}。 */
  FULL_LOCAL_MANDATORY,

  /** Linux / macOS 本地受支持文件系统：进程内 {@code ReentrantLock} + 跨进程锁文件 + 同目录临时文件 {@code ATOMIC_MOVE}。 */
  FULL_LOCAL_COOPERATIVE,

  /** 网络 / 分布式 / FUSE 共享挂载、锁探测失败或配置标记的受限共享路径：fail-closed 拒绝提交。 */
  UNPROTECTED;

  /** 是否允许进入受保护提交。 */
  public boolean isProtected() {
    return this != UNPROTECTED;
  }
}
