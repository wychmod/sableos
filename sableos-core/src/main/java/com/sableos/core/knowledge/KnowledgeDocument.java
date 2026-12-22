package com.sableos.core.knowledge;

import java.time.Instant;
import java.util.Objects;

/** 知识库原始文档清单与去重键；正文只存在于按代隔离的分块中。 */
public record KnowledgeDocument(
    String id,
    String kbId,
    String path,
    String title,
    String contentType,
    String sha256,
    long sizeBytes,
    KnowledgeDocumentStatus status,
    String errorSummary,
    Instant createdAt,
    Instant updatedAt) {

  public KnowledgeDocument {
    id = Objects.requireNonNull(id, "id");
    kbId = Objects.requireNonNull(kbId, "kbId");
    path = Objects.requireNonNull(path, "path");
    title = title == null || title.isBlank() ? path : title;
    contentType = contentType == null ? "application/octet-stream" : contentType;
    sha256 = Objects.requireNonNull(sha256, "sha256");
    if (sizeBytes < 0) {
      throw new IllegalArgumentException("sizeBytes 不能为负");
    }
    status = status == null ? KnowledgeDocumentStatus.PENDING : status;
    createdAt = createdAt == null ? Instant.now() : createdAt;
    updatedAt = updatedAt == null ? createdAt : updatedAt;
  }

  public KnowledgeDocument withStatus(
      KnowledgeDocumentStatus nextStatus, String nextErrorSummary, Instant now) {
    return new KnowledgeDocument(
        id,
        kbId,
        path,
        title,
        contentType,
        sha256,
        sizeBytes,
        nextStatus,
        nextErrorSummary,
        createdAt,
        now == null ? Instant.now() : now);
  }
}
