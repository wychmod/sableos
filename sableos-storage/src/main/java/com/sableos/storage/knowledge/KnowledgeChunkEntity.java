package com.sableos.storage.knowledge;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** knowledge_chunks 行；正文与定位列不可为空。 */
@Entity
@Table(name = "knowledge_chunks")
public class KnowledgeChunkEntity {

  @Id
  @Column(name = "id", length = 64)
  private String id;

  @Column(name = "kb_id", nullable = false, length = 64)
  private String kbId;

  @Column(name = "generation_id", nullable = false, length = 64)
  private String generationId;

  @Column(name = "doc_id", nullable = false, length = 64)
  private String docId;

  @Column(name = "doc_path", nullable = false)
  private String docPath;

  @Column(name = "title", nullable = false, length = 512)
  private String title;

  @Column(name = "heading_path", nullable = false)
  private String headingPath;

  @Column(name = "chunk_index", nullable = false)
  private int chunkIndex;

  @Column(name = "start_line", nullable = false)
  private int startLine;

  @Column(name = "end_line", nullable = false)
  private int endLine;

  @Column(name = "start_page")
  private Integer startPage;

  @Column(name = "end_page")
  private Integer endPage;

  @Column(name = "content", nullable = false)
  private String content;

  @Column(name = "token_estimate", nullable = false)
  private int tokenEstimate;

  @Column(name = "content_sha256", nullable = false, length = 64)
  private String contentSha256;

  protected KnowledgeChunkEntity() {}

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

  String getGenerationId() {
    return generationId;
  }

  void setGenerationId(String generationId) {
    this.generationId = generationId;
  }

  String getDocId() {
    return docId;
  }

  void setDocId(String docId) {
    this.docId = docId;
  }

  String getDocPath() {
    return docPath;
  }

  void setDocPath(String docPath) {
    this.docPath = docPath;
  }

  String getTitle() {
    return title;
  }

  void setTitle(String title) {
    this.title = title;
  }

  String getHeadingPath() {
    return headingPath;
  }

  void setHeadingPath(String headingPath) {
    this.headingPath = headingPath;
  }

  int getChunkIndex() {
    return chunkIndex;
  }

  void setChunkIndex(int chunkIndex) {
    this.chunkIndex = chunkIndex;
  }

  int getStartLine() {
    return startLine;
  }

  void setStartLine(int startLine) {
    this.startLine = startLine;
  }

  int getEndLine() {
    return endLine;
  }

  void setEndLine(int endLine) {
    this.endLine = endLine;
  }

  Integer getStartPage() {
    return startPage;
  }

  void setStartPage(Integer startPage) {
    this.startPage = startPage;
  }

  Integer getEndPage() {
    return endPage;
  }

  void setEndPage(Integer endPage) {
    this.endPage = endPage;
  }

  String getContent() {
    return content;
  }

  void setContent(String content) {
    this.content = content;
  }

  int getTokenEstimate() {
    return tokenEstimate;
  }

  void setTokenEstimate(int tokenEstimate) {
    this.tokenEstimate = tokenEstimate;
  }

  String getContentSha256() {
    return contentSha256;
  }

  void setContentSha256(String contentSha256) {
    this.contentSha256 = contentSha256;
  }
}
