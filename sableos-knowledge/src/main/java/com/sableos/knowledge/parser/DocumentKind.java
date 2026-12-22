package com.sableos.knowledge.parser;

import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/** 支持的文件类型与扩展名白名单（唯一真相源）。 */
public enum DocumentKind {
  MARKDOWN(".md", "text/markdown"),
  TEXT(".txt", "text/plain"),
  HTML(".html", "text/html"),
  CSV(".csv", "text/csv"),
  JSON(".json", "application/json"),
  PDF(".pdf", "application/pdf");

  private final String extension;
  private final String contentType;

  DocumentKind(String extension, String contentType) {
    this.extension = extension;
    this.contentType = contentType;
  }

  public String extension() {
    return extension;
  }

  public String contentType() {
    return contentType;
  }

  public static List<String> allowedExtensions() {
    return List.of(".md", ".txt", ".html", ".csv", ".json", ".pdf");
  }

  public static Optional<DocumentKind> fromPath(Path path) {
    if (path == null) {
      return Optional.empty();
    }
    Path fileName = path.getFileName();
    if (fileName == null) {
      return Optional.empty();
    }
    String name = fileName.toString().toLowerCase(Locale.ROOT);
    for (DocumentKind kind : values()) {
      if (name.endsWith(kind.extension)) {
        return Optional.of(kind);
      }
    }
    return Optional.empty();
  }
}
