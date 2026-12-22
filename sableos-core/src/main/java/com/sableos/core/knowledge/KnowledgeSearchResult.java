package com.sableos.core.knowledge;

import java.util.List;
import java.util.Objects;

/** 检索结果；degraded=true 时 degradeReason 必填。 */
public record KnowledgeSearchResult(
    String kbId,
    String generationId,
    boolean degraded,
    KnowledgeDegradeReason degradeReason,
    List<KnowledgeHit> hits,
    long elapsedMillis) {

  public KnowledgeSearchResult {
    kbId = Objects.requireNonNull(kbId, "kbId");
    hits = hits == null ? List.of() : List.copyOf(hits);
    if (degraded && degradeReason == null) {
      throw new IllegalArgumentException("degraded=true 时必须给出 degradeReason");
    }
    elapsedMillis = Math.max(0L, elapsedMillis);
  }

  public static KnowledgeSearchResult keywordOnly(
      String kbId,
      String generationId,
      KnowledgeDegradeReason reason,
      List<KnowledgeHit> hits,
      long elapsedMillis) {
    return new KnowledgeSearchResult(kbId, generationId, true, reason, hits, elapsedMillis);
  }
}
