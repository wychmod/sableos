package com.sableos.core.terminal;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * 工作区文件名补全（026）：只列出同时满足「工作区内」与「文件读白名单允许」的真实文件。
 *
 * <p>安全保证：绝对路径与含 {@code ..} 的前缀直接返回空；逐条解析真实路径防符号链接逃逸；跳过数据库与凭据类文件。
 */
public final class WorkspacePathCompleter {

  public static final int DEFAULT_MAX_DEPTH = 6;
  public static final int DEFAULT_MAX_CANDIDATES = 50;

  private static final String SEPARATOR = "/";
  private static final String BACKSLASH = "\\";
  private static final String PARENT_SEGMENT = "..";

  private final Path workspaceRoot;
  private final FilePathReadAllowance readAllowance;
  private final int maxDepth;
  private final int maxCandidates;

  public WorkspacePathCompleter(
      Path workspaceRoot, FilePathReadAllowance readAllowance, int maxDepth, int maxCandidates) {
    if (workspaceRoot == null) {
      throw new IllegalArgumentException("工作区根不能为空");
    }
    this.workspaceRoot = workspaceRoot.toAbsolutePath().normalize();
    this.readAllowance = readAllowance == null ? FilePathReadAllowance.DENY_ALL : readAllowance;
    this.maxDepth = Math.max(maxDepth, 1);
    this.maxCandidates = Math.max(maxCandidates, 1);
  }

  /** 按相对路径前缀返回允许范围内的文件，统一以 {@code /} 分隔并按字典序排序。 */
  public List<String> complete(String prefix) {
    String normalizedPrefix = normalizePrefix(prefix);
    if (normalizedPrefix == null) {
      return List.of();
    }
    if (!Files.isDirectory(workspaceRoot)) {
      return List.of();
    }
    Path realRoot = resolveRealPath(workspaceRoot);
    List<String> matches = new ArrayList<>();
    try (Stream<Path> stream = Files.walk(workspaceRoot, maxDepth)) {
      stream
          .filter(Files::isRegularFile)
          .forEach(
              file -> {
                String relative = relativePath(file);
                if (!relative.startsWith(normalizedPrefix) || isSensitive(relative)) {
                  return;
                }
                Path realFile = resolveRealPath(file);
                if (!realFile.startsWith(realRoot) || !readAllowance.isReadAllowed(realFile)) {
                  return;
                }
                matches.add(relative);
              });
    } catch (IOException | UncheckedIOException failure) {
      // fail-closed：扫描失败不返回任何候选，绝不退化为“全部可见”。
      return List.of();
    }
    matches.sort(String::compareTo);
    return List.copyOf(matches.subList(0, Math.min(matches.size(), maxCandidates)));
  }

  /** 限定到子根（必须仍在当前工作区内），供后续任务工作区切换复用。 */
  public WorkspacePathCompleter scopedTo(Path subWorkspaceRoot) {
    if (subWorkspaceRoot == null) {
      return this;
    }
    Path candidate = subWorkspaceRoot.toAbsolutePath().normalize();
    Path realRoot = resolveRealPath(workspaceRoot);
    Path realCandidate = resolveRealPath(candidate);
    if (!realCandidate.startsWith(realRoot)) {
      throw new IllegalArgumentException("子工作区越出当前工作区");
    }
    return new WorkspacePathCompleter(candidate, readAllowance, maxDepth, maxCandidates);
  }

  private String relativePath(Path file) {
    return workspaceRoot.relativize(file).toString().replace(BACKSLASH, SEPARATOR);
  }

  /**
   * 归一前缀并做边界判定。
   *
   * @return 合法前缀；绝对路径或含 {@code ..} 时返回 {@code null}
   */
  private static String normalizePrefix(String prefix) {
    String normalized = prefix == null ? "" : prefix.trim().replace(BACKSLASH, SEPARATOR);
    if (normalized.startsWith(SEPARATOR) || looksLikeWindowsAbsolute(normalized)) {
      return null;
    }
    for (String segment : normalized.split(SEPARATOR)) {
      if (PARENT_SEGMENT.equals(segment)) {
        return null;
      }
    }
    return normalized;
  }

  private static boolean looksLikeWindowsAbsolute(String value) {
    return value.length() >= 2 && Character.isLetter(value.charAt(0)) && value.charAt(1) == ':';
  }

  @edu.umd.cs.findbugs.annotations.SuppressFBWarnings(
      value = "IMPROPER_UNICODE",
      justification = "只对文件名做 ASCII 后缀/前缀判定；Locale.ROOT 已固定大小写规则，非安全比较。")
  private static boolean isSensitive(String relative) {
    int slash = relative.lastIndexOf(SEPARATOR);
    String name = (slash < 0 ? relative : relative.substring(slash + 1)).toLowerCase(Locale.ROOT);
    return ".env".equals(name)
        || name.startsWith(".env.")
        || name.endsWith(".db")
        || name.endsWith(".db-wal")
        || name.endsWith(".db-shm")
        || name.endsWith(".key")
        || name.endsWith(".pem");
  }

  private static Path resolveRealPath(Path target) {
    Path existing = target;
    Path missingTail = null;
    while (existing != null) {
      try {
        Path real = existing.toRealPath();
        return missingTail == null ? real : real.resolve(missingTail);
      } catch (IOException ignored) {
        Path name = existing.getFileName();
        if (name == null) {
          break;
        }
        missingTail = missingTail == null ? name : name.resolve(missingTail);
        existing = existing.getParent();
      }
    }
    return target;
  }
}
