package com.sableos.core.filechange;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * {@link ReadVersionProbe} 的默认实现（044）：按 025 的既有口径读磁盘当前版本。
 *
 * <p>复用 {@link FilePaths#resolveRealPath} 与 {@link FilePaths#sha256}（64 KiB 流式），<b>不再写第二套哈希</b>。
 * 读取前可选地经 {@link PathBoundaryChecker} 走一次沙箱边界校验：当前无权读取（沙箱拒绝 / IO 失败 / 目标不是普通文件）
 * 一律返回空——调用方据此标「无法确认版本」，绝不把「核验不了」当成「文件未变」。
 */
public final class FileSystemReadVersionProbe implements ReadVersionProbe {

  private static final Logger LOG = LoggerFactory.getLogger(FileSystemReadVersionProbe.class);

  /** 可空的读取边界校验器（生产为沙箱 ∩ 活动任务工作区；单测可不带）。 */
  private final PathBoundaryChecker boundaryChecker;

  public FileSystemReadVersionProbe(PathBoundaryChecker boundaryChecker) {
    this.boundaryChecker = boundaryChecker;
  }

  @Override
  public Optional<FileVersion> currentVersion(String realPath) {
    if (realPath == null || realPath.isBlank()) {
      return Optional.empty();
    }
    Path requested;
    try {
      requested = Path.of(realPath);
    } catch (RuntimeException invalidPath) {
      return Optional.empty();
    }
    try {
      Path resolved = FilePaths.resolveRealPath(requested.toAbsolutePath().normalize());
      if (boundaryChecker != null) {
        // 当前权限不覆盖该路径时抛出，按「无法核验」处理（不放大任何边界）。
        boundaryChecker.verifyRead(requested, resolved);
      }
      String normalized = FilePaths.normalize(resolved);
      if (!FilePaths.existsNoFollow(resolved)) {
        return Optional.of(FileVersion.absent(normalized));
      }
      if (!Files.isRegularFile(resolved)) {
        return Optional.empty();
      }
      return Optional.of(
          new FileVersion(
              normalized, true, FilePaths.sha256(resolved), Files.size(resolved), null, null));
    } catch (IOException | RuntimeException unreadable) {
      LOG.debug("读取文件当前版本失败，按无法核验处理: path={}", safe(realPath));
      return Optional.empty();
    }
  }

  /** CRLF 净化（保持 replaceAll 字面形态，findsecbugs 只认这种写法）。 */
  private static String safe(String value) {
    return value == null ? null : value.replaceAll("[\r\n]", "_");
  }
}
