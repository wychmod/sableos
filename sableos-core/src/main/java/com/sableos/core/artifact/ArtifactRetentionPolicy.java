package com.sableos.core.artifact;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * 保留期与清理资格判定（契约 §1、数据模型 §3）。
 *
 * <p>有效到期时刻 = {@code max(publishedAt + TTL[category], retainUntil)}；达到到期时刻即满足时间条件。类别 TTL 由部署配置
 * 提供，一次启动加载，重启后重新评估。
 */
public final class ArtifactRetentionPolicy {

  private final Map<ArtifactCategory, Duration> ttls;
  private final Clock clock;

  /**
   * @param ttls 三类保留期（缺项按 {@link #DEFAULT_TTL} 兜底，但装配层会拒绝缺项）
   * @param clock 注入时钟
   */
  public ArtifactRetentionPolicy(Map<ArtifactCategory, Duration> ttls, Clock clock) {
    Map<ArtifactCategory, Duration> copy = new EnumMap<>(ArtifactCategory.class);
    if (ttls != null) {
      copy.putAll(ttls);
    }
    this.ttls = Map.copyOf(copy);
    this.clock = clock == null ? Clock.systemUTC() : clock;
  }

  /** 缺省保留期：与契约 §3 的部署默认一致。 */
  public static final Duration DEFAULT_TTL = Duration.ofDays(7);

  public Instant now() {
    return Instant.now(clock);
  }

  public Duration ttl(ArtifactCategory category) {
    Duration value = ttls.get(category);
    return value == null ? DEFAULT_TTL : value;
  }

  /** 有效到期时刻。 */
  public Instant effectiveExpiresAt(
      ArtifactCategory category, Instant publishedAt, Instant retainUntil) {
    Instant base = (publishedAt == null ? Instant.EPOCH : publishedAt).plus(ttl(category));
    if (retainUntil != null && retainUntil.isAfter(base)) {
      return retainUntil;
    }
    return base;
  }

  /**
   * 判定一项候选资格。
   *
   * @param artifact 登记
   * @param protectedReferenceCount 有效引用数
   * @param sourceRunActive 来源运行是否仍可推进
   * @return 资格与原因码
   */
  public ArtifactEligibilityResult evaluate(
      TemporaryArtifact artifact, int protectedReferenceCount, boolean sourceRunActive) {
    Instant published = artifact.publishedAt() == null ? Instant.EPOCH : artifact.publishedAt();
    Instant categoryExpiry = published.plus(ttl(artifact.category()));
    Instant effective = effectiveExpiresAt(artifact.category(), published, artifact.retainUntil());
    if (artifact.status() == ArtifactStatus.DELETED
        || artifact.objectState() == ArtifactObjectState.ABSENT) {
      return ArtifactEligibilityResult.retained(ArtifactReasonCodes.ALREADY_EXPIRED, effective);
    }
    if (artifact.status() == ArtifactStatus.CLAIMING_DELETE) {
      return ArtifactEligibilityResult.retained(ArtifactReasonCodes.CLEANUP_IN_PROGRESS, effective);
    }
    if (artifact.status() == ArtifactStatus.FAILED
        && artifact.objectState() == ArtifactObjectState.UNKNOWN) {
      return ArtifactEligibilityResult.retained(ArtifactReasonCodes.STORAGE_UNVERIFIED, effective);
    }
    if (sourceRunActive) {
      return ArtifactEligibilityResult.retained(ArtifactReasonCodes.ACTIVE_SOURCE_RUN, effective);
    }
    if (protectedReferenceCount > 0) {
      return ArtifactEligibilityResult.retained(ArtifactReasonCodes.PROTECTED_REFERENCE, effective);
    }
    if (effective.isAfter(now())) {
      boolean extended =
          artifact.retainUntil() != null
              && effective.equals(artifact.retainUntil())
              && artifact.retainUntil().isAfter(categoryExpiry);
      return ArtifactEligibilityResult.retained(
          extended
              ? ArtifactReasonCodes.RETENTION_EXTENDED
              : ArtifactReasonCodes.RETENTION_NOT_ELAPSED,
          effective);
    }
    return new ArtifactEligibilityResult(
        ArtifactEligibility.ELIGIBLE, List.of(ArtifactReasonCodes.RETENTION_ELAPSED), effective);
  }

  /**
   * 资格判定结果。
   *
   * @param eligibility 资格
   * @param reasonCodes 原因码
   * @param effectiveExpiresAt 有效到期时刻
   */
  public record ArtifactEligibilityResult(
      ArtifactEligibility eligibility, List<String> reasonCodes, Instant effectiveExpiresAt) {

    public ArtifactEligibilityResult {
      reasonCodes = reasonCodes == null ? List.of() : List.copyOf(reasonCodes);
    }

    static ArtifactEligibilityResult retained(String reason, Instant effectiveExpiresAt) {
      return new ArtifactEligibilityResult(
          ArtifactEligibility.RETAINED, List.of(reason), effectiveExpiresAt);
    }

    public boolean eligible() {
      return eligibility == ArtifactEligibility.ELIGIBLE;
    }

    /** 主原因码（保留时用于逐项流水）。 */
    public String primaryReason() {
      return reasonCodes.isEmpty() ? null : reasonCodes.get(0);
    }
  }
}
