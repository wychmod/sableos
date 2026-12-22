package com.sableos.knowledge.parser;

import com.sableos.core.knowledge.KnowledgeErrorCode;
import com.sableos.core.knowledge.KnowledgeException;
import java.nio.charset.StandardCharsets;
import java.util.List;

/** Markdown/纯文本共用 UTF-8 直读；Markdown 保留标题语法供切分器识别。 */
public final class MarkdownParser implements KnowledgeParser {

  private static final String LINE_SEPARATOR = "\\R";

  @Override
  public DocumentKind kind() {
    return DocumentKind.MARKDOWN;
  }

  @Override
  public ParsedDocument parse(ValidatedDocument document) {
    String text = new String(document.copyBytes(), StandardCharsets.UTF_8);
    if (text.isBlank()) {
      throw new KnowledgeException(KnowledgeErrorCode.DOCUMENT_REJECTED, "Markdown 文档为空");
    }
    return new ParsedDocument(
        title(document, text), DocumentKind.MARKDOWN.contentType(), text, List.of());
  }

  private static String title(ValidatedDocument document, String text) {
    for (String line : text.split(LINE_SEPARATOR, -1)) {
      String trimmed = line.trim();
      if (trimmed.startsWith("# ")) {
        return trimmed.substring(2).trim();
      }
    }
    return document.fileName();
  }
}
