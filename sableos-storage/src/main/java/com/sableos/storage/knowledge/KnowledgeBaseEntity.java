package com.sableos.storage.knowledge;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/** knowledge_bases 行。 */
@Entity
@Table(name = "knowledge_bases")
public class KnowledgeBaseEntity {

  @Id
  @Column(name = "id", length = 64)
  private String id;

  @Column(name = "name", nullable = false, length = 255)
  private String name;

  @Column(name = "description")
  private String description;

  @Column(name = "embedding_provider", length = 128)
  private String embeddingProvider;

  @Column(name = "embedding_model", length = 255)
  private String embeddingModel;

  @Column(name = "embedding_dim")
  private Integer embeddingDim;

  @Column(name = "chunk_size", nullable = false)
  private int chunkSize;

  @Column(name = "chunk_overlap", nullable = false)
  private int chunkOverlap;

  @Column(name = "active_generation_id", length = 64)
  private String activeGenerationId;

  @Column(name = "status", nullable = false, length = 32)
  private String status;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  @Column(name = "updated_at", nullable = false)
  private Instant updatedAt;

  protected KnowledgeBaseEntity() {}

  String getId() {
    return id;
  }

  void setId(String id) {
    this.id = id;
  }

  String getName() {
    return name;
  }

  void setName(String name) {
    this.name = name;
  }

  String getDescription() {
    return description;
  }

  void setDescription(String description) {
    this.description = description;
  }

  String getEmbeddingProvider() {
    return embeddingProvider;
  }

  void setEmbeddingProvider(String embeddingProvider) {
    this.embeddingProvider = embeddingProvider;
  }

  String getEmbeddingModel() {
    return embeddingModel;
  }

  void setEmbeddingModel(String embeddingModel) {
    this.embeddingModel = embeddingModel;
  }

  Integer getEmbeddingDim() {
    return embeddingDim;
  }

  void setEmbeddingDim(Integer embeddingDim) {
    this.embeddingDim = embeddingDim;
  }

  int getChunkSize() {
    return chunkSize;
  }

  void setChunkSize(int chunkSize) {
    this.chunkSize = chunkSize;
  }

  int getChunkOverlap() {
    return chunkOverlap;
  }

  void setChunkOverlap(int chunkOverlap) {
    this.chunkOverlap = chunkOverlap;
  }

  String getActiveGenerationId() {
    return activeGenerationId;
  }

  void setActiveGenerationId(String activeGenerationId) {
    this.activeGenerationId = activeGenerationId;
  }

  String getStatus() {
    return status;
  }

  void setStatus(String status) {
    this.status = status;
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
