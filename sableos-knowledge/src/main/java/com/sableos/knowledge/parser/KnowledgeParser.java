package com.sableos.knowledge.parser;

/** 单一格式解析器；格式分派由 {@link DocumentParser} 的显式映射完成。 */
public interface KnowledgeParser {

  DocumentKind kind();

  ParsedDocument parse(ValidatedDocument document);
}
