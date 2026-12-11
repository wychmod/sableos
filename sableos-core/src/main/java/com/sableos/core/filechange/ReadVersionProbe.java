package com.sableos.core.filechange;

import java.util.Optional;

/**
 * 读取文件「当前版本」的端口（044）。
 *
 * <p>与 025 {@link FileVersionTracker} 分开：tracker 服务「先读后写」，本端口服务「组装提示词时核验旧读取结果是否仍是最新」。
 * 返回空表示<b>当前无权核验或无法读取</b>，调用方必须标「无法确认版本」，不得当成未变。
 */
public interface ReadVersionProbe {

  /**
   * 读当前磁盘版本。
   *
   * @param realPath 读取时记录的规范真实路径（{@link FilePaths#normalize} 口径）
   * @return 当前版本；无法核验时为空
   */
  Optional<FileVersion> currentVersion(String realPath);
}
