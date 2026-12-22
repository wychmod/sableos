package com.sableos.web.api.dto;

import com.sableos.core.knowledge.KnowledgeIngestResult;

/** 文档摄取结果：deduplicated=true 时复用既有文档与 ACTIVE 代。 */
public record KnowledgeIngestView(
    String kbId,
    String documentId,
    String sha256,
    boolean deduplicated,
    String generationId,
    String generationStatus,
    int chunkCount) {

  public static KnowledgeIngestView from(KnowledgeIngestResult result) {
    return new KnowledgeIngestView(
        result.kbId(),
        result.documentId(),
        result.sha256(),
        result.deduplicated(),
        result.generationId(),
        result.generationStatus().name(),
        result.chunkCount());
  }
}
