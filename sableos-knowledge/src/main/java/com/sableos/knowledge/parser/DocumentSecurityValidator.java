package com.sableos.knowledge.parser;

import com.sableos.core.knowledge.KnowledgeErrorCode;
import com.sableos.core.knowledge.KnowledgeException;
import com.sableos.knowledge.KnowledgeHash;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Locale;

/**
 * 摄取入口安全校验：20 MiB 上限、扩展名白名单、UTF-8/魔数、路径穿越与符号链接逃逸。
 *
 * <p>校验与读取之间用「读取后再次核对长度」缩小 TOCTOU 窗口；真正的身份键是读取字节的 SHA-256。
 */
public final class DocumentSecurityValidator {

  public static final long DEFAULT_MAX_FILE_BYTES = 20L * 1024L * 1024L;

  private static final int MAX_SINGLE_FILE_NAME_LENGTH = 255;

  private final Path importRoot;
  private final long maxFileBytes;

  public DocumentSecurityValidator() {
    this(null, DEFAULT_MAX_FILE_BYTES);
  }

  public DocumentSecurityValidator(Path importRoot, long maxFileBytes) {
    this.importRoot = importRoot == null ? null : importRoot.toAbsolutePath().normalize();
    if (maxFileBytes < 1) {
      throw new IllegalArgumentException("maxFileBytes 必须 ≥ 1");
    }
    this.maxFileBytes = maxFileBytes;
  }

  public long maxFileBytes() {
    return maxFileBytes;
  }

  /** 管理台上传的字节校验：只接受单个安全文件名，不允许任何路径分量或软链接语义。 */
  public ValidatedDocument validateUpload(String fileName, byte[] content) {
    String safeName = safeUploadName(fileName);
    byte[] bytes = content == null ? new byte[0] : content.clone();
    if (bytes.length > maxFileBytes) {
      throw rejected(
          KnowledgeErrorCode.DOCUMENT_TOO_LARGE,
          "上传文档超过 " + maxFileBytes + " 字节上限：" + bytes.length);
    }
    DocumentKind kind =
        DocumentKind.fromPath(Path.of(safeName))
            .orElseThrow(
                () ->
                    rejected(
                        KnowledgeErrorCode.UNSUPPORTED_DOCUMENT_TYPE,
                        "不支持的扩展名；允许：" + String.join(", ", DocumentKind.allowedExtensions())));
    if (kind == DocumentKind.PDF) {
      verifyPdfMagic(bytes);
    } else {
      verifyUtf8Text(bytes);
    }
    Path logical = Path.of(safeName).toAbsolutePath().normalize();
    return new ValidatedDocument(
        logical, safeName, safeName, kind, bytes, KnowledgeHash.sha256Hex(bytes));
  }

  public ValidatedDocument validate(Path source) {
    if (source == null) {
      throw rejected(KnowledgeErrorCode.DOCUMENT_REJECTED, "文档路径不能为空");
    }
    Path absolute = source.toAbsolutePath().normalize();
    if (!Files.exists(absolute, LinkOption.NOFOLLOW_LINKS)) {
      throw rejected(KnowledgeErrorCode.DOCUMENT_REJECTED, "文档不存在：" + fileName(absolute));
    }
    if (Files.isSymbolicLink(absolute)) {
      throw rejected(KnowledgeErrorCode.SYMLINK_ESCAPE, "拒绝导入符号链接：" + fileName(absolute));
    }
    rejectSymlinkParents(absolute);
    Path real;
    try {
      real = absolute.toRealPath(LinkOption.NOFOLLOW_LINKS);
    } catch (IOException error) {
      throw rejected(KnowledgeErrorCode.DOCUMENT_REJECTED, "无法解析真实路径", error);
    }
    if (!Files.isRegularFile(real, LinkOption.NOFOLLOW_LINKS)) {
      throw rejected(KnowledgeErrorCode.DOCUMENT_REJECTED, "只允许导入普通文件");
    }
    if (importRoot != null) {
      Path rootReal;
      try {
        rootReal = Files.exists(importRoot) ? importRoot.toRealPath() : importRoot;
      } catch (IOException error) {
        throw rejected(KnowledgeErrorCode.PATH_TRAVERSAL, "导入根目录不可解析", error);
      }
      if (!real.startsWith(rootReal) || !absolute.startsWith(importRoot)) {
        throw rejected(KnowledgeErrorCode.PATH_TRAVERSAL, "文档路径越过导入根目录");
      }
    }

    DocumentKind kind =
        DocumentKind.fromPath(real)
            .orElseThrow(
                () ->
                    rejected(
                        KnowledgeErrorCode.UNSUPPORTED_DOCUMENT_TYPE,
                        "不支持的扩展名；允许：" + String.join(", ", DocumentKind.allowedExtensions())));

    long declaredSize;
    try {
      declaredSize = Files.size(real);
    } catch (IOException error) {
      throw rejected(KnowledgeErrorCode.DOCUMENT_REJECTED, "无法读取文件大小", error);
    }
    if (declaredSize > maxFileBytes) {
      throw rejected(
          KnowledgeErrorCode.DOCUMENT_TOO_LARGE, "文档超过 " + maxFileBytes + " 字节上限：" + declaredSize);
    }

    byte[] bytes;
    try {
      bytes = Files.readAllBytes(real);
    } catch (IOException error) {
      throw rejected(KnowledgeErrorCode.DOCUMENT_REJECTED, "读取文档失败", error);
    }
    if (bytes.length > maxFileBytes) {
      throw rejected(
          KnowledgeErrorCode.DOCUMENT_TOO_LARGE,
          "读取后文档超过 " + maxFileBytes + " 字节上限：" + bytes.length);
    }

    if (kind == DocumentKind.PDF) {
      verifyPdfMagic(bytes);
    } else {
      verifyUtf8Text(bytes);
    }

    String displayPath =
        importRoot == null
            ? fileName(real)
            : importRoot.relativize(absolute).toString().replace('\\', '/');
    return new ValidatedDocument(
        real, displayPath, fileName(real), kind, bytes, KnowledgeHash.sha256Hex(bytes));
  }

