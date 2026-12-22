package com.sableos.core.knowledge;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** 知识库跨模块共用摘要：文档去重、审计 queryHash 与内容指纹保持同一算法。 */
public final class KnowledgeHashes {

  private static final HexFormat HEX = HexFormat.of();

  private KnowledgeHashes() {}

  public static String sha256Hex(String value) {
    return sha256Hex((value == null ? "" : value).getBytes(StandardCharsets.UTF_8));
  }

  public static String sha256Hex(byte[] value) {
    try {
      return HEX.formatHex(
          MessageDigest.getInstance("SHA-256").digest(value == null ? new byte[0] : value));
    } catch (NoSuchAlgorithmException impossible) {
      throw new IllegalStateException("JVM 缺少 SHA-256", impossible);
    }
  }
}
