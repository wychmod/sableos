package com.sableos.knowledge.parser;

import java.nio.file.Path;
import java.util.Objects;

/** 已通过路径、体积、扩展名、编码与魔数校验的只读文档。 */
public final class ValidatedDocument {

  private final Path realPath;
  private final String displayPath;
  private final String fileName;
  private final DocumentKind kind;
  private final byte[] bytes;
  private final String sha256;

  public ValidatedDocument(
      Path realPath,
      String displayPath,
      String fileName,
      DocumentKind kind,
      byte[] bytes,
      String sha256) {
    this.realPath = Objects.requireNonNull(realPath, "realPath");
    this.displayPath = Objects.requireNonNull(displayPath, "displayPath");
    this.fileName = Objects.requireNonNull(fileName, "fileName");
    this.kind = Objects.requireNonNull(kind, "kind");
    this.bytes = Objects.requireNonNull(bytes, "bytes").clone();
    this.sha256 = Objects.requireNonNull(sha256, "sha256");
  }

  public Path realPath() {
    return realPath;
  }

  public String displayPath() {
    return displayPath;
  }

  public String fileName() {
    return fileName;
  }

  public DocumentKind kind() {
    return kind;
  }

  /** 返回独立副本，解析器不能把内部缓冲带出生命周期。 */
  public byte[] copyBytes() {
    return bytes.clone();
  }

  public int sizeBytes() {
    return bytes.length;
  }

  public String sha256() {
    return sha256;
  }
}
