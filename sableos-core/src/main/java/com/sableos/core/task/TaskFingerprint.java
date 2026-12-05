package com.sableos.core.task;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;

/**
 * 规范化请求指纹（024）：SHA-256 hex，用于幂等重试时判定「同一 {@code Idempotency-Key} 是否复用于不同载荷」。
 *
 * <p>指纹只由动作类型 + 目标范围 / 任务 + 业务字段拼成，<b>不含</b>时间戳、追踪号与期望版本号——重试时这些字段允许不同。
 */
public final class TaskFingerprint {

  private static final char[] HEX = "0123456789abcdef".toCharArray();
  private static final int HIGH_NIBBLE_SHIFT = 4;
  private static final int LOW_NIBBLE_MASK = 0xF;
  private static final String ALGORITHM = "SHA-256";
  private static final char SEPARATOR = '\u001f';

  private TaskFingerprint() {}

  /**
   * 按给定分段拼出指纹。各分段由服务层按动作类型决定，必须与请求载荷一一对应且顺序稳定。
   *
   * @param segments 规范化后的字段序列（null 元素按空串处理）
   * @return 64 位小写 hex 摘要
   */
  public static String of(List<String> segments) {
    StringBuilder builder = new StringBuilder();
    for (String segment : segments) {
      builder.append(segment == null ? "" : segment).append(SEPARATOR);
    }
    return sha256Hex(builder.toString());
  }

  private static String sha256Hex(String value) {
    try {
      MessageDigest digest = MessageDigest.getInstance(ALGORITHM);
      byte[] bytes = digest.digest(value.getBytes(StandardCharsets.UTF_8));
      char[] chars = new char[bytes.length * 2];
      for (int i = 0; i < bytes.length; i++) {
        int unsigned = bytes[i] & 0xFF;
        chars[i * 2] = HEX[unsigned >>> HIGH_NIBBLE_SHIFT];
        chars[i * 2 + 1] = HEX[unsigned & LOW_NIBBLE_MASK];
      }
      return new String(chars);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("JVM 不支持 SHA-256", e);
    }
  }

  /** 供服务层复用：把枚举 / 数字 / 布尔 / 列表安全转成字符串（null → 空串）。 */
  public static String text(Object value) {
    if (value == null) {
      return "";
    }
    if (value instanceof List<?> list) {
      StringBuilder builder = new StringBuilder("[");
      for (int i = 0; i < list.size(); i++) {
        if (i > 0) {
          builder.append(',');
        }
        builder.append(text(list.get(i)));
      }
      return builder.append(']').toString();
    }
    return String.valueOf(value);
  }
}
