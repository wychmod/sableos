package com.sableos.core.filechange;

import java.nio.file.Path;
import java.util.Optional;

/**
 * 会话级已读 / 已提交文件版本追踪器（025）。
 *
 * <p>内存有界分桶，<b>严禁跨会话共享</b>：会话 A 读到的版本不能成为会话 B 的写入依据。
 */
public interface FileVersionTracker {

  /** 记录或刷新当前会话对某真实路径看到的最新版本（{@code read_file} 或提交成功后调用）。 */
  void record(String sessionId, String runId, FileVersion version);

  /** 查询当前会话针对该规范真实路径已记录的版本。 */
  Optional<TrackedFileVersion> find(String sessionId, Path resolvedRealPath);

  /** 清理会话内存桶（会话归档 / 关闭时可选调用）。 */
  void clearSession(String sessionId);
}
