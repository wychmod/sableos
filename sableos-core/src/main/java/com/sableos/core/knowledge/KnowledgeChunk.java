package com.sableos.core.knowledge;

import java.util.Objects;

/** 按索引代隔离的文本分块；引用定位所需的路径、标题与行/页区间均在此。 */
public record KnowledgeChunk(
    String id,
    String kbId,
    String generationId,
    String docId,
    String docPath,
    String title,
    String headingPath,
    int chunkIndex,
    int startLine,
    int endLine,
    Integer startPage,
    Integer endPage,
    String content,
    int tokenEstimate,
    String contentSha256) {

  public KnowledgeChunk {
    id = Objects.requireNonNull(id, "id");
    kbId = Objects.requireNonNull(kbId, "kbId");
    generationId = Objects.requireNonNull(generationId, "generationId");
    docId = Objects.requireNonNull(docId, "docId");
    docPath = Objects.requireNonNull(docPath, "docPath");
    title = title == null || title.isBlank() ? docPath : title;
    headingPath = headingPath == null ? "" : headingPath;
    if (chunkIndex < 0) {
      throw new IllegalArgumentException("chunkIndex 不能为负");
    }
    if (startLine < 1 || endLine < startLine) {
      throw new IllegalArgumentException("行区间非法");
    }
    if (startPage != null && startPage < 1) {
      throw new IllegalArgumentException("startPage 必须为正");
    }
    if (endPage != null && startPage != null && endPage < startPage) {
      throw new IllegalArgumentException("页区间非法");
    }
    content = Objects.requireNonNull(content, "content");
    if (content.isBlank()) {
      throw new IllegalArgumentException("分块正文不能为空");
    }
    tokenEstimate = Math.max(1, tokenEstimate);
    contentSha256 = Objects.requireNonNull(contentSha256, "contentSha256");
  }

  /** 稳定引用格式：{@code [kbId:docPath#chunkIndex]}。 */
  public String citation() {
    return "[" + kbId + ":" + docPath + "#" + chunkIndex + "]";
  }

  public String lineRange() {
    return startLine + "-" + endLine;
  }

  public String pageRange() {
    if (startPage == null) {
      return "";
    }
    return endPage == null || endPage.equals(startPage)
        ? String.valueOf(startPage)
        : startPage + "-" + endPage;
  }
}
