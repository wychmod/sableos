package com.sableos.core.artifact;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.EnumMap;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 034 / FR-001、FR-002：保留期起算、单件延长与资格判定的顺序。 */
class ArtifactRetentionPolicyTest {

  private static final Instant NOW = Instant.parse("2026-06-01T00:00:00Z");
  private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

  private static ArtifactRetentionPolicy policy() {
    Map<ArtifactCategory, Duration> ttls = new EnumMap<>(ArtifactCategory.class);
    ttls.put(ArtifactCategory.TOOL_RESULT_CACHE, Duration.ofDays(7));
    ttls.put(ArtifactCategory.TASK_SNAPSHOT, Duration.ofDays(30));
    ttls.put(ArtifactCategory.PREFLIGHT_ARTIFACT, Duration.ofDays(7));
    return new ArtifactRetentionPolicy(ttls, CLOCK);
  }

  private static TemporaryArtifact artifact(
      ArtifactCategory category, Instant publishedAt, Instant retainUntil, ArtifactStatus status) {
    return new TemporaryArtifact(
        "art_1",
        "ws-1",
        category,
        "key-1",
        "run-1",
        "obj-1",
        null,
        128L,
        "a".repeat(64),
        "v1:fingerprint",
        publishedAt,
        retainUntil,
        null,
        status,
        ArtifactObjectState.PRESENT,
        0L,
        null,
        null);
  }

  @Test
  @DisplayName("到期时刻即满足时间条件，未到期保留并给 RETENTION_NOT_ELAPSED")
  void treatsExpiryInstantAsElapsed() {
    ArtifactRetentionPolicy policy = policy();
    TemporaryArtifact justExpired =
        artifact(
            ArtifactCategory.TOOL_RESULT_CACHE,
            NOW.minus(Duration.ofDays(7)),
            null,
            ArtifactStatus.ACTIVE);
    assertThat(policy.evaluate(justExpired, 0, false).eligibility())
        .isEqualTo(ArtifactEligibility.ELIGIBLE);

    TemporaryArtifact notYetExpired =
        artifact(
            ArtifactCategory.TOOL_RESULT_CACHE,
            NOW.minus(Duration.ofDays(7)).plusSeconds(1),
            null,
            ArtifactStatus.ACTIVE);
    ArtifactRetentionPolicy.ArtifactEligibilityResult verdict =
        policy.evaluate(notYetExpired, 0, false);
    assertThat(verdict.eligibility()).isEqualTo(ArtifactEligibility.RETAINED);
    assertThat(verdict.reasonCodes()).containsExactly(ArtifactReasonCodes.RETENTION_NOT_ELAPSED);
    assertThat(verdict.effectiveExpiresAt()).isEqualTo(NOW.plusSeconds(1));
  }

  @Test
  @DisplayName("单件延长取较晚者，并按 RETENTION_EXTENDED 区分")
  void extendsRetentionBeyondCategoryTtl() {
    ArtifactRetentionPolicy policy = policy();
    ArtifactRetentionPolicy.ArtifactEligibilityResult verdict =
        policy.evaluate(
            artifact(
                ArtifactCategory.TOOL_RESULT_CACHE,
                NOW.minus(Duration.ofDays(30)),
                NOW.plus(Duration.ofDays(3)),
                ArtifactStatus.ACTIVE),
            0,
            false);
    assertThat(verdict.eligibility()).isEqualTo(ArtifactEligibility.RETAINED);
    assertThat(verdict.reasonCodes()).containsExactly(ArtifactReasonCodes.RETENTION_EXTENDED);
  }

  @Test
  @DisplayName("保护理由按「已删除 → 清理中 → 结果存疑 → 活跃运行 → 引用」顺序短路")
  void shortCircuitsProtectionReasons() {
    ArtifactRetentionPolicy policy = policy();
    Instant published = NOW.minus(Duration.ofDays(400));

    assertThat(
            policy
                .evaluate(
                    artifact(
                        ArtifactCategory.TASK_SNAPSHOT, published, null, ArtifactStatus.DELETED),
                    3,
                    true)
                .reasonCodes())
        .containsExactly(ArtifactReasonCodes.ALREADY_EXPIRED);

    assertThat(
            policy
                .evaluate(
                    artifact(
                        ArtifactCategory.TASK_SNAPSHOT,
                        published,
                        null,
                        ArtifactStatus.CLAIMING_DELETE),
                    0,
                    true)
                .reasonCodes())
        .containsExactly(ArtifactReasonCodes.CLEANUP_IN_PROGRESS);

    TemporaryArtifact unknown =
        new TemporaryArtifact(
            "art_2",
            "ws-1",
            ArtifactCategory.TASK_SNAPSHOT,
            "key-2",
            "run-1",
            "obj-1",
            null,
            1L,
            "b".repeat(64),
            "v1:x",
            published,
            null,
            null,
            ArtifactStatus.FAILED,
            ArtifactObjectState.UNKNOWN,
            2L,
            null,
            ArtifactReasonCodes.DELETE_RESULT_UNKNOWN);
    assertThat(policy.evaluate(unknown, 0, false).reasonCodes())
        .containsExactly(ArtifactReasonCodes.STORAGE_UNVERIFIED);

    assertThat(
            policy
                .evaluate(
                    artifact(
                        ArtifactCategory.TASK_SNAPSHOT, published, null, ArtifactStatus.ACTIVE),
                    1,
                    true)
                .reasonCodes())
        .containsExactly(ArtifactReasonCodes.ACTIVE_SOURCE_RUN);

    assertThat(
            policy
                .evaluate(
                    artifact(
                        ArtifactCategory.TASK_SNAPSHOT, published, null, ArtifactStatus.ACTIVE),
                    1,
                    false)
                .reasonCodes())
        .containsExactly(ArtifactReasonCodes.PROTECTED_REFERENCE);
  }

  @Test
  @DisplayName("零保留期立刻到期；缺项类别按默认 7 天兜底")
  void zeroTtlExpiresImmediatelyAndMissingCategoryFallsBack() {
    Map<ArtifactCategory, Duration> ttls = new EnumMap<>(ArtifactCategory.class);
    ttls.put(ArtifactCategory.TOOL_RESULT_CACHE, Duration.ZERO);
    ArtifactRetentionPolicy policy = new ArtifactRetentionPolicy(ttls, CLOCK);

    assertThat(policy.ttl(ArtifactCategory.TOOL_RESULT_CACHE)).isZero();
    assertThat(policy.ttl(ArtifactCategory.PREFLIGHT_ARTIFACT))
        .isEqualTo(ArtifactRetentionPolicy.DEFAULT_TTL);

    TemporaryArtifact publishedNow =
        artifact(ArtifactCategory.TOOL_RESULT_CACHE, NOW, null, ArtifactStatus.ACTIVE);
    assertThat(policy.effectiveExpiresAt(ArtifactCategory.TOOL_RESULT_CACHE, NOW, null))
        .isEqualTo(NOW);
    assertThat(policy.evaluate(publishedNow, 0, false).eligibility())
        .isEqualTo(ArtifactEligibility.ELIGIBLE);
  }
}
