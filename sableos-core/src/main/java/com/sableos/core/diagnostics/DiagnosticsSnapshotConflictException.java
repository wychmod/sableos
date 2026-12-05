package com.sableos.core.diagnostics;

/**
 * 诊断读取期间 Profile 引用连续变化（031）。
 *
 * <p>一次查询最多重读登记表一次；若两次复读都与读取时使用的对象不同，说明配置仍在换代， web 层映射为 409，调用方可手动重试。
 */
public class DiagnosticsSnapshotConflictException extends RuntimeException {

  public DiagnosticsSnapshotConflictException(String message) {
    super(message);
  }
}
