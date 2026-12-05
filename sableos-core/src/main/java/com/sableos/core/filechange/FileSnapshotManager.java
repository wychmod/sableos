package com.sableos.core.filechange;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 写前快照捕获、读取与产物登记（025）。
 *
 * <p>快照落 {@code <snapshotsRoot>/<runId>/<changeId>.snap}；新建文件无需快照（回退即删除）。 超过体积上限按 {@link
 * OversizedSnapshotBehavior} 处置。
 */
public final class FileSnapshotManager {

  /** 建议保留期：自捕获起 7 天，034 接管后可覆盖。 */
  public static final Duration DEFAULT_RETENTION = Duration.ofDays(7);

  /** 清理扫描的最小间隔：避免每次提交都遍历整棵快照树。 */
  private static final Duration PRUNE_INTERVAL = Duration.ofHours(1);

  private static final Logger LOG = LoggerFactory.getLogger(FileSnapshotManager.class);

  private final Path snapshotsRoot;
  private final long maxSnapshotBytes;
  private final OversizedSnapshotBehavior oversizedBehavior;
  private final SnapshotArtifactRegistry registry;
  private final Clock clock;
  private final java.util.concurrent.atomic.AtomicReference<Instant> lastPrune =
      new java.util.concurrent.atomic.AtomicReference<>(Instant.EPOCH);

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification = "确认误报：registry 与 clock 是注入的协作者，本类不暴露它们、也不返回其内部集合。" + "撤销条件：新增暴露这些字段的 getter。")
  public FileSnapshotManager(
      Path snapshotsRoot,
      long maxSnapshotBytes,
      OversizedSnapshotBehavior oversizedBehavior,
      SnapshotArtifactRegistry registry,
      Clock clock) {
    this.snapshotsRoot = Objects.requireNonNull(snapshotsRoot, "snapshotsRoot 不能为空");
    this.maxSnapshotBytes = maxSnapshotBytes;
    this.oversizedBehavior =
        oversizedBehavior == null
            ? OversizedSnapshotBehavior.SKIP_SNAPSHOT_NON_ROLLBACKABLE
            : oversizedBehavior;
    this.registry = registry == null ? new NoOpSnapshotArtifactRegistry() : registry;
    this.clock = clock == null ? Clock.systemUTC() : clock;
  }

  /**
   * 捕获写前快照。
   *
   * @param changeId 变更标识（快照文件名）
   * @param runId 运行标识（快照目录段）
   * @param sessionId 会话标识
   * @param source 已解析的规范真实路径
   * @param preVersion 写前版本
   * @return 捕获结果；无需或已跳过快照时两个字段都为 {@code null}
   * @throws IllegalArgumentException 超限且策略为 {@link OversizedSnapshotBehavior#REJECT_WRITE}
   */
  public SnapshotCapture capture(
      String changeId, String runId, String sessionId, Path source, FileVersion preVersion) {
    maybePrune();
    if (!preVersion.exists()) {
      return new SnapshotCapture(null, null);
    }
    if (preVersion.sizeBytes() > maxSnapshotBytes) {
      return captureOversized();
    }
    byte[] bytes = readBytes(source);
    Path target = snapshotsRoot.resolve(safeSegment(runId)).resolve(changeId + ".snap");
    writeSnapshot(target, bytes);
    String artifactId =
        registry.register(
            new SnapshotArtifactRegistry.SnapshotPublish(
                changeId,
                runId,
                sessionId,
                FilePaths.normalize(target),
                bytes.length,
                Instant.now(clock).plus(DEFAULT_RETENTION)));
    return new SnapshotCapture(FilePaths.normalize(target), artifactId);
  }

  /** 读取快照字节；文件不存在时返回空。 */
  public Optional<byte[]> read(String snapshotPath) {
    if (snapshotPath == null || snapshotPath.isBlank()) {
      return Optional.empty();
    }
    Path path = Path.of(snapshotPath);
    if (!Files.isRegularFile(path)) {
      return Optional.empty();
    }
    return Optional.of(readBytes(path));
  }

  /** 快照文件是否仍可读。 */
  public boolean exists(String snapshotPath) {
    return snapshotPath != null
        && !snapshotPath.isBlank()
        && Files.isRegularFile(Path.of(snapshotPath));
  }

  /**
   * 清理超过保留期的快照文件（保证快照目录不会无界增长）。
   *
   * <p>保留期内的快照是回退的前提，只删过期文件；扫描按 {@link #PRUNE_INTERVAL} 节流。034 接管保留策略后本方法退役。
   *
   * @return 实际删除的文件数
   */
  public int pruneExpired() {
    if (!Files.isDirectory(snapshotsRoot)) {
      return 0;
    }
    Instant cutoff = Instant.now(clock).minus(DEFAULT_RETENTION);
    int removed = 0;
    try (java.util.stream.Stream<Path> files = Files.walk(snapshotsRoot)) {
      for (Path candidate : files.filter(Files::isRegularFile).toList()) {
        if (isOlderThan(candidate, cutoff) && Files.deleteIfExists(candidate)) {
          removed++;
        }
      }
    } catch (IOException e) {
      LOG.warn("清理过期快照失败: root={}", FilePaths.normalize(snapshotsRoot).replaceAll("[\r\n]", "_"));
      return removed;
    }
    if (removed > 0) {
      LOG.info("已清理过期写前快照: count={}", removed);
    }
    return removed;
  }

  private void maybePrune() {
    Instant now = Instant.now(clock);
    Instant previous = lastPrune.get();
    if (Duration.between(previous, now).compareTo(PRUNE_INTERVAL) < 0) {
      return;
    }
    if (lastPrune.compareAndSet(previous, now)) {
      pruneExpired();
    }
  }

  private static boolean isOlderThan(Path path, Instant cutoff) {
    try {
      return Files.getLastModifiedTime(path).toInstant().isBefore(cutoff);
    } catch (IOException e) {
      return false;
    }
  }

  private SnapshotCapture captureOversized() {
    if (oversizedBehavior == OversizedSnapshotBehavior.REJECT_WRITE) {
      throw new IllegalArgumentException("目标文件超过写前快照体积上限，已拒绝本次写入");
    }
    return new SnapshotCapture(null, null);
  }

  private static byte[] readBytes(Path source) {
    try {
      return Files.readAllBytes(source);
    } catch (IOException e) {
      throw new UncheckedIOException("读取目标文件失败", e);
    }
  }

  private static void writeSnapshot(Path target, byte[] bytes) {
    Path parent = target.getParent();
    if (parent == null) {
      throw new UncheckedIOException(new IOException("快照路径缺少父目录: " + target));
    }
    try {
      Files.createDirectories(parent);
      try (FileChannel channel =
          FileChannel.open(
              target,
              StandardOpenOption.CREATE,
              StandardOpenOption.WRITE,
              StandardOpenOption.TRUNCATE_EXISTING)) {
        ByteBuffer buffer = ByteBuffer.wrap(bytes);
        while (buffer.hasRemaining()) {
          channel.write(buffer);
        }
        channel.force(true);
      }
    } catch (IOException e) {
      throw new UncheckedIOException("写入写前快照失败", e);
    }
  }

  /** 运行标识可能为空或含分隔符，落到目录段前做一次收敛。 */
  private static String safeSegment(String runId) {
    if (runId == null || runId.isBlank()) {
      return "standalone";
    }
    return runId.replaceAll("[^A-Za-z0-9_.-]", "_");
  }

  /**
   * 快照捕获结果。
   *
   * @param snapshotPath 快照文件路径（规范串）；未捕获为 {@code null}
   * @param artifactId 034 产物 ID；未登记为 {@code null}
   */
  public record SnapshotCapture(String snapshotPath, String artifactId) {}
}
