package com.sableos.core.filechange;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HexFormat;

/**
 * 路径解析工具（025）。
 *
 * <p>解析口径与 {@code com.sableos.tool.sandbox.WhitelistPolicy#resolveRealPath} 一致（core 不能依赖
 * tool，故在此复刻）： 解析途中所有符号链接；目标不存在时退到最近的已存在祖先取真实路径，再把跳过的相对段拼回去。 不这么退让的话，「先在白名单内建一个指向外部的
 * 软链目录、再往里写新文件」就能绕过校验——路径最后一段此时尚不存在。
 */
public final class FilePaths {

  private static final String SHA_256 = "SHA-256";
  private static final int HASH_BUFFER_BYTES = 65_536;

  private FilePaths() {}

  /** 取 {@code target} 的真实路径（解析途中所有符号链接）。整条路径都不存在时返回原路径。 */
  public static Path resolveRealPath(Path target) {
    Path existing = target;
    Deque<Path> missing = new ArrayDeque<>();
    while (existing != null) {
      try {
        Path result = existing.toRealPath();
        for (Path segment : missing) {
          result = result.resolve(segment);
        }
        return result;
      } catch (IOException e) {
        Path parent = existing.getParent();
        Path name = existing.getFileName();
        if (parent == null || name == null) {
          break;
        }
        missing.addFirst(name);
        existing = parent;
      }
    }
    return target;
  }

  /** {@code NOFOLLOW_LINKS} 存在性：悬空软链也算存在（新建目标已被并发占用）。 */
  public static boolean existsNoFollow(Path target) {
    return Files.exists(target, LinkOption.NOFOLLOW_LINKS);
  }

  /** 规范展示串：分隔符统一为 {@code /}（入库与唯一索引口径）。 */
  public static String normalize(Path path) {
    return path.toString().replace('\\', '/');
  }

  /**
   * 流式计算 SHA-256（64 KiB 缓冲），不把整文件读进内存。
   *
   * <p>受保护提交器与审批目标解析器共用这一口径，两侧哈希必须逐字节一致；用整读再摘要会让大文件的 {@code read_file} 从「不 OOM」退化成 OOM。
   */
  public static String sha256(Path path) {
    try (InputStream in = Files.newInputStream(path)) {
      MessageDigest digest = MessageDigest.getInstance(SHA_256);
      byte[] buffer = new byte[HASH_BUFFER_BYTES];
      int read;
      while ((read = in.read(buffer)) > 0) {
        digest.update(buffer, 0, read);
      }
      return HexFormat.of().formatHex(digest.digest());
    } catch (IOException e) {
      throw new UncheckedIOException("计算文件哈希失败: " + path, e);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("JVM 不支持 SHA-256", e);
    }
  }

  /** 目标不存在时取其最近的已存在祖先（供文件系统保护级别探测使用）。 */
  public static Path existingAncestor(Path target) {
    Path current = target.toAbsolutePath().normalize();
    while (current != null && !Files.exists(current, LinkOption.NOFOLLOW_LINKS)) {
      current = current.getParent();
    }
    return current == null ? target.toAbsolutePath().normalize() : current;
  }
}
