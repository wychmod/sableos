package com.sableos.core.filechange;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 025 / TC-025-01、TC-025-02、TC-025-05：受保护提交的双门闩竞态、软链重指越界、不受保护文件系统与批量全有或全无。
 *
 * <p>两个门闩（{@link CommitStageHook}）分别卡在「预校验后、加锁前」与「最终校验后、落盘前」，用来把并发窗口钉死。
 */
class ProtectedFileCommitterConcurrencyTest {

  private static final Clock CLOCK =
      Clock.fixed(Instant.parse("2026-03-01T10:00:00Z"), ZoneOffset.UTC);
  private static final String RUN_ID = "run-025";
  private static final String SESSION_ID = "web:lead:agent";

  @TempDir Path tempDir;

  private InMemoryFileChangeStore store;
  private DefaultFileVersionTracker tracker;
  private FileSnapshotManager snapshotManager;
  private FileChangePolicy policy;
  private Path sandboxRoot;

  @BeforeEach
  void setUp() throws IOException {
    store = new InMemoryFileChangeStore();
    tracker = new DefaultFileVersionTracker(64, CLOCK);
    snapshotManager =
        new FileSnapshotManager(
            tempDir.resolve("snapshots"),
            1_048_576L,
            OversizedSnapshotBehavior.REJECT_WRITE,
            null,
            CLOCK);
    policy =
        new FileChangePolicy(
            true,
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            tempDir,
            1_048_576L,
            OversizedSnapshotBehavior.REJECT_WRITE,
            8192,
            64);
    sandboxRoot = Files.createDirectories(tempDir.resolve("sandbox"));
  }

  // ---------- 门闩钩子 ----------

  /** 在指定阶段阻塞，直到 {@code release} 被放行。 */
  private static final class LatchHook implements CommitStageHook {

    private final CountDownLatch arrived = new CountDownLatch(1);
    private final CountDownLatch release = new CountDownLatch(1);
    private final boolean beforeLock;

    private LatchHook(boolean beforeLock) {
      this.beforeLock = beforeLock;
    }

    @Override
    public void afterPrecheckBeforeLock(java.nio.file.Path requestedPath) {
      if (beforeLock) {
        arrive();
      }
    }

    @Override
    public void afterFinalCheckBeforeCommit(java.nio.file.Path resolvedRealPath) {
      if (!beforeLock) {
        arrive();
      }
    }

    private void arrive() {
      arrived.countDown();
      try {
        if (!release.await(20, TimeUnit.SECONDS)) {
          throw new IllegalStateException("门闩未放行");
        }
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException("门闩被中断", e);
      }
    }
  }

  private DefaultProtectedFileCommitterImpl committer(
      FilesystemProtectionProbe probe, PathBoundaryChecker boundary, CommitStageHook hook) {
    return new DefaultProtectedFileCommitterImpl(
        store,
        tracker,
        probe,
        boundary,
        snapshotManager,
        policy,
        tempDir.resolve("locks"),
        hook,
        CLOCK);
  }

  private static PathBoundaryChecker allowAll() {
    return new PathBoundaryChecker() {
      @Override
      public void verifyRead(Path requestedPath, Path resolvedRealPath) {}

      @Override
      public void verifyWrite(Path requestedPath, Path resolvedRealPath) {}
    };
  }

  /** 只有 {@code root} 之内的路径放行，用于验软链重指后零写入。 */
  private static PathBoundaryChecker allowUnder(Path root) {
    return new PathBoundaryChecker() {
      @Override
      public void verifyRead(Path requestedPath, Path resolvedRealPath) {
        require(resolvedRealPath);
      }

      @Override
      public void verifyWrite(Path requestedPath, Path resolvedRealPath) {
        require(resolvedRealPath);
      }

      private void require(Path candidate) {
        if (!candidate.toAbsolutePath().normalize().startsWith(root.toAbsolutePath().normalize())) {
          throw new TaskWorkspaceBoundaryException("ws");
        }
      }
    };
  }

  private static FilesystemProtectionProbe cooperative() {
    return target -> CommitProtectionLevel.FULL_LOCAL_COOPERATIVE;
  }

  private static FilesystemProtectionProbe unprotected() {
    return target -> CommitProtectionLevel.UNPROTECTED;
  }

