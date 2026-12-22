package com.sableos.persona;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 自定义人格文件存储：{@code <root>/<id>/PERSONA.md}。
 *
 * <p>每次读取都实时读盘，不缓存解析结果，避免外部手工编辑后列表与详情长期不一致。同一 id 的并发写由 {@link ReentrantLock} 串行化；锁只覆盖本对象的文件操作，不在
 * {@code synchronized} 中执行阻塞 IO。
 */
public final class PersonaStore {

  private static final Logger LOG = LoggerFactory.getLogger(PersonaStore.class);
  private static final String UNKNOWN_ID = "unknown";

  private final PersonaBoundaryValidator validator;
  private final PersonaMarkdownCodec codec;
  private final ConcurrentMap<String, ReentrantLock> locks = new ConcurrentHashMap<>();

  public PersonaStore(PersonaBoundaryValidator validator) {
    this(validator, new PersonaMarkdownCodec());
  }

  PersonaStore(PersonaBoundaryValidator validator, PersonaMarkdownCodec codec) {
    this.validator = validator;
    this.codec = codec;
  }

  /** 当前存储配置的单文件上限。 */
  public int maxFileBytes() {
    return validator.maxFileBytes();
  }

  /** 读取单条自定义人格；不存在返回空。 */
  public Optional<Persona> find(String id) {
    Path file = validator.verifyReadPath(id);
    if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
      return Optional.empty();
    }
    Persona persona = read(file);
    if (!id.equals(persona.id())) {
      throw new PersonaException(
          PersonaErrorCode.INVALID_PERSONA_DEFINITION,
          "人格 frontmatter.id 与目录名不一致：dir=" + id + ", id=" + persona.id());
    }
    return Optional.of(persona);
  }

  /** 扫描全部自定义人格；坏文件只形成诊断，不拖垮其余条目。 */
  public PersonaListing list() {
    Path root = validator.personasRoot();
    if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) {
      return new PersonaListing(List.of(), List.of());
    }
    if (Files.isSymbolicLink(root)) {
      throw new PersonaException(PersonaErrorCode.SYMLINK_ESCAPE, "人格根目录是符号链接，已拒绝");
    }
    List<Path> entries = listEntries(root);
    List<Persona> personas = new ArrayList<>();
    List<PersonaDiagnostic> diagnostics = new ArrayList<>();
    for (Path entry : entries) {
      String name = fileName(entry);
      if (Files.isSymbolicLink(entry)) {
        diagnostics.add(diagnostic(name, PersonaErrorCode.SYMLINK_ESCAPE, "人格目录是符号链接"));
        continue;
      }
      if (!Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS)) {
        continue;
      }
      try {
        PersonaMarkdownCodec.requireValidId(name);
        find(name)
            .ifPresentOrElse(
                personas::add,
                () ->
                    diagnostics.add(
                        diagnostic(name, PersonaErrorCode.PERSONA_NOT_FOUND, "目录下缺少 PERSONA.md")));
      } catch (PersonaException e) {
        diagnostics.add(diagnostic(name, e.code(), safe(e.getMessage())));
      } catch (StackOverflowError e) {
        diagnostics.add(diagnostic(name, PersonaErrorCode.INVALID_PERSONA_DEFINITION, "人格文件嵌套过深"));
      } catch (RuntimeException e) {
        diagnostics.add(diagnostic(name, PersonaErrorCode.INVALID_PERSONA_DEFINITION, "人格文件读取失败"));
      }
    }
    return new PersonaListing(personas, diagnostics);
  }

  /** 创建自定义人格；目录已存在（含大小写变体）即冲突。 */
  public Persona create(PersonaDraft draft) {
    if (draft == null) {
      throw new PersonaException(PersonaErrorCode.INVALID_PERSONA_DEFINITION, "人格定义不能为空");
    }
    PersonaMarkdownCodec.requireValidId(draft.id());
    String id = draft.id();
    ReentrantLock lock = lockFor(id);
    lock.lock();
    try {
      Path file = validator.verifyWritePath(id);
      Path dir = file.getParent();
      if (dir == null) {
        throw new PersonaException(PersonaErrorCode.PATH_OUTSIDE_BOUNDARY, "人格目录为空：" + id);
      }
      ensureNoCaseInsensitiveEntry(id);
      if (Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) {
        throw conflict(id);
      }
      String markdown = codec.serialize(draft, validator.maxFileBytes());
      boolean createdDir = false;
      try {
        Files.createDirectories(validator.personasRoot());
        validator.verifyWritePath(id);
        Files.createDirectory(dir);
        createdDir = true;
        writeAtomically(file, markdown, false);
      } catch (IOException e) {
        if (createdDir) {
          deleteQuietly(dir);
        }
        throw new PersonaException(PersonaErrorCode.PERSONA_IO_ERROR, "创建人格失败", e);
      } catch (RuntimeException e) {
        if (createdDir) {
          deleteQuietly(dir);
        }
        throw e;
      }
      LOG.info("自定义人格已创建：id={}", safe(id));
      return find(id)
          .orElseThrow(() -> new PersonaException(PersonaErrorCode.PERSONA_IO_ERROR, "人格写入后读取失败"));
    } finally {
      lock.unlock();
    }
  }

  /** 覆盖自定义人格；不存在返回 404 语义异常。 */
  public Persona update(String id, PersonaDraft draft) {
    PersonaMarkdownCodec.requireValidId(id);
    if (draft == null || !id.equals(draft.id())) {
      throw new PersonaException(PersonaErrorCode.INVALID_PERSONA_DEFINITION, "路径 id 与人格 id 不一致");
    }
    ReentrantLock lock = lockFor(id);
    lock.lock();
    try {
      Path file = validator.verifyWritePath(id);
      if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
        throw notFound(id);
      }
      String markdown = codec.serialize(draft, validator.maxFileBytes());
      writeAtomically(file, markdown, true);
      LOG.info("自定义人格已更新：id={}", safe(id));
      return find(id)
          .orElseThrow(() -> new PersonaException(PersonaErrorCode.PERSONA_IO_ERROR, "人格更新后读取失败"));
    } finally {
      lock.unlock();
    }
  }

  /** 删除自定义人格目录；不存在返回 404 语义异常。 */
  public void delete(String id) {
    PersonaMarkdownCodec.requireValidId(id);
    ReentrantLock lock = lockFor(id);
    lock.lock();
    try {
      Path dir = validator.verifyDeletePath(id);
      if (!Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) {
        throw notFound(id);
      }
      if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
        throw new PersonaException(PersonaErrorCode.PATH_OUTSIDE_BOUNDARY, "人格路径不是目录：" + id);
      }
      deleteRecursively(dir);
      LOG.info("自定义人格已删除：id={}", safe(id));
    } finally {
      lock.unlock();
    }
  }

  private Persona read(Path file) {
    byte[] bytes = validator.readBytes(file);
    return codec.parse(bytes, PersonaSource.CUSTOM, validator.maxFileBytes());
  }

  private List<Path> listEntries(Path root) {
    try (Stream<Path> stream = Files.list(root)) {
      return stream.sorted(Comparator.comparing(PersonaStore::fileName)).toList();
    } catch (IOException e) {
      throw new PersonaException(PersonaErrorCode.PERSONA_IO_ERROR, "扫描人格目录失败", e);
    }
  }

  private void ensureNoCaseInsensitiveEntry(String id) {
    Path root = validator.personasRoot();
    if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
      return;
    }
    for (Path entry : listEntries(root)) {
      if (PersonaText.equalsIgnoreCase(fileName(entry), id)) {
        throw conflict(id);
      }
    }
  }

  private static String fileName(Path path) {
    Path fileName = path.getFileName();
    if (fileName == null) {
      throw new PersonaException(PersonaErrorCode.PERSONA_IO_ERROR, "人格路径缺少文件名");
    }
    return fileName.toString();
  }

  private void writeAtomically(Path file, String content, boolean replace) {
    Path parent = file.getParent();
    if (parent == null) {
      throw new PersonaException(PersonaErrorCode.PATH_OUTSIDE_BOUNDARY, "人格文件父目录为空");
    }
    Path temp = null;
    try {
      temp = Files.createTempFile(parent, ".PERSONA-", ".tmp");
      byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
      try (FileChannel channel =
          FileChannel.open(temp, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
        channel.write(ByteBuffer.wrap(bytes));
        channel.force(true);
      }
      if (replace) {
        moveReplacing(temp, file);
      } else {
        moveNew(temp, file);
      }
      temp = null;
    } catch (IOException e) {
      throw new PersonaException(PersonaErrorCode.PERSONA_IO_ERROR, "写入人格文件失败", e);
    } finally {
      if (temp != null) {
        deleteQuietlyFile(temp);
      }
    }
  }

  private static void moveReplacing(Path temp, Path target) throws IOException {
    try {
      Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    } catch (AtomicMoveNotSupportedException e) {
      Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
    }
  }

  private static void moveNew(Path temp, Path target) throws IOException {
    try {
      Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE);
    } catch (AtomicMoveNotSupportedException e) {
      Files.move(temp, target);
    }
  }

  private ReentrantLock lockFor(String id) {
    return locks.computeIfAbsent(id, ignored -> new ReentrantLock());
  }

  private static PersonaException conflict(String id) {
    return new PersonaException(PersonaErrorCode.PERSONA_ID_CONFLICT, "自定义人格已存在：" + id);
  }

  private static PersonaException notFound(String id) {
    return new PersonaException(PersonaErrorCode.PERSONA_NOT_FOUND, "人格不存在：" + id);
  }

  private static PersonaDiagnostic diagnostic(String id, PersonaErrorCode code, String message) {
    return new PersonaDiagnostic(id == null ? UNKNOWN_ID : id, code.name(), message);
  }

  private static void deleteRecursively(Path dir) {
    try (Stream<Path> walk = Files.walk(dir)) {
      walk.sorted(Comparator.reverseOrder())
          .forEach(
              path -> {
                try {
                  Files.deleteIfExists(path);
                } catch (IOException e) {
                  throw new PersonaDeletionException(e);
                }
              });
    } catch (IOException | PersonaDeletionException e) {
      throw new PersonaException(PersonaErrorCode.PERSONA_IO_ERROR, "删除人格目录失败", e);
    }
  }

  private static void deleteQuietly(Path dir) {
    try {
      if (Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) {
        deleteRecursively(dir);
      }
    } catch (RuntimeException e) {
      LOG.warn("人格创建失败后的目录回滚也失败：dir={} reason={}", safe(String.valueOf(dir)), safe(e.getMessage()));
    }
  }

  private static void deleteQuietlyFile(Path file) {
    try {
      Files.deleteIfExists(file);
    } catch (IOException ignored) {
      LOG.warn("临时人格文件清理失败：file={}", safe(String.valueOf(file)));
    }
  }

  private static String safe(String value) {
    return value == null ? null : value.replaceAll("[\r\n]", "_");
  }

  private static final class PersonaDeletionException extends RuntimeException {
    private PersonaDeletionException(IOException cause) {
      super(cause);
    }
  }
}
