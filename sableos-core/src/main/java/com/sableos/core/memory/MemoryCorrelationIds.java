package com.sableos.core.memory;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.util.Locale;

/**
 * 确定性关联键与重复事实指纹（027）：无状态纯函数，<b>严禁</b>使用随机 UUID。
 *
 * <p>同一候选在同一目标 Agent 与同一 scope 下重复批准或安全重试，必须生成完全相同的 {@code correlation_id}， 这是两阶段提交与 {@code
 * PENDING_RECONCILIATION} 对账协议能够安全恢复的前提。
 */
public final class MemoryCorrelationIds {

  private MemoryCorrelationIds() {}

  /**
   * 写入关联键：{@code sha256Hex(candidateId + ":" + profileName + ":" + targetScope.name())}。
   *
   * @return 64 位小写十六进制
   */
  public static String forCandidate(
      String candidateId, String profileName, MemoryFactScope targetScope) {
    if (candidateId == null || candidateId.isBlank()) {
      throw new IllegalArgumentException("candidateId 不能为空");
    }
    if (profileName == null || profileName.isBlank()) {
      throw new IllegalArgumentException("profileName 不能为空");
    }
    if (targetScope == null) {
      throw new IllegalArgumentException("targetScope 不能为空");
    }
    return sha256Hex(candidateId + ":" + profileName + ":" + targetScope.name());
  }

  /**
   * 规范化重复事实指纹：NFKC + 去首尾空白 + 连续空白折叠单空格 + {@code Locale.ROOT} 小写后取 {@code sha256Hex(profileName +
   * ":" + targetScope.name() + ":" + normalized)}。
   */
  public static String factFingerprint(
      String profileName, MemoryFactScope targetScope, String content) {
    if (profileName == null || profileName.isBlank()) {
      throw new IllegalArgumentException("profileName 不能为空");
    }
    if (targetScope == null) {
      throw new IllegalArgumentException("targetScope 不能为空");
    }
    String normalized = normalize(content);
    return sha256Hex(profileName + ":" + targetScope.name() + ":" + normalized);
  }

  /**
   * 内容规范化：NFKC → trim → 连续空白折叠单空格 → 小写。
   *
   * <p>NFKC 后小写是本指纹约定的确定性顺序，两侧（写入与查重）走同一函数，不存在比较绕过； SpotBugs 的 {@code IMPROPER_UNICODE}
   * 针对「用归一化结果做安全判定」的误判模式，此处仅用于内容去重。
   */
  @SuppressFBWarnings(
      value = "IMPROPER_UNICODE",
      justification =
          "确认误报：本方法只做确定性内容指纹归一（NFKC + Locale.ROOT 小写），两侧同一函数调用，"
              + "不承担任何安全判定；归一顺序即指纹契约本身。撤销条件：一旦用归一结果做权限/安全比较。")
  public static String normalize(String content) {
    if (content == null) {
      return "";
    }
    String normalized = Normalizer.normalize(content, Normalizer.Form.NFKC).trim();
    return normalized.replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
  }

  private static String sha256Hex(String input) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      byte[] hash = digest.digest(input.getBytes(StandardCharsets.UTF_8));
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
}
