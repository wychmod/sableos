package com.sableos.core.filechange;

import com.sableos.core.trace.TraceContext;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * {@link ProtectedFileCommitter} 的默认实现（025 / FR-001）。
 *
 * <p>临界区（双层锁内）一次性完成：保护级别核查 → {@code NOFOLLOW_LINKS} 实路径重解析 → {@link PathBoundaryChecker} 二次校验 →
 * {@link FileVersion} 与 {@link ApprovalBinding} 复核 → 写前快照 → 内容变换 → 平台受保护物理提交 → 记录落库与追踪器刷新。
 *
 * <p>进程内锁用 {@code ReentrantLock} 分条（256 条，按规范路径哈希），<b>绝不在 {@code synchronized} 内做 I/O</b> （JDK 21
 * 虚拟线程钉住红线）；跨进程用 {@code FileChannel.lock()} 锁文件，锁文件落在 {@code locksRoot}，不污染业务仓库目录。
 */
public final class DefaultProtectedFileCommitterImpl implements ProtectedFileCommitter {

  private static final Logger LOG =
      LoggerFactory.getLogger(DefaultProtectedFileCommitterImpl.class);

  private static final int LOCK_STRIPES = 256;
  private static final String LOCK_FILE_SUFFIX = ".lock";
  private static final String TEMP_PREFIX = ".sableos-";
  private static final String TEMP_SUFFIX = ".tmp";
  private static final String DIRECTORY_REJECTED = "目标路径是目录，不支持按文件提交";

