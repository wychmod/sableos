package com.sableos.core.eval;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 评测的环境指纹（059 FR-008 / Clarifications）。
 *
 * <p>两组指纹各有用途：
 *
 * <ul>
 *   <li><b>提示词指纹</b> {@code sha256(suiteVersion \0 questionId \0 systemPrompt \0 prompt)}：题面或
 *       {@code AGENT.md} 正文改动都会让它变。只取每题自己的那份 —— 一题一个指纹，把「哪道题的题面变了」也答出来。
 *   <li><b>工具配置指纹</b> {@code sha256(规范化 allowedTools)}：白名单顺序不影响执行语义，所以先排序再去重。
 * </ul>
 *
 * <p>指纹只用于事后解释「当时跑的是什么」，不参与判定。刻意不放进 {@code comparable}：题库版本与模型才是对照的硬前提， 提示词微调恰恰是这一规格要观察的变量。
 */
public final class EvalFingerprints {

  private static final char[] HEX = "0123456789abcdef".toCharArray();
  private static final int PREFIX_BYTES = 8;

  private EvalFingerprints() {}

  /**
   * 整集提示词指纹：把逐题指纹再折一次，报告顶层只留一个值。
   *
   * @param suiteVersion 题库版本
   * @param systemPrompt Agent 的静态上下文（{@code ContextLoader.systemPrompt}）；可为 null
   * @param questions 题目
   * @return 16 位小写 hex
   */
  public static String suitePromptFingerprint(
      String suiteVersion, String systemPrompt, List<EvalQuestion> questions) {
    StringBuilder material = new StringBuilder();
    material.append(nz(suiteVersion));
    List<EvalQuestion> items = questions == null ? List.of() : questions;
    for (EvalQuestion question : items) {
      material.append('\u0000').append(questionFingerprint(suiteVersion, systemPrompt, question));
    }
    return hex(material.toString());
  }

  /**
   * 单题提示词指纹。
   *
   * @param suiteVersion 题库版本
   * @param systemPrompt 静态上下文；可为 null
   * @param question 题目；{}@code null} 时按空题处理
   * @return 16 位小写 hex
   */
  public static String questionFingerprint(
      String suiteVersion, String systemPrompt, EvalQuestion question) {
    String material =
        nz(suiteVersion)
            + "\u0000"
            + (question == null ? "" : question.id())
            + "\u0000"
            + nz(systemPrompt)
            + "\u0000"
            + (question == null ? "" : question.prompt());
    return hex(material);
  }

  /**
   * 工具配置指纹：允许工具集排序后拼接。
   *
   * @param allowedTools 允许工具（题目白名单）；null 视为空
   * @return 16 位小写 hex
   */
  public static String toolConfigFingerprint(List<String> allowedTools) {
    List<String> normalized = new ArrayList<>();
    if (allowedTools != null) {
      for (String tool : allowedTools) {
        if (tool != null && !tool.isBlank()) {
          normalized.add(tool.trim().toLowerCase(Locale.ROOT));
        }
      }
    }
    normalized.sort(String::compareTo);
    return hex(String.join("\u0000", normalized));
  }

  /**
   * 样本内容指纹：对 {@code fixture} 的实际字节算 SHA-256。
   *
   * @param bytes 样本内容
   * @return 64 位小写 hex
   */
  public static String sha256(byte[] bytes) {
    if (bytes == null) {
      return "";
    }
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      return fullHex(digest.digest(bytes));
    } catch (NoSuchAlgorithmException missing) {
      throw new IllegalStateException("JVM 不支持 SHA-256", missing);
    }
  }

  private static String hex(String material) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      byte[] hash = digest.digest(material.getBytes(StandardCharsets.UTF_8));
      StringBuilder builder = new StringBuilder(PREFIX_BYTES * 2);
      for (int i = 0; i < PREFIX_BYTES && i < hash.length; i++) {
        int value = hash[i] & 0xFF;
        builder.append(HEX[value >>> 4]).append(HEX[value & 0x0F]);
      }
      return builder.toString();
    } catch (NoSuchAlgorithmException missing) {
      throw new IllegalStateException("JVM 不支持 SHA-256", missing);
    }
  }

  private static String fullHex(byte[] bytes) {
    StringBuilder builder = new StringBuilder(bytes.length * 2);
    for (byte value : bytes) {
      int unsigned = value & 0xFF;
      builder.append(HEX[unsigned >>> 4]).append(HEX[unsigned & 0x0F]);
    }
    return builder.toString();
  }

  private static String nz(String value) {
    return value == null ? "" : value;
  }
}