  private static FileCommitRequest write(
      String runId,
      Path target,
      FileVersion expected,
      java.util.function.Function<String, ContentTransformResult> transform) {
    return new FileCommitRequest(
        runId,
        SESSION_ID,
        null,
        null,
        "write_file",
        FileOperationType.WRITE,
        target,
        expected == null ? VersionCheckMode.MUST_NOT_EXIST : VersionCheckMode.REQUIRE_VERSION_MATCH,
        expected,
        null,
        false,
        transform);
  }

  private static java.util.function.Function<String, ContentTransformResult> setContent(
      String content) {
    return before -> new ContentTransformResult(content, "已写入");
  }

  @Test
  @DisplayName("TC-025-01：同版本并发写同一文件——恰好一次成功，另一次 409 且零写入")
  void concurrentSameVersionExactlyOneWins() throws Exception {
    Path target = sandboxRoot.resolve("shared.txt");
    Files.writeString(target, "base");
    DefaultProtectedFileCommitterImpl base =
        committer(cooperative(), allowAll(), CommitStageHook.NO_OP);
    FileVersion expected = base.inspect(target);

    LatchHook beforeLock = new LatchHook(true);
    AtomicInteger successes = new AtomicInteger();
    AtomicInteger conflicts = new AtomicInteger();
    DefaultProtectedFileCommitterImpl gated = committer(cooperative(), allowAll(), beforeLock);

    CountDownLatch started = new CountDownLatch(2);
    List<Future<?>> futures = new ArrayList<>();
    try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
      for (int i = 0; i < 2; i++) {
        String content = "winner-" + i;
        futures.add(
            workers.submit(
                () -> {
                  started.countDown();
                  try {
                    gated.commit(write(RUN_ID, target, expected, setContent(content)));
                    successes.incrementAndGet();
                  } catch (FileVersionConflictException e) {
                    conflicts.incrementAndGet();
                  }
                  return null;
                }));
      }
      assertThat(started.await(10, TimeUnit.SECONDS)).isTrue();
      assertThat(beforeLock.arrived.await(10, TimeUnit.SECONDS)).isTrue();
      beforeLock.release.countDown();
      for (Future<?> future : futures) {
        future.get(30, TimeUnit.SECONDS);
      }
    }

