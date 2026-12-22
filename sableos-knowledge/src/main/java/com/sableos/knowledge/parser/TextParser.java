package com.sableos.knowledge.parser;

import com.sableos.core.knowledge.KnowledgeErrorCode;
import com.sableos.core.knowledge.KnowledgeException;
import java.nio.charset.StandardCharsets;
import java.util.List;

/** UTF-8 纯文本解析。 */
public final class TextParser implements KnowledgeParser {

  @Override
  public DocumentKind kind() {
    return DocumentKind.TEXT;
  }

  @Override
  public ParsedDocument parse(ValidatedDocument document) {
    String text = new String(document.copyBytes(), StandardCharsets.UTF_8);
    if (text.isBlank()) {
      throw new KnowledgeException(KnowledgeErrorCode.DOCUMENT_REJECTED, "文本文件为空");
    }
    return new ParsedDocument(
        document.fileName(), DocumentKind.TEXT.contentType(), text, List.of());
  }
}
