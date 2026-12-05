package com.sableos.core.filechange;

import java.nio.file.FileSystems;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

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

  private final boolean interactiveWriteRequiresRead;
  private final List<PathMatcher> unattendedOverwrite;
  private final List<PathMatcher> versionCheckedGenerated;
  private final List<String> unprotectedPrefixes;
  private final Set<String> approvalRequiredTools;
  private final Path baseDir;
  private final long maxSnapshotBytes;
  private final OversizedSnapshotBehavior oversizedBehavior;
  private final int maxDiffPreviewBytes;
  private final int maxTrackedVersionsPerSession;

  public FileChangePolicy(
      boolean interactiveWriteRequiresRead,
      List<String> unattendedOverwritePaths,
      List<String> versionCheckedGeneratedPaths,
      List<String> unprotectedPaths,
      List<String> approvalRequiredTools,
      Path baseDir,
      long maxSnapshotBytes,
      OversizedSnapshotBehavior oversizedBehavior,
      int maxDiffPreviewBytes,
      int maxTrackedVersionsPerSession) {
    this.interactiveWriteRequiresRead = interactiveWriteRequiresRead;
    this.unattendedOverwrite = compile(unattendedOverwritePaths);
    this.versionCheckedGenerated = compile(versionCheckedGeneratedPaths);
    this.unprotectedPrefixes = normalizePrefixes(unprotectedPaths);
    this.approvalRequiredTools =
        approvalRequiredTools == null
            ? Set.of()
            : Set.copyOf(new LinkedHashSet<>(approvalRequiredTools));
    this.baseDir = baseDir == null ? null : baseDir.toAbsolutePath().normalize();
    this.maxSnapshotBytes = maxSnapshotBytes;
    this.oversizedBehavior =
        oversizedBehavior == null
            ? OversizedSnapshotBehavior.SKIP_SNAPSHOT_NON_ROLLBACKABLE
            : oversizedBehavior;
    this.maxDiffPreviewBytes = maxDiffPreviewBytes;
    this.maxTrackedVersionsPerSession = maxTrackedVersionsPerSession;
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

  /** 该工具是否强制经过 022 审批。 */
  public boolean requiresApproval(String toolName) {
    return toolName != null && approvalRequiredTools.contains(toolName);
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