    assertThat(successes.get()).isEqualTo(1);
    assertThat(conflicts.get()).isEqualTo(1);
    assertThat(Files.readString(target)).startsWith("winner-");
  }

  @Test
  @DisplayName("TC-025-05：第二道门闩——最终校验通过后竞争者插不进来，锁释放后按新版本判 409")
  void competingCommitCannotInsertBeforeProtectedCommit() throws Exception {
    Path target = sandboxRoot.resolve("gated.txt");
    Files.writeString(target, "base");
    DefaultProtectedFileCommitterImpl base =
        committer(cooperative(), allowAll(), CommitStageHook.NO_OP);
    FileVersion expected = base.inspect(target);

    LatchHook afterFinalCheck = new LatchHook(false);
    AtomicInteger conflicts = new AtomicInteger();
    DefaultProtectedFileCommitterImpl gated = committer(cooperative(), allowAll(), afterFinalCheck);

    try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
      Future<?> winner =
          workers.submit(() -> gated.commit(write(RUN_ID, target, expected, setContent("winner"))));
      assertThat(afterFinalCheck.arrived.await(10, TimeUnit.SECONDS)).isTrue();

      Future<?> loser =
          workers.submit(
              () -> {
                try {
                  gated.commit(write(RUN_ID, target, expected, setContent("loser")));
                } catch (FileVersionConflictException e) {
                  conflicts.incrementAndGet();
                }
                return null;
              });

      // 门闩仍卡在「最终校验后、落盘前」：竞争者拿不到锁，既完不成也写不进磁盘。
      Thread.sleep(200L);
      assertThat(loser.isDone()).isFalse();
      assertThat(Files.readString(target)).isEqualTo("base");

      afterFinalCheck.release.countDown();
      winner.get(30, TimeUnit.SECONDS);
      loser.get(30, TimeUnit.SECONDS);
    }

    assertThat(conflicts.get()).isEqualTo(1);
    assertThat(Files.readString(target)).isEqualTo("winner");
  }

  @Test
  @DisplayName("TC-025-01：新建目标已被并发创建——MUST_NOT_EXIST 拒绝且原文件不被改写")
  void createMustNotExistRejectsWhenTargetAppeared() throws Exception {
    Path target = sandboxRoot.resolve("new.txt");
    DefaultProtectedFileCommitterImpl guarded =
        committer(cooperative(), allowAll(), CommitStageHook.NO_OP);
    guarded.commit(write(RUN_ID, target, null, setContent("first")));

    assertThatThrownBy(() -> guarded.commit(write(RUN_ID, target, null, setContent("second"))))
        .isInstanceOf(FileVersionConflictException.class);
    assertThat(Files.readString(target)).isEqualTo("first");
  }

  @Test
  @DisplayName("TC-025-05：软链改指向边界之外——边界校验在锁内重解析后拒绝，零写入")
  void symlinkRepointedOutsideBoundaryIsRejectedWithZeroWrites() throws Exception {
    Path outside = Files.createDirectories(tempDir.resolve("outside"));
    Path insideTarget = sandboxRoot.resolve("link.txt");
    Files.writeString(outside.resolve("victim.txt"), "original");
    try {
      Files.createSymbolicLink(insideTarget, outside.resolve("victim.txt"));
    } catch (UnsupportedOperationException | IOException e) {
      // 不支持软链的平台跳过本用例
      return;
    }
    DefaultProtectedFileCommitterImpl guarded =
        committer(cooperative(), allowUnder(sandboxRoot), CommitStageHook.NO_OP);

    assertThatThrownBy(
            () -> guarded.commit(write(RUN_ID, insideTarget, null, setContent("overwritten"))))
        .isInstanceOf(TaskWorkspaceBoundaryException.class);
    assertThat(Files.readString(outside.resolve("victim.txt"))).isEqualTo("original");
  }

  @Test
  @DisplayName("TC-025-05：不受保护的文件系统——直接拒绝提交，零写入")
  void unprotectedFilesystemIsRejected() throws Exception {
    Path target = sandboxRoot.resolve("blocked.txt");
    Files.writeString(target, "keep");
    DefaultProtectedFileCommitterImpl guarded =
        committer(unprotected(), allowAll(), CommitStageHook.NO_OP);

    assertThatThrownBy(() -> guarded.commit(write(RUN_ID, target, null, setContent("nope"))))
        .isInstanceOf(UnprotectedFilesystemException.class);
    assertThat(Files.readString(target)).isEqualTo("keep");
    assertThat(store.findByRunIdOrderBySeqAsc(RUN_ID)).isEmpty();
  }

  @Test
  @DisplayName("TC-025-05：内容变换失败（多编辑全有或全无）——异常抛出且磁盘零写入、无变更记录")
  void transformerFailureLeavesDiskUntouched() throws Exception {
    Path target = sandboxRoot.resolve("atomic.txt");
    Files.writeString(target, "line-a\nline-b");
    DefaultProtectedFileCommitterImpl guarded =
        committer(cooperative(), allowAll(), CommitStageHook.NO_OP);
    FileVersion expected = guarded.inspect(target);

    assertThatThrownBy(
            () ->
                guarded.commit(
                    write(
                        RUN_ID,
                        target,
                        expected,
                        before -> {
                          throw new IllegalArgumentException("第 2 个 edit 未找到原文本");
                        })))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(Files.readString(target)).isEqualTo("line-a\nline-b");
    assertThat(store.findByRunIdOrderBySeqAsc(RUN_ID)).isEmpty();
  }

  @Test
  @DisplayName("TC-025-02：审批绑定三元组在锁内复核——路径 / 基准版本 / diff 任一不符即 409")
  void approvalBindingIsRecheckedInsideLock() throws Exception {
    Path target = sandboxRoot.resolve("approved.txt");
    Files.writeString(target, "before");
    DefaultProtectedFileCommitterImpl guarded =
        committer(cooperative(), allowAll(), CommitStageHook.NO_OP);
    FileVersion pre = guarded.inspect(target);
    String real =
        FilePaths.normalize(FilePaths.resolveRealPath(target.toAbsolutePath().normalize()));
    String goodFingerprint = UnifiedDiffGenerator.fingerprint("approved.txt", "before", "after");

    ApprovalBinding good = new ApprovalBinding("ix-1", real, pre.hashOrAbsent(), goodFingerprint);
    FileCommitRequest approved =
        new FileCommitRequest(
            RUN_ID,
            SESSION_ID,
            null,
            null,
            "edit_file",
            FileOperationType.EDIT,
            target,
            VersionCheckMode.REQUIRE_VERSION_MATCH,
            pre,
            good,
            false,
            setContent("after"));
    guarded.commit(approved);
    assertThat(Files.readString(target)).isEqualTo("after");

    // 同一审批绑定再用于另一份内容：diff 指纹不符。
    FileVersion now = guarded.inspect(target);
    ApprovalBinding stale = new ApprovalBinding("ix-2", real, now.hashOrAbsent(), goodFingerprint);
    FileCommitRequest drifted =
        new FileCommitRequest(
            RUN_ID,
            SESSION_ID,
            null,
            null,
            "edit_file",
            FileOperationType.EDIT,
            target,
            VersionCheckMode.REQUIRE_VERSION_MATCH,
            now,
            stale,
            false,
            setContent("different"));
    assertThatThrownBy(() -> guarded.commit(drifted))
        .isInstanceOf(ApprovalTargetMismatchException.class)
        .hasMessageContaining("重新审批");
    assertThat(Files.readString(target)).isEqualTo("after");

    // 路径被换：审批的是另一个真实路径。
    ApprovalBinding wrongPath =
        new ApprovalBinding("ix-3", "/elsewhere/approved.txt", now.hashOrAbsent(), goodFingerprint);
    FileCommitRequest wrongTarget =
        new FileCommitRequest(
            RUN_ID,
            SESSION_ID,
            null,
            null,
            "edit_file",
            FileOperationType.EDIT,
            target,
            VersionCheckMode.REQUIRE_VERSION_MATCH,
            now,
            wrongPath,
            false,
            setContent("different"));
    assertThatThrownBy(() -> guarded.commit(wrongTarget))
        .isInstanceOf(ApprovalTargetMismatchException.class);
    assertThat(Files.readString(target)).isEqualTo("after");
  }

  @Test
  @DisplayName("提交成功后落一条 CONFIRMED 记录、写前快照存在、追踪器刷新到写后版本")
  void commitPersistsRecordSnapshotAndRefreshesTracker() throws Exception {
    Path target = sandboxRoot.resolve("tracked.txt");
    Files.writeString(target, "old");
    DefaultProtectedFileCommitterImpl guarded =
        committer(cooperative(), allowAll(), CommitStageHook.NO_OP);
    FileVersion pre = guarded.inspect(target);
    tracker.record(SESSION_ID, RUN_ID, pre);

    FileCommitResult result =
        guarded.commit(
            new FileCommitRequest(
                RUN_ID,
                SESSION_ID,
                null,
                null,
                "write_file",
                FileOperationType.WRITE,
                target,
                VersionCheckMode.REQUIRE_VERSION_MATCH,
                pre,
                null,
                false,
                setContent("new")));

    assertThat(result.record().attribution()).isEqualTo(FileChangeAttribution.CONFIRMED);
    assertThat(result.record().rollbackStatus()).isEqualTo(RollbackStatus.ACTIVE);
    assertThat(result.record().changeSeq()).isEqualTo(1);
    assertThat(result.record().snapshotPath()).isNotNull();
    assertThat(Files.exists(Path.of(result.record().snapshotPath()))).isTrue();
    assertThat(result.preVersion().sha256()).isEqualTo(pre.sha256());
    assertThat(result.postVersion().sha256()).isNotNull();

    Optional<TrackedFileVersion> tracked =
        tracker.find(SESSION_ID, FilePaths.resolveRealPath(target.toAbsolutePath().normalize()));
    assertThat(tracked).isPresent();
    assertThat(tracked.get().version().sha256()).isEqualTo(result.postVersion().sha256());
  }

  @Test
  @DisplayName("新建文件不留写前快照，回退即删除（rollbackStatus 仍为 ACTIVE）")
  void createLeavesNoSnapshotButStaysRollbackable() {
    Path target = sandboxRoot.resolve("fresh.txt");
    DefaultProtectedFileCommitterImpl guarded =
        committer(cooperative(), allowAll(), CommitStageHook.NO_OP);

    FileCommitResult result = guarded.commit(write(RUN_ID, target, null, setContent("hello")));

    assertThat(result.record().snapshotPath()).isNull();
    assertThat(result.record().preVersion().exists()).isFalse();
    assertThat(result.record().rollbackStatus()).isEqualTo(RollbackStatus.ACTIVE);
    assertThat(result.record().operationType()).isEqualTo(FileOperationType.WRITE);
    assertThat(new String(readAllBytes(target), StandardCharsets.UTF_8)).isEqualTo("hello");
  }

  private static byte[] readAllBytes(Path path) {
    try {
      return Files.readAllBytes(path);
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }
}
