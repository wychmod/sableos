package com.sableos.core.artifact;

import java.time.Instant;
import java.util.List;

/**
 * 只读预览结果（契约 §2）。
 *
 * @param observedAt 本次观察时刻
 * @param nextCursor 下一页游标（无更多页时为 null）
 * @param estimatedReclaimableBytes 本页候选的逻辑字节合计
 * @param items 本页候选
 */
public record ArtifactPreview(
    Instant observedAt,
    String nextCursor,
    long estimatedReclaimableBytes,
    List<ArtifactPreviewItem> items) {

  public ArtifactPreview {
    items = items == null ? List.of() : List.copyOf(items);
  }
}
