package com.sableos.knowledge.parser;

import com.sableos.core.knowledge.KnowledgeErrorCode;
import com.sableos.core.knowledge.KnowledgeException;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/** 显式格式分派：注册表只有六个固定实现，禁止 classpath 扫描。 */
public final class DocumentParser {

  private final Map<DocumentKind, KnowledgeParser> parsers;

  public DocumentParser() {
    this(
        List.of(
            new MarkdownParser(),
            new TextParser(),
            new HtmlParser(),
            new CsvParser(),
            new JsonParser(),
            new PdfParser()));
  }

  public DocumentParser(List<KnowledgeParser> parserList) {
    Map<DocumentKind, KnowledgeParser> registered = new EnumMap<>(DocumentKind.class);
    for (KnowledgeParser parser : parserList) {
      KnowledgeParser previous = registered.put(parser.kind(), parser);
      if (previous != null) {
        throw new IllegalArgumentException("重复注册解析器：" + parser.kind());
      }
    }
    for (DocumentKind kind : DocumentKind.values()) {
      if (!registered.containsKey(kind)) {
        throw new IllegalArgumentException("缺少解析器：" + kind);
      }
    }
    this.parsers = Map.copyOf(registered);
  }

  public ParsedDocument parse(ValidatedDocument document) {
    KnowledgeParser parser = parsers.get(document.kind());
    if (parser == null) {
      throw new KnowledgeException(
          KnowledgeErrorCode.UNSUPPORTED_DOCUMENT_TYPE, "不支持的文档类型：" + document.kind());
    }
    return parser.parse(document);
  }
}
