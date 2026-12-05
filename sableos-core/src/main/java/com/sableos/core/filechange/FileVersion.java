package com.sableos.core.filechange;

import java.time.Instant;
import java.util.Objects;

/**
 * 某一时刻文件目标的可验证版本快照（025）。
 *
 * <p>内容一致性以 {@code exists + resolvedRealPath + sha256 + sizeBytes} 为权威判据，避免 Windows / POSIX 粗粒度
 * mtime 导致的同毫秒漏检；{@code lastModifiedAt} 与 {@code fileKey} 只用于变更诊断与 inode 替换识别，不参与匹配。
 */
public record FileVersion(
    String resolvedRealPath,
    boolean exists,
    String sha256,
    long sizeBytes,
    Instant lastModifiedAt,
    String fileKey) {

  /** 目标不存在时 {@link #hashOrAbsent()} 的固定返回值。 */
  public static final String ABSENT_HASH = "ABSENT";

  /** 目标不存在的版本快照。 */
  public static FileVersion absent(String resolvedRealPath) {
    return new FileVersion(resolvedRealPath, false, null, -1L, null, null);
  }

  /** 用于 022 审批绑定与审计展示的稳定哈希串（不存在时固定返回 {@link #ABSENT_HASH}）。 */
  public String hashOrAbsent() {
    return exists && sha256 != null ? sha256 : ABSENT_HASH;
  }

  /** 权威版本匹配：存在性、真实路径、内容摘要与字节数须全部一致。 */
  public boolean matches(FileVersion other) {
    if (other == null) {
      return false;
    }
    if (this.exists != other.exists) {
      return false;
    }
    if (!Objects.equals(this.resolvedRealPath, other.resolvedRealPath)) {
      return false;
    }
    if (!this.exists) {
      return true;
    }
    return this.sizeBytes == other.sizeBytes && Objects.equals(this.sha256, other.sha256);
  }
}
