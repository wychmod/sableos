package com.sableos.core.artifact;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 显式清理选择（契约 §3）。
 *
 * <p>只接受 1–100 个互不重复的登记 ID；摘要按排序后的 ID 计算，用于检测「同键改选范围」。
 *
 * @param artifactIds 选中的产物 ID
 */
public record CleanupSelection(List<String> artifactIds) {

  private static final int MAX_ITEMS = 100;

  public CleanupSelection {
    if (artifactIds == null || artifactIds.isEmpty()) {
      throw new IllegalArgumentException("artifactIds 不能为空");
    }
    if (artifactIds.size() > MAX_ITEMS) {
      throw new IllegalArgumentException("单次清理最多 " + MAX_ITEMS + " 项");
    }
    Set<String> unique = new LinkedHashSet<>();
    for (String id : artifactIds) {
      if (id == null || id.isBlank()) {
        throw new IllegalArgumentException("artifactIds 不能包含空值");
      }
      if (!unique.add(id)) {
        throw new IllegalArgumentException("artifactIds 不能重复");
      }
    }
    artifactIds = List.copyOf(unique);
  }

  /** 归一后的 ID（排序），与摘要口径一致。 */
  public List<String> sortedIds() {
    return artifactIds.stream().sorted().toList();
  }

  /** 选择摘要：同键改选范围时与既有批次比对，不一致即 409。 */
  public String digest() {
    String joined = String.join(",", sortedIds());
    try {
      byte[] hash =
          MessageDigest.getInstance("SHA-256").digest(joined.getBytes(StandardCharsets.UTF_8));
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
