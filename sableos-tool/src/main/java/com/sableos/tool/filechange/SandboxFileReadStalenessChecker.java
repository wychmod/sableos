package com.sableos.tool.filechange;

import com.sableos.core.filechange.FileVersion;
import com.sableos.core.filechange.ReadVersionProbe;
import com.sableos.core.prompt.ReadStalenessChecker;
import java.util.Optional;

/**
 * 组装期旧读取结果核验的生产实现（044）。
 *
 * <p>读盘经 {@link ReadVersionProbe}（内部先过 {@code PathBoundaryChecker}，即沙箱白名单 ∩ 活动任务工作区）——当前无权读 该路径时返回
 * {@link CurrentFile#unverifiable()}，绝不放大边界，也绝不把「核验不了」当成「未变」。
 *
 * <p>去重由调用方负责（{@code PromptBuilder} 在一次组装内按规范化真实路径缓存结论），本类不做缓存。
 */
public final class SandboxFileReadStalenessChecker implements ReadStalenessChecker {

  private final ReadVersionProbe probe;

  public SandboxFileReadStalenessChecker(ReadVersionProbe probe) {
    this.probe = probe;
  }

  @Override
  public CurrentFile currentFile(String realPath) {
    Optional<FileVersion> current = probe.currentVersion(realPath);
    if (current.isEmpty()) {
      return CurrentFile.unverifiable();
    }
    FileVersion version = current.get();
    if (!version.exists()) {
      return CurrentFile.deleted();
    }
    return CurrentFile.present(version.sha256());
  }
}
