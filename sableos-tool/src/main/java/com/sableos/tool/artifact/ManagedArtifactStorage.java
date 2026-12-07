package com.sableos.tool.artifact;

import com.sableos.core.artifact.ArtifactCategory;
import com.sableos.core.artifact.ArtifactFileStore;
import com.sableos.core.artifact.ArtifactIds;
import com.sableos.core.artifact.ArtifactReasonCodes;
import com.sableos.core.artifact.ArtifactStorageException;
import com.sableos.tool.sandbox.ActionType;
import com.sableos.tool.sandbox.Sandbox;
import com.sableos.tool.sandbox.SandboxAction;
import com.sableos.tool.sandbox.SandboxViolationException;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;

/**
 * 受管文件适配器（034 / 契约 §2 第 3 步）。
 *
 * <p>删除的前提是四重核实：类别受管根、父目录链真实化后仍在根内、对象是普通单文件、大小与 SHA-256 都与登记一致；再叠加现行 {@code
 * Sandbox.enforce(FILE_WRITE)}。任一条不成立都保留目标并给出可读原因码，绝不按「目录前缀 + 文件名」盲删。
 *
 * <p><b>阻塞纪律</b>：本类不做认证，认证与工作区归属由核心服务决定；路径解析与 I/O 在事务外执行，不持有数据库连接。
 */
public final class ManagedArtifactStorage implements ArtifactFileStore {

  /** 存储键的绝对路径前缀（POSIX）。 */
  private static final String POSIX_ROOT = "/";

  /** 存储键的绝对路径前缀（Windows）。 */
  private static final String WINDOWS_ROOT = "\\";

  /** 目录回溯片段。 */
  private static final String PARENT_SEGMENT = "..";

  /** 单个受管文件的读取上限（防御性上界；超出按无法核实处理，不整读进内存）。 */
  private static final long MAX_ARTIFACT_BYTES = 64L * 1024L * 1024L;

  private final Path workspaceRoot;
  private final Map<ArtifactCategory, Path> roots;
  private final Sandbox sandbox;

  /**
   * @param workspaceRoot 工作区根（规范化绝对路径）
   * @param taskSnapshotRoot 025 写前快照根（默认 {@code <workspace.root>/snapshots}）
   * @param sandbox 现行沙箱；为 null 时一律按拒绝处理（fail-closed）
   */
  public ManagedArtifactStorage(Path workspaceRoot, Path taskSnapshotRoot, Sandbox sandbox) {
    this.workspaceRoot =
        Objects.requireNonNull(workspaceRoot, "workspaceRoot 不能为空").toAbsolutePath().normalize();
    Map<ArtifactCategory, Path> resolved = new EnumMap<>(ArtifactCategory.class);
    for (ArtifactCategory category : ArtifactCategory.values()) {
      Path root =
          category == ArtifactCategory.TASK_SNAPSHOT
              ? Objects.requireNonNull(taskSnapshotRoot, "taskSnapshotRoot 不能为空")
              : this.workspaceRoot.resolve(category.managedRelativeRoot());
      resolved.put(category, root.toAbsolutePath().normalize());
    }
    this.roots = Map.copyOf(resolved);
    this.sandbox = sandbox;
  }