  private void rejectSymlinkParents(Path absolute) {
    Path current = absolute.getRoot();
    for (Path part : absolute) {
      current = current == null ? part : current.resolve(part);
      if (Files.isSymbolicLink(current)) {
        throw rejected(KnowledgeErrorCode.SYMLINK_ESCAPE, "路径包含符号链接：" + current);
      }
    }
  }

  private static String safeUploadName(String fileName) {
    if (fileName == null || fileName.isBlank()) {
      throw rejected(KnowledgeErrorCode.DOCUMENT_REJECTED, "上传文件名不能为空");
    }
    String trimmed = fileName.trim();
    if (trimmed.length() > MAX_SINGLE_FILE_NAME_LENGTH
        || trimmed.contains("/")
        || trimmed.contains("\\")
        || trimmed.contains("..")
        || trimmed.chars().anyMatch(Character::isISOControl)) {
      throw rejected(KnowledgeErrorCode.PATH_TRAVERSAL, "上传文件名非法");
    }
    Path path;
    try {
      path = Path.of(trimmed);
    } catch (RuntimeException invalid) {
      throw rejected(KnowledgeErrorCode.DOCUMENT_REJECTED, "上传文件名非法", invalid);
    }
    Path base = path.getFileName();
    if (base == null || !trimmed.equals(base.toString())) {
      throw rejected(KnowledgeErrorCode.PATH_TRAVERSAL, "上传文件名不得包含路径");
    }
    return trimmed;
  }

  private static void verifyPdfMagic(byte[] bytes) {
    byte[] magic = new byte[] {'%', 'P', 'D', 'F', '-'};
    if (bytes.length < magic.length) {
      throw rejected(KnowledgeErrorCode.DOCUMENT_REJECTED, "PDF 魔数缺失");
    }
    for (int index = 0; index < magic.length; index++) {
      if (bytes[index] != magic[index]) {
        throw rejected(KnowledgeErrorCode.DOCUMENT_REJECTED, "PDF 魔数不匹配");
      }
    }
  }

  private static void verifyUtf8Text(byte[] bytes) {
    if (containsNul(bytes)) {
      throw rejected(KnowledgeErrorCode.INVALID_DOCUMENT_ENCODING, "文本文件不得包含 NUL 字节");
    }
    try {
      CharBuffer decoded =
          StandardCharsets.UTF_8
              .newDecoder()
              .onMalformedInput(CodingErrorAction.REPORT)
              .onUnmappableCharacter(CodingErrorAction.REPORT)
              .decode(ByteBuffer.wrap(bytes));
      if (decoded.length() == 0) {
        return;
      }
    } catch (CharacterCodingException error) {
      throw rejected(KnowledgeErrorCode.INVALID_DOCUMENT_ENCODING, "文本不是合法 UTF-8", error);
    }
  }

  private static boolean containsNul(byte[] bytes) {
    for (byte value : bytes) {
      if (value == 0) {
        return true;
      }
    }
    return false;
  }

  private static String fileName(Path path) {
    Path name = path.getFileName();
    return name == null ? path.toString().toLowerCase(Locale.ROOT) : name.toString();
  }

  private static KnowledgeException rejected(KnowledgeErrorCode code, String message) {
    return new KnowledgeException(code, message, false);
  }

  private static KnowledgeException rejected(
      KnowledgeErrorCode code, String message, Throwable cause) {
    return new KnowledgeException(code, message, false, cause);
  }
}
