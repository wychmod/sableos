package com.sableos.core.artifact;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** 产物 ID 与摘要的唯一生成口径。 */
public final class ArtifactIds {

  private ArtifactIds() {}

  /** 新产物 ID：{@code art_} + 20 位小写 hex，服务端分配、不可复用。 */
  public static String newArtifactId() {
    return "art_" + java.util.UUID.randomUUID().toString().replace("-", "").substring(0, 20);
  }

  /** 新清理批次 ID：{@code cln_} + 20 位小写 hex。 */
  public static String newCleanupRunId() {
    return "cln_" + java.util.UUID.randomUUID().toString().replace("-", "").substring(0, 20);
  }

  /** 单次删除资格令牌：{@code clt_} + 20 位小写 hex。 */
  public static String newClaimToken() {
    return "clt_" + java.util.UUID.randomUUID().toString().replace("-", "").substring(0, 20);
  }

  /** 十六进制 SHA-256。 */
  public static String sha256Hex(byte[] content) {
    try {
      byte[] hash = MessageDigest.getInstance("SHA-256").digest(content);
      StringBuilder hex = new StringBuilder(hash.length * 2);
      for (byte value : hash) {
        hex.append(Character.forDigit((value >> 4) & 0xF, 16));
        hex.append(Character.forDigit(value & 0xF, 16));
      }
      return hex.toString();
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 不可用", e);
    }
  }

  /** 读取整条流并返回字节；调用方负责关闭流。 */
  public static byte[] readAll(InputStream stream) {
    try (stream) {
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      byte[] buffer = new byte[8192];
      int read;
      while ((read = stream.read(buffer)) >= 0) {
        out.write(buffer, 0, read);
      }
      return out.toByteArray();
    } catch (IOException e) {
      throw new ArtifactStorageException("读取受管文件失败", e);
    }
  }

  /** 受管文件内容的 UTF-8 解码（工具结果缓存用）。 */
  public static String readText(InputStream stream) {
    return new String(readAll(stream), StandardCharsets.UTF_8);
  }
}
