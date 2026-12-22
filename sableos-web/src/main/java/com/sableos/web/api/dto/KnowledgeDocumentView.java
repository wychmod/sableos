package com.sableos.web.api.dto;

import com.sableos.core.knowledge.KnowledgeDocument;
import java.time.Instant;

/** 知识库文档清单行。 */
public record KnowledgeDocumentView(
    String id,
    String kbId,
    String path,
    String title,
    String contentType,
    String sha256,
    long sizeBytes,
    String status,
    String errorSummary,
    String createdAt,
    String updatedAt) {

  public static KnowledgeDocumentView from(KnowledgeDocument document) {
    return new KnowledgeDocumentView(
        document.id(),
        document.kbId(),
        document.path(),
        document.title(),
        document.contentType(),
        document.sha256(),
        document.sizeBytes(),
        document.status().name(),
        document.errorSummary(),
        text(document.createdAt()),
        text(document.updatedAt()));
  }

  private static String text(Instant value) {
    return value == null ? null : value.toString();
  }
}
