package com.sableos.persona;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;

/** 自定义人格文件系统的路径、符号链接与大小边界。 */
public final class PersonaBoundaryValidator {

  private final Path personasRoot;
  private final int maxFileBytes;

  public PersonaBoundaryValidator(Path personasRoot, int maxFileBytes) {
    if (maxFileBytes < 1) {
      throw new IllegalArgumentException("人格单文件上限必须为正数");
    }
    this.personasRoot = personasRoot.toAbsolutePath().normalize();
    this.maxFileBytes = maxFileBytes;
  }

  /** 人格根目录（绝对路径、已 normalize）。 */
  public Path personasRoot() {
    return personasRoot;
  }

  /** 单文件上限。 */
  public int maxFileBytes() {
    return maxFileBytes;
  }

  /** 合法 id 对应的目录；不访问文件系统。 */
  public Path personaDir(String id) {
    PersonaMarkdownCodec.requireValidId(id);
    Path target = personasRoot.resolve(id).normalize();
    requireInside(target);
    return target;
  }

  /** 合法 id 对应的 PERSONA.md；不访问文件系统。 */
  public Path personaFile(String id) {
    Path target = personaDir(id).resolve(PersonaMarkdownCodec.FILE_NAME).normalize();
    requireInside(target);
    return target;
  }

  /** 读取前校验：根、目录、文件本身都不得是外部符号链接。 */
  public Path verifyReadPath(String id) {
    Path dir = personaDir(id);
    Path file = personaFile(id);
    rejectSymlinks(dir, file);
    return file;
  }

  /** 写入前校验：允许目录/文件尚不存在，但已存在项不得是符号链接。 */
  public Path verifyWritePath(String id) {
    Path dir = personaDir(id);
    Path file = personaFile(id);
    rejectSymlinks(dir, file);
    if (Files.exists(dir, LinkOption.NOFOLLOW_LINKS)
        && !Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
      throw new PersonaException(PersonaErrorCode.PATH_OUTSIDE_BOUNDARY, "人格目录被非目录文件占用：" + id);
    }
    return file;
  }

  /** 删除前校验：与读取同一边界，目标可不存在。 */
  public Path verifyDeletePath(String id) {
    Path dir = personaDir(id);
    rejectSymlinks(dir, personaFile(id));
    return dir;
  }

  /** 读取文件字节并执行上限检查。 */
  public byte[] readBytes(Path file) {
    try {
      if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
        throw new PersonaException(PersonaErrorCode.PERSONA_NOT_FOUND, "人格文件不存在");
      }
      long size = Files.size(file);
      if (size > maxFileBytes) {
        throw new PersonaException(
            PersonaErrorCode.CONTENT_TOO_LARGE,
            "人格文件超过上限：actual=" + size + ", max=" + maxFileBytes);
      }
      byte[] bytes = Files.readAllBytes(file);
      if (bytes.length > maxFileBytes) {
        throw new PersonaException(
            PersonaErrorCode.CONTENT_TOO_LARGE,
            "人格文件超过上限：actual=" + bytes.length + ", max=" + maxFileBytes);
      }
      return bytes;
    } catch (IOException e) {
      throw new PersonaException(PersonaErrorCode.PERSONA_IO_ERROR, "读取人格文件失败", e);
    }
  }

  /**
   * 检查根、人格目录与文件：已存在的符号链接一律拒绝；已存在路径的 real path 必须仍在根内。
   *
   * <p>只拒绝上述三层，不跟随目录里的任意外部链接。创建时的临时文件另由存储层用 {@code CREATE_NEW} 与同目录移动保证不覆盖。
   */
  private void rejectSymlinks(Path dir, Path file) {
    rejectRootSymlink();
    rejectIfSymlink(dir, "人格目录是符号链接");
    rejectIfSymlink(file, "人格文件是符号链接");
    Path boundary = realBoundary();
    verifyRealInside(dir, boundary);
    verifyRealInside(file, boundary);
  }

  private void rejectRootSymlink() {
    if (Files.isSymbolicLink(personasRoot)) {
      throw new PersonaException(PersonaErrorCode.SYMLINK_ESCAPE, "人格根目录是符号链接，已拒绝");
    }
  }

  private static void rejectIfSymlink(Path path, String message) {
    if (Files.isSymbolicLink(path)) {
      throw new PersonaException(PersonaErrorCode.SYMLINK_ESCAPE, message);
    }
  }

  private Path realBoundary() {
    if (!Files.exists(personasRoot, LinkOption.NOFOLLOW_LINKS)) {
      return personasRoot;
    }
    try {
      return personasRoot.toRealPath();
    } catch (IOException e) {
      throw new PersonaException(PersonaErrorCode.PERSONA_IO_ERROR, "解析人格根目录失败", e);
    }
  }

  private static void verifyRealInside(Path path, Path boundary) {
    if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
      return;
    }
    try {
      Path real = path.toRealPath();
      if (!real.startsWith(boundary)) {
        throw new PersonaException(PersonaErrorCode.SYMLINK_ESCAPE, "人格路径越出根目录");
      }
    } catch (IOException e) {
      throw new PersonaException(PersonaErrorCode.PERSONA_IO_ERROR, "解析人格路径失败", e);
    }
  }

  private void requireInside(Path path) {
    if (!path.startsWith(personasRoot) || path.equals(personasRoot)) {
      throw new PersonaException(PersonaErrorCode.PATH_OUTSIDE_BOUNDARY, "人格路径越界");
    }
  }
}