  private final FileChangeStore changeStore;
  private final FileVersionTracker versionTracker;
  private final FilesystemProtectionProbe protectionProbe;
  private final PathBoundaryChecker boundaryChecker;
  private final FileSnapshotManager snapshotManager;
  private final FileChangePolicy policy;
  private final Path locksRoot;
  private final CommitStageHook stageHook;
  private final Clock clock;
  private final ReentrantLock[] stripes;

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification = "确认误报：全部参数都是注入的协作者，本类不暴露它们、也不返回其内部集合。" + "撤销条件：新增暴露这些字段的 getter。")
  public DefaultProtectedFileCommitterImpl(
      FileChangeStore changeStore,
      FileVersionTracker versionTracker,
      FilesystemProtectionProbe protectionProbe,
      PathBoundaryChecker boundaryChecker,
      FileSnapshotManager snapshotManager,
      FileChangePolicy policy,
      Path locksRoot,
      CommitStageHook stageHook,
      Clock clock) {
    this.changeStore = Objects.requireNonNull(changeStore, "changeStore 不能为空");
    this.versionTracker = Objects.requireNonNull(versionTracker, "versionTracker 不能为空");
    this.protectionProbe = Objects.requireNonNull(protectionProbe, "protectionProbe 不能为空");
    this.boundaryChecker = Objects.requireNonNull(boundaryChecker, "boundaryChecker 不能为空");
    this.snapshotManager = Objects.requireNonNull(snapshotManager, "snapshotManager 不能为空");
    this.policy = Objects.requireNonNull(policy, "policy 不能为空");
    this.locksRoot = Objects.requireNonNull(locksRoot, "locksRoot 不能为空");
    this.stageHook = stageHook == null ? CommitStageHook.NO_OP : stageHook;
    this.clock = clock == null ? Clock.systemUTC() : clock;
    this.stripes = new ReentrantLock[LOCK_STRIPES];
    for (int i = 0; i < LOCK_STRIPES; i++) {
      stripes[i] = new ReentrantLock();
    }
  }

  @Override
  public FileVersion inspect(Path requestedPath) {
    Path resolvedReal = FilePaths.resolveRealPath(requestedPath.toAbsolutePath().normalize());
    boundaryChecker.verifyRead(requestedPath, resolvedReal);
    return readVersion(resolvedReal);
  }

  @Override
  public FileCommitResult commit(FileCommitRequest request) {
    Objects.requireNonNull(request, "request 不能为空");
    Path requested = Objects.requireNonNull(request.requestedPath(), "requestedPath 不能为空");
    stageHook.afterPrecheckBeforeLock(requested);
    // 条带键与跨进程锁键都必须取「实路径」：同一实文件经不同请求路径进来要落同一条带，
    // 否则同 JVM 内会拿到同一把 FileChannel 锁而抛 OverlappingFileLockException。
    Path stripeKey = FilePaths.resolveRealPath(requested.toAbsolutePath().normalize());
    ReentrantLock inProcess = stripeFor(FilePaths.normalize(stripeKey));
    inProcess.lock();
    try {
      return commitLocked(request, requested);
    } finally {
      inProcess.unlock();
    }
  }

  private FileCommitResult commitLocked(FileCommitRequest request, Path requested) {
    Path resolvedReal = FilePaths.resolveRealPath(requested.toAbsolutePath().normalize());
    String changeId = FileChangeIds.newChangeId();
    try (CrossProcessLock guard = acquireFileLock(resolvedReal)) {
      // 保护级别探测必须在锁内、且按实路径探测：锁外探测会被「探测后、取锁前把软链改指向网络盘」绕过。
      CommitProtectionLevel level = probeProtection(resolvedReal);
      boundaryChecker.verifyWrite(requested, resolvedReal);
      FileVersion preVersion = readVersion(resolvedReal);
      requireVersionMatch(request, requested, resolvedReal, preVersion);
      requireTargetSizeAllowed(preVersion);
      String before = preVersion.exists() ? readString(resolvedReal) : null;
      ContentTransformResult transformed = applyTransform(request, before);
      String after = request.deleteTarget() ? null : transformed.newContent();
      String displayName = displayName(requested);
      String fingerprint = UnifiedDiffGenerator.fingerprint(displayName, before, after);
      requireApprovalMatch(request, resolvedReal, preVersion, fingerprint);
      stageHook.afterFinalCheckBeforeCommit(resolvedReal);
      FileSnapshotManager.SnapshotCapture snapshot =
          snapshotManager.capture(
              changeId, request.runId(), request.sessionId(), resolvedReal, preVersion);
      FileVersion postVersion = writePhysically(resolvedReal, after, preVersion, level);
      FileChangeRecord record =
          persistRecord(
              request,
              resolvedReal,
              preVersion,
              postVersion,
              fingerprint,
              displayName,
              before,
              after,
              snapshot,
              changeId,
              level);
      versionTracker.record(request.sessionId(), request.runId(), postVersion);
      LOG.info(
          "受保护文件提交完成: changeId={} tool={} op={} level={} pre={} post={}",
          sanitize(record.changeId()),
          sanitize(record.toolName()),
          sanitize(String.valueOf(record.operationType())),
          sanitize(String.valueOf(level)),
          sanitize(preVersion.hashOrAbsent()),
          sanitize(postVersion.hashOrAbsent()));
      return new FileCommitResult(
          record, preVersion, postVersion, level, transformed.summaryMessage());
    }
  }

  private CommitProtectionLevel probeProtection(Path requested) {
    CommitProtectionLevel level = protectionProbe.probe(requested);
    if (!level.isProtected()) {
      throw new UnprotectedFilesystemException("FILESYSTEM_NOT_PROTECTED");
    }
    return level;
  }

  private void requireVersionMatch(
      FileCommitRequest request, Path requested, Path resolvedReal, FileVersion preVersion) {
    String normalized = FilePaths.normalize(resolvedReal);
    if (request.versionCheckMode() == VersionCheckMode.MUST_NOT_EXIST) {
      if (preVersion.exists() || FilePaths.existsNoFollow(requested.toAbsolutePath().normalize())) {
        throw new FileVersionConflictException(
            normalized, FileVersion.ABSENT_HASH, preVersion.hashOrAbsent());
      }
      return;
    }
    if (request.versionCheckMode() == VersionCheckMode.REQUIRE_VERSION_MATCH) {
      FileVersion expected = request.expectedVersion();
      if (expected == null) {
        throw new IllegalArgumentException("版本校验模式要求提供 expectedVersion");
      }
      if (!expected.matches(preVersion)) {
        throw new FileVersionConflictException(
            normalized, expected.hashOrAbsent(), preVersion.hashOrAbsent());
      }
    }
  }

  private void requireTargetSizeAllowed(FileVersion preVersion) {
    if (preVersion.exists() && !FileChangePolicy.isTargetSizeAllowed(preVersion.sizeBytes())) {
      throw new IllegalArgumentException(
          "既有目标超过受保护提交可读取上限（"
              + FileChangePolicy.maxTargetBytes()
              + " 字节），拒绝提交: "
              + FilePaths.normalize(Path.of(preVersion.resolvedRealPath())));
    }
  }

  private void requireApprovalMatch(
      FileCommitRequest request, Path resolvedReal, FileVersion preVersion, String fingerprint) {
    ApprovalBinding binding = request.approvalBinding();
    if (binding == null) {
      return;
    }
    if (!FilePaths.normalize(resolvedReal).equals(binding.approvedRealPath())) {
      throw new ApprovalTargetMismatchException(binding.interactionId(), "REAL_PATH_CHANGED");
    }
    if (!preVersion.hashOrAbsent().equals(binding.approvedPreVersionHash())) {
      throw new ApprovalTargetMismatchException(binding.interactionId(), "PRE_VERSION_CHANGED");
    }
    if (!fingerprint.equals(binding.approvedDiffSha256())) {
      throw new ApprovalTargetMismatchException(binding.interactionId(), "DIFF_CHANGED");
    }
  }

  private static ContentTransformResult applyTransform(
      FileCommitRequest request, String beforeContent) {
    if (request.deleteTarget()) {
      return new ContentTransformResult(null, "已受保护删除目标文件");
    }
    Function<String, ContentTransformResult> transformer = request.contentTransformer();
    if (transformer == null) {
      throw new IllegalArgumentException("写操作必须提供内容变换");
    }
    return transformer.apply(beforeContent == null ? "" : beforeContent);
  }

  private FileVersion writePhysically(
      Path resolvedReal, String afterContent, FileVersion preVersion, CommitProtectionLevel level) {
    if (afterContent == null) {
      deleteTarget(resolvedReal);
      return FileVersion.absent(FilePaths.normalize(resolvedReal));
    }
    byte[] bytes = afterContent.getBytes(StandardCharsets.UTF_8);
    if (level == CommitProtectionLevel.FULL_LOCAL_MANDATORY) {
      writeMandatory(resolvedReal, bytes, preVersion.exists());
    } else {
      writeCooperative(resolvedReal, bytes, preVersion.exists());
    }
    return readVersion(resolvedReal);
  }

  /** Windows 强制排他：对目标文件句柄直接持锁，锁内截断写入（避免 ATOMIC_MOVE 与已开句柄冲突）。 */
  private static void writeMandatory(Path target, byte[] bytes, boolean existed) {
    Set<OpenOption> options = new LinkedHashSet<>();
    options.add(StandardOpenOption.WRITE);
    options.add(existed ? StandardOpenOption.CREATE : StandardOpenOption.CREATE_NEW);
    try (FileChannel channel = FileChannel.open(target, options)) {
      try (FileLock ignored = channel.lock()) {
        channel.truncate(0);
        channel.position(0);
        ByteBuffer buffer = ByteBuffer.wrap(bytes);
        while (buffer.hasRemaining()) {
          channel.write(buffer);
        }
        channel.force(true);
      }
    } catch (IOException e) {
      throw new UncheckedIOException("受保护写入失败", e);
    }
  }

  /**
   * POSIX 协同：同目录临时文件 + fsync + 原子替换，崩溃不会留半截文件。
   *
   * <p>替换前把原文件的 POSIX 权限复制到临时文件，否则 {@code createTempFile} 的 0600 会让可执行脚本在编辑后丢掉 {@code
   * +x}。硬链接关系无法在原子替换下保留（这是崩溃安全与硬链接的固有取舍）。
   */
  private static void writeCooperative(Path target, byte[] bytes, boolean existed) {
    Path parent = target.getParent();
    if (parent == null) {
      throw new UncheckedIOException(new IOException("目标路径缺少父目录: " + target));
    }
    Path temp = null;
    try {
      temp = Files.createTempFile(parent, TEMP_PREFIX, TEMP_SUFFIX);
      if (existed) {
        copyPosixPermissions(target, temp);
      }
      try (FileChannel channel =
          FileChannel.open(temp, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
        ByteBuffer buffer = ByteBuffer.wrap(bytes);
        while (buffer.hasRemaining()) {
          channel.write(buffer);
        }
        channel.force(true);
      }
      moveAtomically(temp, target);
    } catch (IOException e) {
      throw new UncheckedIOException("受保护写入失败", e);
    } finally {
      deleteQuietly(temp);
    }
  }

  private static void copyPosixPermissions(Path source, Path temp) {
    try {
      Files.setPosixFilePermissions(temp, Files.getPosixFilePermissions(source));
    } catch (UnsupportedOperationException | IOException e) {
      LOG.debug("保留原文件权限失败（非 POSIX 文件系统或权限不可读）: {}", sanitize(FilePaths.normalize(source)));
    }
  }

  private static void moveAtomically(Path temp, Path target) throws IOException {
    try {
      Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    } catch (AtomicMoveNotSupportedException e) {
      Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
    }
  }

  private static void deleteTarget(Path target) {
    try {
      Files.deleteIfExists(target);
    } catch (IOException e) {
      throw new UncheckedIOException("受保护删除失败", e);
    }
  }

  private static void deleteQuietly(Path path) {
    if (path == null) {
      return;
    }
    try {
      Files.deleteIfExists(path);
    } catch (IOException e) {
      LOG.warn("清理临时文件失败: path={}", sanitize(FilePaths.normalize(path)));
    }
  }

  private FileChangeRecord persistRecord(
      FileCommitRequest request,
      Path resolvedReal,
      FileVersion preVersion,
      FileVersion postVersion,
      String fingerprint,
      String displayName,
      String before,
      String after,
      FileSnapshotManager.SnapshotCapture snapshot,
      String changeId,
      CommitProtectionLevel level) {
    Instant now = Instant.now(clock);
    String diff = UnifiedDiffGenerator.render(displayName, before, after);
    FileChangeRecord record =
        new FileChangeRecord(
            changeId,
            request.runId(),
            request.sessionId(),
            request.workspaceId(),
            request.toolCallId(),
            request.toolName(),
            request.operationType(),
            FileChangeAttribution.CONFIRMED,
            changeStore.nextChangeSeq(request.runId()),
            sanitize(FilePaths.normalize(request.requestedPath())),
            FilePaths.normalize(resolvedReal),
            preVersion,
            postVersion,
            fingerprint,
            UnifiedDiffGenerator.truncatePreview(diff, policy.maxDiffPreviewBytes()),
            request.approvalBinding() == null ? null : request.approvalBinding().interactionId(),
            snapshot.artifactId(),
            snapshot.snapshotPath(),
            level,
            rollbackStatus(preVersion, snapshot),
            null,
            null,
            null,
            null,
            null,
            TraceContext.traceId(),
            now,
            now);
    changeStore.insert(record);
    return record;
  }

  private static RollbackStatus rollbackStatus(
      FileVersion preVersion, FileSnapshotManager.SnapshotCapture snapshot) {
    if (!preVersion.exists() || snapshot.snapshotPath() != null) {
      return RollbackStatus.ACTIVE;
    }
    return RollbackStatus.NOT_APPLICABLE;
  }

  private CrossProcessLock acquireFileLock(Path resolvedReal) {
    String key = FilePaths.normalize(resolvedReal);
    Path lockFile =
        locksRoot.resolve(
            UnifiedDiffGenerator.sha256Hex(key.getBytes(StandardCharsets.UTF_8))
                + LOCK_FILE_SUFFIX);
    try {
      Files.createDirectories(locksRoot);
      FileChannel channel =
          FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
      try {
        return new CrossProcessLock(channel, channel.lock());
      } catch (OverlappingFileLockException e) {
        channel.close();
        // 条带键已按实路径取，正常不会发生；发生即说明同 JVM 有并发路径绕过条带，fail-closed 并给出真实原因。
        throw new UnprotectedFilesystemException("LOCK_CONTENTION_IN_JVM");
      } catch (IOException | RuntimeException e) {
        channel.close();
        throw new UnprotectedFilesystemException("LOCK_PROBE_FAILED");
      }
    } catch (IOException e) {
      throw new UnprotectedFilesystemException("LOCK_PROBE_FAILED");
    }
  }

  private ReentrantLock stripeFor(String normalizedPath) {
    return stripes[Math.floorMod(normalizedPath.hashCode(), LOCK_STRIPES)];
  }

  private static FileVersion readVersion(Path resolvedReal) {
    String normalized = FilePaths.normalize(resolvedReal);
    if (!FilePaths.existsNoFollow(resolvedReal)) {
      return FileVersion.absent(normalized);
    }
    if (Files.isDirectory(resolvedReal, LinkOption.NOFOLLOW_LINKS)) {
      throw new IllegalArgumentException(DIRECTORY_REJECTED);
    }
    // 流式哈希：版本判据要逐字节精确，但不该把大文件整读进内存（read_file 会因此从「不 OOM」退化成 OOM）。
    return new FileVersion(
        normalized,
        true,
        FilePaths.sha256(resolvedReal),
        sizeOf(resolvedReal),
        lastModified(resolvedReal),
        fileKey(resolvedReal));
  }

  private static long sizeOf(Path path) {
    try {
      return Files.size(path);
    } catch (IOException e) {
      return -1L;
    }
  }

  private static byte[] readBytes(Path path) {
    try {
      return Files.readAllBytes(path);
    } catch (IOException e) {
      throw new UncheckedIOException("读取目标文件失败", e);
    }
  }

  private static String readString(Path path) {
    return new String(readBytes(path), StandardCharsets.UTF_8);
  }

  private static Instant lastModified(Path path) {
    try {
      return Files.getLastModifiedTime(path).toInstant();
    } catch (IOException e) {
      return null;
    }
  }

  private static String fileKey(Path path) {
    try {
      Object key =
          Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS)
              .fileKey();
      return key == null ? null : key.toString();
    } catch (IOException e) {
      return null;
    }
  }

  private static String displayName(Path requested) {
    Path fileName = requested.getFileName();
    return fileName == null ? FilePaths.normalize(requested) : fileName.toString();
  }

  private static String sanitize(String value) {
    return value == null ? null : value.replaceAll("[\r\n]", "_");
  }

  /** 跨进程锁句柄：关闭时先释放 {@code FileLock} 再关闭通道。 */
  private static final class CrossProcessLock implements AutoCloseable {

    private final FileChannel channel;
    private final FileLock lock;

    private CrossProcessLock(FileChannel channel, FileLock lock) {
      this.channel = channel;
      this.lock = lock;
    }

    @Override
    public void close() {
      try {
        lock.release();
      } catch (IOException e) {
        LOG.warn("释放跨进程文件锁失败");
      }
      try {
        channel.close();
      } catch (IOException e) {
        LOG.warn("关闭锁文件通道失败");
      }
    }
  }
}
