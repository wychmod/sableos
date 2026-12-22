package com.sableos.web.api.dto;

import com.sableos.core.knowledge.KnowledgeHit;

/** 单条召回片段；正文由前端按纯文本渲染。 */
public record KnowledgeHitView(
    String citation,
    String kbId,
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
    double score,
    Integer keywordRank,
    Integer vectorRank,
    String explanation) {

  public static KnowledgeHitView from(KnowledgeHit hit) {
    var chunk = hit.chunk();
    return new KnowledgeHitView(
        hit.citation(),
        chunk.kbId(),
        chunk.docId(),
        chunk.docPath(),
        chunk.title(),
        chunk.headingPath(),
        chunk.chunkIndex(),
        chunk.startLine(),
        chunk.endLine(),
        chunk.startPage(),
        chunk.endPage(),
        chunk.content(),
        chunk.tokenEstimate(),
        hit.score(),
        hit.keywordRank(),
        hit.vectorRank(),
        hit.explanation());
  }
}
