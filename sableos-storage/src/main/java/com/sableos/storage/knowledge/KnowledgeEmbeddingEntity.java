package com.sableos.storage.knowledge;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** knowledge_embeddings 行；vector_blob 为小端 float32 序列。 */
@Entity
@Table(name = "knowledge_embeddings")
public class KnowledgeEmbeddingEntity {

  @Id
  @Column(name = "chunk_id", length = 64)
  private String chunkId;

  @Column(name = "kb_id", nullable = false, length = 64)
  private String kbId;

  @Column(name = "generation_id", nullable = false, length = 64)
  private String generationId;

  @Column(name = "embedding_dim", nullable = false)
  private int embeddingDim;

  @Column(name = "vector_blob", nullable = false)
  private byte[] vectorBlob;

  protected KnowledgeEmbeddingEntity() {}

  String getChunkId() {
    return chunkId;
  }

  void setChunkId(String chunkId) {
    this.chunkId = chunkId;
  }

  String getKbId() {
    return kbId;
  }

  void setKbId(String kbId) {
    this.kbId = kbId;
  }

  String getGenerationId() {
    return generationId;
  }

  void setGenerationId(String generationId) {
    this.generationId = generationId;
  }

  int getEmbeddingDim() {
    return embeddingDim;
  }

  void setEmbeddingDim(int embeddingDim) {
    this.embeddingDim = embeddingDim;
  }

  byte[] getVectorBlob() {
    return vectorBlob;
  }

  void setVectorBlob(byte[] vectorBlob) {
    this.vectorBlob = vectorBlob;
  }
}
