package com.sableos.core.artifact;

import java.time.Instant;
import java.util.List;

/**
 * 预览中的一条候选（契约 §2）。
 *
 * @param artifactId 产物 ID
 * @param category 类别
 * @param sourceRunId 来源运行
 * @param sizeBytes 逻辑字节数
 * @param publishedAt 发布时刻
 * @param effectiveExpiresAt 有效到期时刻 = max(publishedAt + TTL, retainUntil)
 * @param eligibility 当前资格
 * @param reasonCodes 资格原因码（可多个）
 * @param activeSourceRun 来源运行是否仍可推进
 * @param protectedReferenceCount 有效保护引用数
 */
public record ArtifactPreviewItem(
    String artifactId,
    ArtifactCategory category,
    String sourceRunId,
    long sizeBytes,
    Instant publishedAt,
    Instant effectiveExpiresAt,
    ArtifactEligibility eligibility,
    List<String> reasonCodes,
    boolean activeSourceRun,
    int protectedReferenceCount) {

  public ArtifactPreviewItem {
    reasonCodes = reasonCodes == null ? List.of() : List.copyOf(reasonCodes);
  }
}