  @Override
  public FileFingerprint publish(ArtifactCategory category, String storageKey, byte[] content) {
    if (content != null && content.length > MAX_ARTIFACT_BYTES) {
      throw new ArtifactStorageException("产物超过单文件上限");
    }
    Path target = resolve(category, storageKey);
    Path parent = target.getParent();
    if (parent == null) {
      throw new ArtifactStorageException("产物路径缺少父目录");
    }
    // 与删除同口径：发布也是写入，必须先过现行沙箱。
    enforce(ActionType.FILE_WRITE, target);
    try {
      prepareParent(category, parent);
      if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)
          && !Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
        // 目标已被换成软链或目录：绝不跟随写入，避免写到受管根外。
        throw new ArtifactStorageException("产物路径已被占用且不是普通文件");
      }
      try (FileChannel channel =
          FileChannel.open(
              target,
              StandardOpenOption.CREATE,
              StandardOpenOption.WRITE,
              StandardOpenOption.TRUNCATE_EXISTING,
              LinkOption.NOFOLLOW_LINKS)) {
        ByteBuffer buffer = ByteBuffer.wrap(content == null ? new byte[0] : content);
        while (buffer.hasRemaining()) {
          channel.write(buffer);
        }
        channel.force(true);
      }
    } catch (IOException e) {
      throw new ArtifactStorageException("发布受管产物失败", e);
    }
    return inspect(category, storageKey);
  }

  @Override
  public java.util.Optional<FileFingerprint> locate(ArtifactCategory category, String storageKey) {
    Path target = resolve(category, storageKey);
    Path parent = target.getParent();
    if (parent == null) {
      throw new ArtifactStorageException("产物路径缺少父目录");
    }
    Path realParent;
    try {
      realParent = parent.toRealPath();
    } catch (java.nio.file.NoSuchFileException missingParent) {
      if (Files.exists(parent, LinkOption.NOFOLLOW_LINKS)) {
        // 词法上存在但真实化失败：父目录是悬空软链，属「不可核实」而不是「确实没有」。
        throw new ArtifactStorageException("受管路径不可核实", missingParent);
      }
      // 父目录确实不存在才算缺失；但先要证明类别受管根还在（根被删 / 改名 / 未挂载时不能当缺失）。
      requireRootReal(category);
      return java.util.Optional.empty();
    } catch (IOException unverifiable) {
      throw new ArtifactStorageException("受管路径不可核实", unverifiable);
    }
    // 父链真实化后仍须在根内：父目录被换成指向根外的软链时按「无法核实」处理，不判缺失。
    requireInsideRoot(category, realParent);
    Path candidate = realParent.resolve(target.getFileName());
    if (!Files.exists(candidate, LinkOption.NOFOLLOW_LINKS)) {
      return java.util.Optional.empty();
    }
    return java.util.Optional.of(inspect(category, storageKey));
  }

  /**
   * 逐段核实 / 创建父目录，保证不会在类别受管根之外建目录。
   *
   * <p>先核实再创建：已存在的段必须能真实化且仍在根内，否则立刻拒绝；不存在的段由已核实的父目录向下创建。
   */
  private void prepareParent(ArtifactCategory category, Path parent) {
    Path realRoot = ensureRootReal(category);
    Path current = realRoot;
    for (Path segment : roots.get(category).relativize(parent)) {
      Path next = current.resolve(segment);
      if (Files.exists(next, LinkOption.NOFOLLOW_LINKS)) {
        try {
          current = next.toRealPath();
        } catch (IOException unverifiable) {
          throw new ArtifactStorageException("受管路径不可核实", unverifiable);
        }
        requireInsideRoot(category, current);
      } else {
        try {
          Files.createDirectory(next);
        } catch (java.nio.file.FileAlreadyExistsException concurrentCreate) {
          // 并发发布抢建同一目录段：已存在即继续核实。
          try {
            current = next.toRealPath();
          } catch (IOException unverifiable) {
            throw new ArtifactStorageException("受管路径不可核实", unverifiable);
          }
          requireInsideRoot(category, current);
          continue;
        } catch (IOException createFailed) {
          throw new ArtifactStorageException("创建受管目录失败", createFailed);
        }
        current = next;
      }
    }
  }

  /** 确保持有受管根（首次发布时创建），返回其真实路径。 */
  private Path ensureRootReal(ArtifactCategory category) {
    Path root = roots.get(category);
    try {
      return root.toRealPath();
    } catch (java.nio.file.NoSuchFileException missingRoot) {
      try {
        Files.createDirectories(root);
        return root.toRealPath();
      } catch (IOException createFailed) {
        throw new ArtifactStorageException("类别受管根不可核实", createFailed);
      }
    } catch (IOException unverifiable) {
      throw new ArtifactStorageException("类别受管根不可核实", unverifiable);
    }
  }

  /** 类别受管根必须已存在且可真实化；否则无法核实，按失败处理。 */
  private Path requireRootReal(ArtifactCategory category) {
    try {
      return roots.get(category).toRealPath();
    } catch (IOException missingRoot) {
      throw new ArtifactStorageException("类别受管根不可核实", missingRoot);
    }
  }

  @Override
  public FileFingerprint inspect(ArtifactCategory category, String storageKey) {
    Path target = resolve(category, storageKey);
    Path real = requireRegularFile(target);
    requireInsideRoot(category, real);
    byte[] content;
    try {
      long size = Files.size(real);
      if (size > MAX_ARTIFACT_BYTES) {
        throw new ArtifactStorageException("产物超过单文件上限");
      }
      content = Files.readAllBytes(real);
    } catch (IOException e) {
      throw new ArtifactStorageException("读取受管产物失败", e);
    }
    String sha = ArtifactIds.sha256Hex(content);
    long size = content.length;
    String fingerprint =
        ArtifactIds.sha256Hex(
            (real.toString() + "|" + size + "|" + sha)
                .getBytes(java.nio.charset.StandardCharsets.UTF_8));
    return new FileFingerprint(size, sha, "v1:" + fingerprint);
  }

  @Override
  public InputStream open(ArtifactCategory category, String storageKey, long expectedSizeBytes) {
    Path target = resolve(category, storageKey);
    enforce(ActionType.FILE_READ, target);
    Path real = requireRegularFile(target);
    requireInsideRoot(category, real);
    try {
      long size = Files.size(real);
      if (expectedSizeBytes >= 0 && size != expectedSizeBytes) {
        throw new ArtifactStorageException(ArtifactReasonCodes.OBJECT_IDENTITY_MISMATCH);
      }
      return Files.newInputStream(real, StandardOpenOption.READ);
    } catch (IOException e) {
      throw new ArtifactStorageException("打开受管产物失败", e);
    }
  }

  @Override
  public DeleteOutcome delete(
      ArtifactCategory category, String storageKey, long expectedSizeBytes, String expectedSha256) {
    Path target = resolve(category, storageKey);
    try {
      enforce(ActionType.FILE_WRITE, target);
    } catch (SandboxViolationException denied) {
      return new DeleteOutcome(DeleteResult.FAILED, ArtifactReasonCodes.SANDBOX_DENIED);
    }
    if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
      return new DeleteOutcome(DeleteResult.ALREADY_ABSENT, ArtifactReasonCodes.ALREADY_EXPIRED);
    }
    Path real;
    try {
      real = target.toRealPath();
    } catch (IOException e) {
      return new DeleteOutcome(DeleteResult.FAILED, ArtifactReasonCodes.STORAGE_UNVERIFIED);
    }
    if (!Files.isRegularFile(real, LinkOption.NOFOLLOW_LINKS)) {
      return new DeleteOutcome(DeleteResult.FAILED, ArtifactReasonCodes.OBJECT_IDENTITY_MISMATCH);
    }
    if (!insideRoot(category, real)) {
      return new DeleteOutcome(DeleteResult.FAILED, ArtifactReasonCodes.OBJECT_IDENTITY_MISMATCH);
    }
    try {
      long size = Files.size(real);
      if (size != expectedSizeBytes) {
        return new DeleteOutcome(DeleteResult.FAILED, ArtifactReasonCodes.OBJECT_IDENTITY_MISMATCH);
      }
      if (size > MAX_ARTIFACT_BYTES) {
        return new DeleteOutcome(DeleteResult.FAILED, ArtifactReasonCodes.STORAGE_UNVERIFIED);
      }
      String sha = ArtifactIds.sha256Hex(Files.readAllBytes(real));
      if (expectedSha256 != null && !sameHash(expectedSha256, sha)) {
        // 同路径被替换成另一份内容：这不是我们登记的派生文件，保留并报告。
        return new DeleteOutcome(DeleteResult.FAILED, ArtifactReasonCodes.OBJECT_IDENTITY_MISMATCH);
      }
      Files.delete(real);
    } catch (IOException e) {
      return new DeleteOutcome(DeleteResult.FAILED, ArtifactReasonCodes.DELETE_FAILED);
    }
    return new DeleteOutcome(
        Files.exists(target, LinkOption.NOFOLLOW_LINKS)
            ? DeleteResult.FAILED
            : DeleteResult.DELETED,
        Files.exists(target, LinkOption.NOFOLLOW_LINKS) ? ArtifactReasonCodes.DELETE_FAILED : null);
  }

  /** 类别受管根（绝对路径，供生产端发布时定位）。 */
  public Path root(ArtifactCategory category) {
    return roots.get(category);
  }

  /** 常量时间比较摘要（避免 findsecbugs {@code UNSAFE_HASH_EQUALS}，也避免比较耗时泄露指纹）。 */
  private static boolean sameHash(String expected, String actual) {
    return MessageDigest.isEqual(
        expected.getBytes(StandardCharsets.UTF_8), actual.getBytes(StandardCharsets.UTF_8));
  }

  /** 工作区根（绝对路径）。 */
  public Path workspaceRoot() {
    return workspaceRoot;
  }

  private Path resolve(ArtifactCategory category, String storageKey) {
    if (category == null) {
      throw new ArtifactStorageException("产物类别不能为空");
    }
    if (storageKey == null || storageKey.isBlank()) {
      throw new ArtifactStorageException("存储键不能为空");
    }
    if (storageKey.startsWith(POSIX_ROOT)
        || storageKey.startsWith(WINDOWS_ROOT)
        || storageKey.contains(PARENT_SEGMENT)) {
      throw new ArtifactStorageException("存储键必须是受管根内的相对路径");
    }
    Path root = roots.get(category);
    Path resolved = root.resolve(storageKey).normalize();
    if (!resolved.startsWith(root)) {
      throw new ArtifactStorageException("存储键越出类别受管根");
    }
    return resolved;
  }

  private Path requireRegularFile(Path target) {
    try {
      Path real = target.toRealPath();
      if (!Files.isRegularFile(real, LinkOption.NOFOLLOW_LINKS)) {
        throw new ArtifactStorageException("受管产物不是普通文件");
      }
      return real;
    } catch (IOException e) {
      throw new ArtifactStorageException("受管产物不存在或不可读", e);
    } catch (UncheckedIOException e) {
      throw new ArtifactStorageException("受管产物不可读", e);
    }
  }

  private void requireInsideRoot(ArtifactCategory category, Path real) {
    if (!insideRoot(category, real)) {
      throw new ArtifactStorageException("受管产物越出类别受管根");
    }
  }

  private boolean insideRoot(ArtifactCategory category, Path real) {
    Path root = roots.get(category);
    try {
      Path realRoot = root.toRealPath();
      return real.startsWith(realRoot);
    } catch (IOException e) {
      return false;
    }
  }

  private void enforce(ActionType type, Path target) {
    if (sandbox == null) {
      // 没有沙箱就无法证明边界：fail-closed。
      throw new SandboxViolationException("沙箱未装配");
    }
    sandbox.enforce(new SandboxAction(type, target.toString()));
  }
}
