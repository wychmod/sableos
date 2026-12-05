package com.sableos.core.filechange;

import java.nio.file.FileSystems;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.util.ArrayList;
import java.util.List;

/**
 * 交互 / 无人值守 / 显式版本校验路径与快照上限策略（025）。
 *
 * <p>{@link VersionCheckMode} 决策优先级：目标不存在 → {@code MUST_NOT_EXIST}；命中 {@code
 * version-checked-generated-paths} → {@code REQUIRE_VERSION_MATCH}（优先级高于无人值守覆盖）；命中 {@code
 * unattended-overwrite-paths} → {@code UNATTENDED_OVERWRITE}；交互且要求先读 → {@code
 * REQUIRE_VERSION_MATCH}； 其余（定时等无人值守入口）→ {@code UNATTENDED_OVERWRITE}。
 */
public final class FileChangePolicy {

  private static final String SEPARATOR = "/";

  /**
   * 受保护提交允许读取的既有目标体积上限（32 MiB）。
   *
   * <p>提交器要读全文算 diff 与指纹，审批解析器要读同一份全文算绑定串；超过上限的目标一律拒绝（提交器 400、解析器
   * UNRESOLVABLE），两侧共用这一个常量，避免出现「批得出来却提交不了」。
   */
  private static final long MAX_TARGET_BYTES = 33_554_432L;

  private final boolean protectionEnabled;
  private final boolean interactiveWriteRequiresRead;
  private final List<PathMatcher> unattendedOverwrite;
  private final List<PathMatcher> versionCheckedGenerated;
  private final List<String> unprotectedPrefixes;
  private final Path baseDir;
  private final long maxSnapshotBytes;
  private final OversizedSnapshotBehavior oversizedBehavior;
  private final int maxDiffPreviewBytes;
  private final int maxTrackedVersionsPerSession;

  public FileChangePolicy(
      boolean protectionEnabled,
      boolean interactiveWriteRequiresRead,
      List<String> unattendedOverwritePaths,
      List<String> versionCheckedGeneratedPaths,
      List<String> unprotectedPaths,
      Path baseDir,
      long maxSnapshotBytes,
      OversizedSnapshotBehavior oversizedBehavior,
      int maxDiffPreviewBytes,
      int maxTrackedVersionsPerSession) {
    this.protectionEnabled = protectionEnabled;
    this.interactiveWriteRequiresRead = interactiveWriteRequiresRead;
    this.unattendedOverwrite = compile(unattendedOverwritePaths);
    this.versionCheckedGenerated = compile(versionCheckedGeneratedPaths);
    this.unprotectedPrefixes = normalizePrefixes(unprotectedPaths);
    this.baseDir = baseDir == null ? null : baseDir.toAbsolutePath().normalize();
    this.maxSnapshotBytes = maxSnapshotBytes;
    this.oversizedBehavior =
        oversizedBehavior == null
            ? OversizedSnapshotBehavior.SKIP_SNAPSHOT_NON_ROLLBACKABLE
            : oversizedBehavior;
    this.maxDiffPreviewBytes = maxDiffPreviewBytes;
    this.maxTrackedVersionsPerSession = maxTrackedVersionsPerSession;
  }

  /** 受保护提交总开关（{@code sableos.filechange.enabled}）；关闭时写类工具退回直写。 */
  public boolean protectionEnabled() {
    return protectionEnabled;
  }

  /** 既有目标体积是否在受保护提交可读取的上限内（提交器与审批解析器共用）。 */
  public static boolean isTargetSizeAllowed(long sizeBytes) {
    return sizeBytes < 0 || sizeBytes <= MAX_TARGET_BYTES;
  }

  /** 受保护提交可读取的既有目标体积上限（字节）。 */
  public static long maxTargetBytes() {
    return MAX_TARGET_BYTES;
  }

  /**
   * 决策版本校验模式。
   *
   * @param resolvedRealPath 规范真实路径
   * @param targetExists 目标当前是否存在
   * @param interactive 是否交互入口（CLI / Web 对话）；定时与后台入口传 {@code false}
   */
  public VersionCheckMode resolveMode(
      Path resolvedRealPath, boolean targetExists, boolean interactive) {
    if (!targetExists) {
      return VersionCheckMode.MUST_NOT_EXIST;
    }
    if (matchesAny(versionCheckedGenerated, resolvedRealPath)) {
      return VersionCheckMode.REQUIRE_VERSION_MATCH;
    }
    if (matchesAny(unattendedOverwrite, resolvedRealPath)) {
      return VersionCheckMode.UNATTENDED_OVERWRITE;
    }
    if (interactive && interactiveWriteRequiresRead) {
      return VersionCheckMode.REQUIRE_VERSION_MATCH;
    }
    return VersionCheckMode.UNATTENDED_OVERWRITE;
  }

  /** 路径是否被部署者显式标记为「不受保护共享目录」。 */
  public boolean isUnprotectedPath(Path path) {
    if (unprotectedPrefixes.isEmpty()) {
      return false;
    }
    String normalized = FilePaths.normalize(path.toAbsolutePath().normalize());
    for (String prefix : unprotectedPrefixes) {
      if (normalized.equals(prefix) || normalized.startsWith(prefix + "/")) {
        return true;
      }
    }
    return false;
  }

  public long maxSnapshotBytes() {
    return maxSnapshotBytes;
  }

  public OversizedSnapshotBehavior oversizedSnapshotBehavior() {
    return oversizedBehavior;
  }

  public int maxDiffPreviewBytes() {
    return maxDiffPreviewBytes;
  }

  public int maxTrackedVersionsPerSession() {
    return maxTrackedVersionsPerSession;
  }

  public boolean interactiveWriteRequiresRead() {
    return interactiveWriteRequiresRead;
  }

  private boolean matchesAny(List<PathMatcher> matchers, Path resolvedRealPath) {
    if (matchers.isEmpty()) {
      return false;
    }
    Path absolute = resolvedRealPath.toAbsolutePath().normalize();
    Path relative = baseDir == null ? null : relativize(baseDir, absolute);
    for (PathMatcher matcher : matchers) {
      boolean matchesRelative = relative != null && matcher.matches(relative);
      if (matcher.matches(absolute) || matchesRelative) {
        return true;
      }
    }
    return false;
  }

  private static Path relativize(Path baseDir, Path absolute) {
    try {
      return baseDir.relativize(absolute);
    } catch (IllegalArgumentException e) {
      return null;
    }
  }

  private static List<PathMatcher> compile(List<String> globs) {
    List<PathMatcher> out = new ArrayList<>();
    if (globs == null) {
      return List.copyOf(out);
    }
    for (String glob : globs) {
      if (glob != null && !glob.isBlank()) {
        out.add(FileSystems.getDefault().getPathMatcher("glob:" + glob));
      }
    }
    return List.copyOf(out);
  }

  private static List<String> normalizePrefixes(List<String> paths) {
    List<String> out = new ArrayList<>();
    if (paths == null) {
      return List.copyOf(out);
    }
    for (String path : paths) {
      if (path != null && !path.isBlank()) {
        String normalized = FilePaths.normalize(Path.of(path).toAbsolutePath().normalize());
        while (normalized.length() > 1 && normalized.endsWith(SEPARATOR)) {
          normalized = normalized.substring(0, normalized.length() - 1);
        }
        out.add(normalized);
      }
    }
    return List.copyOf(out);
  }
}
