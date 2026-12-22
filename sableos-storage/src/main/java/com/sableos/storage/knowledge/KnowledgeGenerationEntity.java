package com.sableos.storage.knowledge;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/** knowledge_index_generations 行。 */
@Entity
@Table(name = "knowledge_index_generations")
public class KnowledgeGenerationEntity {

  @Id
  @Column(name = "id", length = 64)
  private String id;

  @Column(name = "kb_id", nullable = false, length = 64)
  private String kbId;

  @Column(name = "generation_no", nullable = false)
  private long generationNo;

  @Column(name = "status", nullable = false, length = 32)
  private String status;

  @Column(name = "embedding_dim")
  private Integer embeddingDim;

  @Column(name = "doc_count", nullable = false)
  private int docCount;

  @Column(name = "chunk_count", nullable = false)
  private int chunkCount;

  @Column(name = "error_summary")
  private String errorSummary;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  @Column(name = "activated_at")
  private Instant activatedAt;

  protected KnowledgeGenerationEntity() {}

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

  long getGenerationNo() {
    return generationNo;
  }

  void setGenerationNo(long generationNo) {
    this.generationNo = generationNo;
  }

  String getStatus() {
    return status;
  }

  void setStatus(String status) {
    this.status = status;
  }

  Integer getEmbeddingDim() {
    return embeddingDim;
  }

  void setEmbeddingDim(Integer embeddingDim) {
    this.embeddingDim = embeddingDim;
  }

  int getDocCount() {
    return docCount;
  }

  void setDocCount(int docCount) {
    this.docCount = docCount;
  }

  int getChunkCount() {
    return chunkCount;
  }

  void setChunkCount(int chunkCount) {
    this.chunkCount = chunkCount;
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

  Instant getActivatedAt() {
    return activatedAt;
  }

  void setActivatedAt(Instant activatedAt) {
    this.activatedAt = activatedAt;
  }
}
