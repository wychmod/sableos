package com.sableos.knowledge;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** 知识库统一 SHA-256 工具。 */
public final class KnowledgeHash {

  private static final HexFormat HEX = HexFormat.of();

  private KnowledgeHash() {}

  public static String sha256Hex(byte[] value) {
    return HEX.formatHex(digest().digest(value == null ? new byte[0] : value));
  }

  public static String sha256Hex(String value) {
    return sha256Hex((value == null ? "" : value).getBytes(StandardCharsets.UTF_8));
  }

  private static MessageDigest digest() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException impossible) {
      throw new IllegalStateException("JVM 缺少 SHA-256", impossible);
    }
  }
}
