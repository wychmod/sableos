package com.sableos.knowledge.parser;

import java.util.List;
import java.util.Objects;

/** 解析后的归一化正文；PDF 页码边界仅在有页概念时非空。 */
public record ParsedDocument(
    String title, String contentType, String text, List<PageBoundary> pageBoundaries) {

  public ParsedDocument {
    title = title == null || title.isBlank() ? "Untitled" : title.trim();
    contentType = contentType == null ? "text/plain" : contentType;
    text = Objects.requireNonNull(text, "text");
    pageBoundaries = pageBoundaries == null ? List.of() : List.copyOf(pageBoundaries);
  }
}
