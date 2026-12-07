package com.sableos.core.filechange;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sableos.core.run.RunMode;
import com.sableos.core.run.RunNotFoundException;
import com.sableos.core.run.RunRecord;
import com.sableos.core.run.RunStatus;
import com.sableos.core.run.RunStore;
import com.sableos.core.security.DefaultAccessAuthorizer;
import com.sableos.core.security.ForbiddenException;
import com.sableos.core.security.Principal;
import com.sableos.core.security.PrincipalType;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

/** 025 / TC-025-03、TC-025-04：归属回退、用户改动冲突保留、Shell 未覆盖标记、快照过期、幂等与双审计。 */
class FileRollbackServiceTest {

  private static final Clock CLOCK =
      Clock.fixed(Instant.parse("2026-03-01T10:00:00Z"), ZoneOffset.UTC);
  private static final String RUN_ID = "run-rb";
  private static final String SESSION_ID = "web:lead:agent";
  private static final Principal OWNER = user("lead");
  private static final Principal OTHER = user("other");

  @TempDir Path tempDir;

  private InMemoryFileChangeStore store;
  private DefaultFileVersionTracker tracker;
  private FileSnapshotManager snapshotManager;
  private FileChangePolicy policy;
  private RunStore runStore;
  private RecordingFileChangePorts.RecordingAuditSink auditSink;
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
            true,
            List.of(),
            List.of(),
            List.of(),
            tempDir,
            1_048_576L,
            OversizedSnapshotBehavior.REJECT_WRITE,
            8192,
            64);
    sandboxRoot = Files.createDirectories(tempDir.resolve("sandbox"));
    runStore = Mockito.mock(RunStore.class);
    Mockito.when(runStore.findById(RUN_ID)).thenReturn(Optional.of(run(RUN_ID, "lead")));
    auditSink = new RecordingFileChangePorts.RecordingAuditSink();
  }

  private static Principal user(String id) {
    return new Principal(id, PrincipalType.USER, Set.of(), Set.of());
  }

  private static RunRecord run(String runId, String owner) {
    return new RunRecord(
        runId,
        SESSION_ID,
        null,
        "agent",
        "web",
        RunMode.NORMAL,
        owner,
        "trace",
        RunStatus.RUNNING,
        null,
        null,
        false,
        0L,
        Instant.parse("2026-01-01T00:00:00Z"),
        Instant.parse("2026-01-01T00:00:00Z"),
        Instant.parse("2026-01-01T01:00:00Z"),
        null,
        Instant.parse("2026-01-01T00:00:00Z"));
  }

  private DefaultProtectedFileCommitterImpl committer() {
    return new DefaultProtectedFileCommitterImpl(
        store,
        tracker,
        target -> CommitProtectionLevel.FULL_LOCAL_COOPERATIVE,
        new PathBoundaryChecker() {
          @Override
          public void verifyRead(Path requestedPath, Path resolvedRealPath) {}

          @Override
          public void verifyWrite(Path requestedPath, Path resolvedRealPath) {}
        },
        snapshotManager,
        policy,
        tempDir.resolve("locks"),
        CommitStageHook.NO_OP,
        CLOCK);
  }

  private DefaultFileRollbackServiceImpl service(UncoveredChangeDetector detector) {
    return service(detector, new NoOpSnapshotArtifactRegistry());
  }

  private DefaultFileRollbackServiceImpl service(
      UncoveredChangeDetector detector, SnapshotArtifactRegistry registry) {
    return new DefaultFileRollbackServiceImpl(
        store,
        committer(),
        snapshotManager,
        registry,
        runStore,
        new DefaultAccessAuthorizer(false),
        auditSink,
        detector,
        CLOCK);
  }

  private FileCommitResult write(Path target, String content, FileVersion expected) {
    return committer()
        .commit(
            new FileCommitRequest(
                RUN_ID,
                SESSION_ID,
                null,
                null,
                "write_file",
                FileOperationType.WRITE,
                target,
                expected == null
                    ? VersionCheckMode.MUST_NOT_EXIST
                    : VersionCheckMode.REQUIRE_VERSION_MATCH,
                expected,
                null,
                false,
                before -> new ContentTransformResult(content, "已写入")));
  }

  @Test
  @DisplayName("TC-025-03：归属确认的变更回退成功——内容恢复为写前版本，审计落双份")
  void confirmedChangeRollsBackToPreVersion() throws IOException {
    Path target = sandboxRoot.resolve("a.txt");
    Files.writeString(target, "v1");
    FileVersion pre = committer().inspect(target);
    FileCommitResult committed = write(target, "v2", pre);
    assertThat(Files.readString(target)).isEqualTo("v2");

    RollbackReport report = service(null).rollback(RUN_ID, List.of(), OWNER);

    assertThat(report.restoredCount()).isEqualTo(1);
    assertThat(report.conflictCount()).isZero();
    assertThat(report.blockedCount()).isZero();
    assertThat(report.results())
        .singleElement()
        .satisfies(
            item -> {
              assertThat(item.outcome()).isEqualTo(RollbackItemOutcome.ROLLED_BACK);
              assertThat(item.restoredVersionHash()).isEqualTo(pre.sha256());
            });
    assertThat(Files.readString(target)).isEqualTo("v1");
    assertThat(store.findById(committed.record().changeId()).orElseThrow().rollbackStatus())
        .isEqualTo(RollbackStatus.ROLLED_BACK);
    assertThat(auditSink.entries()).hasSize(1);
    assertThat(auditSink.entries().get(0).success()).isTrue();
    // 回退本身也经受保护提交器落一条 ROLLBACK_RESTORE 记录。
    assertThat(store.findByRunIdOrderBySeqAsc(RUN_ID))
        .extracting(FileChangeRecord::operationType)
        .contains(FileOperationType.ROLLBACK_RESTORE);
  }

  @Test
  @DisplayName("TC-025-03：用户改过文件则保留冲突——零写入，实盘哈希记入 rollback_actual_hash")
  void userModifiedFileIsPreservedAsConflict() throws IOException {
    Path target = sandboxRoot.resolve("b.txt");
    Files.writeString(target, "v1");
    FileVersion pre = committer().inspect(target);
    FileCommitResult committed = write(target, "v2", pre);
    Files.writeString(target, "用户手改");
    String userHash = committer().inspect(target).hashOrAbsent();

    RollbackReport report = service(null).rollback(RUN_ID, List.of(), OWNER);

    assertThat(report.restoredCount()).isZero();
    assertThat(report.conflictCount()).isEqualTo(1);
    assertThat(Files.readString(target)).isEqualTo("用户手改");
    FileChangeRecord after = store.findById(committed.record().changeId()).orElseThrow();
    assertThat(after.rollbackStatus()).isEqualTo(RollbackStatus.ROLLBACK_CONFLICT);
    assertThat(after.rollbackActualHash()).isEqualTo(userHash);
    assertThat(auditSink.entries().get(0).success()).isFalse();
  }

  @Test
  @DisplayName("TC-025-03：Shell 未覆盖提示随预览与报告返回，且永远不进入自动回退")
  void shellChangesAreOnlyNoticed() throws IOException {
    Path target = sandboxRoot.resolve("c.txt");
    Files.writeString(target, "v1");
    write(target, "v2", committer().inspect(target));
    UncoveredChangeDetector detector =
        new RecordingFileChangePorts.FixedUncoveredDetector(
            List.of(
                new UncoveredChangeNotice(
                    "SHELL_TOOL", "call-1", "含未经确认的改动", FileChangeAttribution.UNCONFIRMED)));

    FileChangePreview preview = service(detector).preview(RUN_ID, OWNER);
    assertThat(preview.uncoveredCount()).isEqualTo(1);
    assertThat(preview.uncoveredNotices())
        .singleElement()
        .satisfies(
            notice ->
                assertThat(notice.attribution()).isEqualTo(FileChangeAttribution.UNCONFIRMED));

    RollbackReport report = service(detector).rollback(RUN_ID, List.of(), OWNER);
    assertThat(report.uncoveredNotices()).hasSize(1);
    assertThat(report.restoredCount()).isEqualTo(1);
  }

  @Test
  @DisplayName("TC-025-03：快照已被清理——标记 SNAPSHOT_EXPIRED，零写入")
  void expiredSnapshotIsReportedWithoutWriting() throws IOException {
    Path target = sandboxRoot.resolve("d.txt");
    Files.writeString(target, "v1");
    FileCommitResult committed = write(target, "v2", committer().inspect(target));
    Files.delete(Path.of(committed.record().snapshotPath()));

    RollbackReport report = service(null).rollback(RUN_ID, List.of(), OWNER);

    assertThat(report.results())
        .singleElement()
        .satisfies(
            item -> assertThat(item.outcome()).isEqualTo(RollbackItemOutcome.SNAPSHOT_EXPIRED));
    assertThat(Files.readString(target)).isEqualTo("v2");
    assertThat(store.findById(committed.record().changeId()).orElseThrow().rollbackStatus())
        .isEqualTo(RollbackStatus.SNAPSHOT_EXPIRED);
  }

  @Test
  @DisplayName("034 联动：回退读取快照前后申请并释放 ROLLBACK 保护引用")
  void rollbackAcquiresAndReleasesProtectedReference() throws IOException {
    Path target = sandboxRoot.resolve("g.txt");
    Files.writeString(target, "v1");
    FileCommitResult committed = write(target, "v2", committer().inspect(target));
    SnapshotArtifactRegistry registry = Mockito.mock(SnapshotArtifactRegistry.class);
    Mockito.when(registry.acquire(Mockito.anyString(), Mockito.any()))
        .thenReturn(new SnapshotArtifactRegistry.SnapshotAcquisition(true, null));

    RollbackReport report = service(null, registry).rollback(RUN_ID, List.of(), OWNER);

    assertThat(report.restoredCount()).isEqualTo(1);
    assertThat(Files.readString(target)).isEqualTo("v1");
    Mockito.verify(registry)
        .acquire(
            committed.record().snapshotArtifactId(),
            new SnapshotArtifactRegistry.SnapshotReference(
                "ROLLBACK", report.rollbackTraceId(), "lead"));
    Mockito.verify(registry)
        .release(
            committed.record().snapshotArtifactId(),
            new SnapshotArtifactRegistry.SnapshotReference(
                "ROLLBACK", report.rollbackTraceId(), "lead"));
  }

  @Test
  @DisplayName("034 联动：快照正在清理时拒绝回退，标记 SNAPSHOT_EXPIRED 且零写入")
  void rollbackIsRejectedWhileSnapshotIsBeingCleanedUp() throws IOException {
    Path target = sandboxRoot.resolve("h.txt");
    Files.writeString(target, "v1");
    FileCommitResult committed = write(target, "v2", committer().inspect(target));
    SnapshotArtifactRegistry registry = Mockito.mock(SnapshotArtifactRegistry.class);
    Mockito.when(registry.acquire(Mockito.anyString(), Mockito.any()))
        .thenReturn(new SnapshotArtifactRegistry.SnapshotAcquisition(false, "CLEANUP_IN_PROGRESS"));

    RollbackReport report = service(null, registry).rollback(RUN_ID, List.of(), OWNER);

    assertThat(report.results())
        .singleElement()
        .satisfies(
            item -> assertThat(item.outcome()).isEqualTo(RollbackItemOutcome.SNAPSHOT_EXPIRED));
    assertThat(Files.readString(target)).isEqualTo("v2");
    assertThat(store.findById(committed.record().changeId()).orElseThrow().rollbackStatus())
        .isEqualTo(RollbackStatus.SNAPSHOT_EXPIRED);
    Mockito.verify(registry, Mockito.never()).release(Mockito.anyString(), Mockito.any());
  }

  @Test
  @DisplayName("TC-025-03：重复回退幂等——第二次返回 ALREADY_ROLLED_BACK 且零磁盘写入")
  void repeatedRollbackIsIdempotent() throws IOException {
    Path target = sandboxRoot.resolve("e.txt");
    Files.writeString(target, "v1");
    write(target, "v2", committer().inspect(target));
    DefaultFileRollbackServiceImpl service = service(null);

    assertThat(service.rollback(RUN_ID, List.of(), OWNER).restoredCount()).isEqualTo(1);
    RollbackReport second = service.rollback(RUN_ID, List.of(), OWNER);

    assertThat(second.restoredCount()).isZero();
    assertThat(second.skippedCount()).isEqualTo(1);
    assertThat(Files.readString(target)).isEqualTo("v1");
  }

  @Test
  @DisplayName("TC-025-04：新建文件回退即受保护删除")
  void createdFileRollsBackByProtectedDelete() {
    Path target = sandboxRoot.resolve("f.txt");
    FileCommitResult committed = write(target, "brand-new", null);
    assertThat(committed.record().operationType()).isEqualTo(FileOperationType.WRITE);

    RollbackReport report = service(null).rollback(RUN_ID, List.of(), OWNER);

    assertThat(report.restoredCount()).isEqualTo(1);
    assertThat(Files.exists(target)).isFalse();
    assertThat(store.findByRunIdOrderBySeqAsc(RUN_ID))
        .extracting(FileChangeRecord::operationType)
        .contains(FileOperationType.ROLLBACK_DELETE);
  }

  @Test
  @DisplayName("TC-025-03：显式点名回退记录也被拒——不得用回退撤销上一次恢复")
  void explicitRollbackOfRollbackRecordIsRejected() throws IOException {
    Path target = sandboxRoot.resolve("i.txt");
    Files.writeString(target, "v1");
    write(target, "v2", committer().inspect(target));
    DefaultFileRollbackServiceImpl service = service(null);
    RollbackReport first = service.rollback(RUN_ID, List.of(), OWNER);
    assertThat(first.restoredCount()).isEqualTo(1);
    String rollbackChangeId =
        store.findByRunIdOrderBySeqAsc(RUN_ID).stream()
            .filter(record -> record.operationType().isRollback())
            .findFirst()
            .orElseThrow()
            .changeId();

    RollbackReport second = service.rollback(RUN_ID, List.of(rollbackChangeId), OWNER);

    assertThat(second.restoredCount()).isZero();
    assertThat(second.results())
        .singleElement()
        .satisfies(
            item ->
                assertThat(item.outcome())
                    .isEqualTo(RollbackItemOutcome.INELIGIBLE_ROLLBACK_ORIGINATED));
    assertThat(Files.readString(target)).isEqualTo("v1");
  }

  @Test
  @DisplayName("TC-025-03：快照内容与写前版本哈希不符——拒绝恢复，零写入")
  void tamperedSnapshotIsRejected() throws IOException {
    Path target = sandboxRoot.resolve("j.txt");
    Files.writeString(target, "v1");
    FileCommitResult committed = write(target, "v2", committer().inspect(target));
    Files.writeString(Path.of(committed.record().snapshotPath()), "被改写的快照");

    RollbackReport report = service(null).rollback(RUN_ID, List.of(), OWNER);

    assertThat(report.results())
        .singleElement()
        .satisfies(
            item -> assertThat(item.outcome()).isEqualTo(RollbackItemOutcome.SNAPSHOT_MISMATCH));
    assertThat(Files.readString(target)).isEqualTo("v2");
    assertThat(store.findById(committed.record().changeId()).orElseThrow().rollbackStatus())
        .isEqualTo(RollbackStatus.SNAPSHOT_EXPIRED);
  }

  @Test
  @DisplayName("TC-025-04：鉴权——非运行发起人 403、运行不存在 404、changeIds 越出该运行 400")
  void authorizationAndValidation() throws IOException {
    Path target = sandboxRoot.resolve("g.txt");
    Files.writeString(target, "v1");
    write(target, "v2", committer().inspect(target));
    DefaultFileRollbackServiceImpl service = service(null);

    assertThatThrownBy(() -> service.rollback(RUN_ID, List.of(), OTHER))
        .isInstanceOf(ForbiddenException.class);
    assertThatThrownBy(() -> service.listChanges("run-missing", OWNER))
        .isInstanceOf(RunNotFoundException.class);
    assertThatThrownBy(() -> service.rollback(RUN_ID, List.of("chg-not-in-run"), OWNER))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(Files.readString(target)).isEqualTo("v2");
  }

  @Test
  @DisplayName("预览：磁盘版本仍等于写后版本才标记可回退，用户改动后给出原因码")
  void previewReportsEligibility() throws IOException {
    Path target = sandboxRoot.resolve("h.txt");
    Files.writeString(target, "v1");
    write(target, "v2", committer().inspect(target));

    FileChangePreview clean = service(null).preview(RUN_ID, OWNER);
    assertThat(clean.rollbackableCount()).isEqualTo(1);
    assertThat(clean.confirmedChanges())
        .singleElement()
        .satisfies(item -> assertThat(item.ineligibleReason()).isNull());

    Files.writeString(target, "手改");
    FileChangePreview dirty = service(null).preview(RUN_ID, OWNER);
    assertThat(dirty.rollbackableCount()).isZero();
    assertThat(dirty.conflictedCount()).isEqualTo(1);
    assertThat(dirty.confirmedChanges())
        .singleElement()
        .satisfies(
            item -> {
              assertThat(item.rollbackEligible()).isFalse();
              assertThat(item.ineligibleReason()).isEqualTo("FILE_MODIFIED_EXTERNALLY");
            });
  }

  @Test
  @DisplayName("预览与清单都要求 018 运行级 READ 权限")
  void previewRequiresRunReadAccess() throws IOException {
    Path target = sandboxRoot.resolve("i.txt");
    Files.writeString(target, "v1");
    write(target, "v2", committer().inspect(target));
    DefaultFileRollbackServiceImpl service = service(null);

    assertThat(service.listChanges(RUN_ID, OWNER)).isNotEmpty();
    assertThatThrownBy(() -> service.preview(RUN_ID, OTHER)).isInstanceOf(ForbiddenException.class);
  }

  @Test
  @DisplayName("回退按 changeSeq 逆序处理：后做的先撤")
  void rollbackProcessesInReverseOrder() throws IOException {
    Path target = sandboxRoot.resolve("j.txt");
    Files.writeString(target, "v1");
    FileVersion v1 = committer().inspect(target);
    write(target, "v2", v1);
    write(target, "v3", committer().inspect(target));

    RollbackReport report = service(null).rollback(RUN_ID, List.of(), OWNER);

    assertThat(report.results()).hasSize(2);
    assertThat(report.restoredCount()).isEqualTo(2);
    assertThat(Files.readString(target)).isEqualTo("v1");
  }
}
