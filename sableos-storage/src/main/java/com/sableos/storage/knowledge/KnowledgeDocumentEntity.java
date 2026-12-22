package com.sableos.storage.knowledge;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/** knowledge_documents 行。 */
@Entity
@Table(name = "knowledge_documents")
public class KnowledgeDocumentEntity {

  @Id
  @Column(name = "id", length = 64)
  private String id;

  @Column(name = "kb_id", nullable = false, length = 64)
  private String kbId;

  @Column(name = "path", nullable = false)
  private String path;

  @Column(name = "title", nullable = false, length = 512)
  private String title;

  @Column(name = "content_type", nullable = false, length = 255)
  private String contentType;

  @Column(name = "sha256", nullable = false, length = 64)
  private String sha256;

  @Column(name = "size_bytes", nullable = false)
  private long sizeBytes;

  @Column(name = "status", nullable = false, length = 32)
  private String status;

  @Column(name = "error_summary")
  private String errorSummary;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  @Column(name = "updated_at", nullable = false)
  private Instant updatedAt;

  protected KnowledgeDocumentEntity() {}

  String getId() {
    return id;
  }

  void setId(String id) {
    this.id = id;
  }

  String getKbId() {
    return kbId;
  }

  void setKbId(String kbId) {
    this.kbId = kbId;
  }

  String getPath() {
    return path;
  }

  void setPath(String path) {
    this.path = path;
  }

  String getTitle() {
    return title;
  }

  void setTitle(String title) {
    this.title = title;
  }

  String getContentType() {
    return contentType;
  }

  void setContentType(String contentType) {
    this.contentType = contentType;
  }

  String getSha256() {
    return sha256;
  }

  void setSha256(String sha256) {
    this.sha256 = sha256;
  }

  long getSizeBytes() {
    return sizeBytes;
  }

  void setSizeBytes(long sizeBytes) {
    this.sizeBytes = sizeBytes;
  }

  String getStatus() {
    return status;
  }

  void setStatus(String status) {
    this.status = status;
  }

  String getErrorSummary() {
    return errorSummary;
  }

  void setErrorSummary(String errorSummary) {
    this.errorSummary = errorSummary;
  }

  Instant getCreatedAt() {
    return createdAt;
  }

  void setCreatedAt(Instant createdAt) {
    this.createdAt = createdAt;
  }

  Instant getUpdatedAt() {
    return updatedAt;
  }

  void setUpdatedAt(Instant updatedAt) {
    this.updatedAt = updatedAt;
  }
}
