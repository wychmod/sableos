package com.sableos.web.api.dto;

import com.sableos.core.knowledge.KnowledgeSearchResult;
import java.util.List;

/** 调试检索响应。 */
public record KnowledgeSearchView(
    String kbId,
    String generationId,
    boolean degraded,
    String degradeReason,
    List<KnowledgeHitView> hits,
    long elapsedMs,
    String message) {

  public KnowledgeSearchView {
    hits = hits == null ? List.of() : List.copyOf(hits);
  }

  public static KnowledgeSearchView from(KnowledgeSearchResult result) {
    return new KnowledgeSearchView(
        result.kbId(),
        result.generationId(),
        result.degraded(),
        result.degradeReason() == null ? null : result.degradeReason().name(),
        result.hits().stream().map(KnowledgeHitView::from).toList(),
        result.elapsedMillis(),
        result.hits().isEmpty() ? "未找到相关片段" : "ok");
  }
}
