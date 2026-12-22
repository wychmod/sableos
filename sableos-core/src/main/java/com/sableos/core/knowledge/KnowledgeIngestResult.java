package com.sableos.core.knowledge;

import java.util.Objects;

/** 文档摄取结果；embedding 异步构建时 generationStatus 仍可能为 BUILDING。 */
public record KnowledgeIngestResult(
    String kbId,
    String documentId,
    String sha256,
    boolean deduplicated,
    String generationId,
    KnowledgeGenerationStatus generationStatus,
    int chunkCount) {

  public KnowledgeIngestResult {
    kbId = Objects.requireNonNull(kbId, "kbId");
    documentId = Objects.requireNonNull(documentId, "documentId");
    sha256 = Objects.requireNonNull(sha256, "sha256");
    generationStatus =
        generationStatus == null ? KnowledgeGenerationStatus.BUILDING : generationStatus;
    chunkCount = Math.max(0, chunkCount);
  }
}
