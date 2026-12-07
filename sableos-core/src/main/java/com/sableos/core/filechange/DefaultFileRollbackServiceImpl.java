package com.sableos.core.filechange;

import com.sableos.core.run.RunNotFoundException;
import com.sableos.core.run.RunRecord;
import com.sableos.core.run.RunStore;
import com.sableos.core.security.AccessAuthorizer;
import com.sableos.core.security.Principal;
import com.sableos.core.security.RunAction;
import com.sableos.core.trace.TraceContext;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * {@link FileRollbackService} 的默认实现（025 / FR-004、FR-005）。
 *
 * <p>回退与编辑走同一 {@link ProtectedFileCommitter}：只有当前实盘版本仍等于写后版本才允许恢复， 否则原样保留外部改动并在 {@code
 * rollback_actual_hash} 记录当时实盘哈希。已回退记录重复回退幂等返回 {@code ALREADY_ROLLED_BACK}，零磁盘写入。
 */
public final class DefaultFileRollbackServiceImpl implements FileRollbackService {

  private static final Logger LOG = LoggerFactory.getLogger(DefaultFileRollbackServiceImpl.class);

  private static final String ROLLBACK_TOOL_NAME = "file_change_rollback";
  private static final String DETAIL_RESTORED = "已通过受保护提交恢复至写前快照版本";
  private static final String DETAIL_DELETED = "已通过受保护提交删除本次新建的文件";
  private static final String DETAIL_CONFLICT = "文件已被外部修改，已保留当前内容未覆盖";
  private static final String DETAIL_BLOCKED = "目标路径已不在沙箱或受保护文件系统内，已阻断回退";
  private static final String DETAIL_SNAPSHOT_GONE = "写前快照已不可用，无法回退";
  private static final String DETAIL_SNAPSHOT_MISMATCH = "写前快照内容与记录的写前版本哈希不一致，拒绝恢复";
  private static final String DETAIL_ROLLBACK_ORIGINATED = "该记录本身是回退产生的，不允许再回退";
  private static final String DETAIL_UNCONFIRMED = "该变更归属未确认，不在自动回退覆盖范围内";
  private static final String DETAIL_NOT_APPLICABLE = "该变更未留存可回退快照";
  private static final String DETAIL_ALREADY = "该变更此前已回退，本次零写入";
  private static final String DETAIL_SNAPSHOT_LOCKED = "写前快照正在清理，暂不可回退";
  private static final String INELIGIBLE_EXTERNAL = "FILE_MODIFIED_EXTERNALLY";
  private static final String INELIGIBLE_SNAPSHOT = "SNAPSHOT_MISSING";
  private static final String INELIGIBLE_STATUS = "ROLLBACK_STATUS_NOT_ACTIVE";
  private static final String INELIGIBLE_BLOCKED = "BOUNDARY_OR_FILESYSTEM_BLOCKED";
  private static final String INELIGIBLE_ROLLBACK_ORIGINATED = "ROLLBACK_ORIGINATED";

  private final FileChangeStore changeStore;
  private final ProtectedFileCommitter committer;
  private final FileSnapshotManager snapshotManager;
  private final SnapshotArtifactRegistry snapshotRegistry;
  private final RunStore runStore;
  private final AccessAuthorizer accessAuthorizer;
  private final FileChangeAuditSink auditSink;
  private final UncoveredChangeDetector uncoveredDetector;
  private final Clock clock;

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification = "确认误报：全部参数都是注入的协作者，本类不暴露它们、也不返回其内部集合。" + "撤销条件：新增暴露这些字段的 getter。")
  public DefaultFileRollbackServiceImpl(
      FileChangeStore changeStore,
      ProtectedFileCommitter committer,
      FileSnapshotManager snapshotManager,
      SnapshotArtifactRegistry snapshotRegistry,
      RunStore runStore,
      AccessAuthorizer accessAuthorizer,
      FileChangeAuditSink auditSink,
      UncoveredChangeDetector uncoveredDetector,
      Clock clock) {
    this.changeStore = Objects.requireNonNull(changeStore, "changeStore 不能为空");
    this.committer = Objects.requireNonNull(committer, "committer 不能为空");
    this.snapshotManager = Objects.requireNonNull(snapshotManager, "snapshotManager 不能为空");
    this.snapshotRegistry =
        snapshotRegistry == null ? new NoOpSnapshotArtifactRegistry() : snapshotRegistry;
    this.runStore = Objects.requireNonNull(runStore, "runStore 不能为空");
    this.accessAuthorizer = Objects.requireNonNull(accessAuthorizer, "accessAuthorizer 不能为空");
    this.auditSink = auditSink == null ? new NoOpFileChangePorts.AuditSink() : auditSink;
    this.uncoveredDetector =
        uncoveredDetector == null ? new NoOpFileChangePorts.UncoveredDetector() : uncoveredDetector;
    this.clock = clock == null ? Clock.systemUTC() : clock;
  }

  @Override
  public List<FileChangeRecord> listChanges(String runId, Principal principal) {
    requireRun(runId, principal, RunAction.READ);
    return List.copyOf(changeStore.findByRunIdOrderBySeqAsc(runId));
  }

  @Override
  public FileChangePreview preview(String runId, Principal principal) {
    RunRecord run = requireRun(runId, principal, RunAction.READ);
    List<FileChangeRecord> confirmed =
        changeStore.findByRunIdOrderBySeqAsc(runId).stream()
            .filter(record -> record.attribution() == FileChangeAttribution.CONFIRMED)
            .toList();
    List<FileChangePreviewItem> items = new ArrayList<>(confirmed.size());
    int rollbackable = 0;
    int conflicted = 0;
    for (FileChangeRecord record : confirmed) {
      FileChangePreviewItem item = previewOne(record);
      items.add(item);
      if (item.rollbackEligible()) {
        rollbackable++;
      } else if (!item.currentVersionMatchesPost()) {
        conflicted++;
      }
    }
    List<UncoveredChangeNotice> notices = uncoveredDetector.detect(runId);
    return new FileChangePreview(
        runId, run.sessionId(), items, notices, rollbackable, conflicted, notices.size());
  }

  @Override
  public RollbackReport rollback(String runId, List<String> changeIds, Principal principal) {
    RunRecord run = requireRun(runId, principal, RunAction.CANCEL);
    Principal operator = accessAuthorizer.requireAuthenticated(principal);
    String rollbackTraceId = TraceContext.traceId();
    List<FileChangeRecord> targets = selectTargets(runId, changeIds);
    List<RollbackItemResult> results = new ArrayList<>(targets.size());
    int restored = 0;
    int conflicts = 0;
    int blocked = 0;
    int skipped = 0;
    for (FileChangeRecord record : targets) {
      RollbackItemResult result = rollbackOne(run, record, operator, rollbackTraceId);
      results.add(result);
      RollbackItemOutcome outcome = result.outcome();
      if (outcome == RollbackItemOutcome.ROLLED_BACK) {
        restored++;
      } else if (outcome == RollbackItemOutcome.CONFLICT_PRESERVED) {
        conflicts++;
      } else if (outcome == RollbackItemOutcome.BLOCKED_BY_SANDBOX_OR_FS) {
        blocked++;
      } else {
        skipped++;
      }
    }
    return new RollbackReport(
        runId,
        rollbackTraceId,
        operator.id(),
        Instant.now(clock),
        results,
        uncoveredDetector.detect(runId),
        restored,
        conflicts,
        blocked,
        skipped);
  }

  private FileChangePreviewItem previewOne(FileChangeRecord record) {
    if (record.operationType().isRollback()) {
      return new FileChangePreviewItem(
          record, true, record.postVersion().hashOrAbsent(), false, INELIGIBLE_ROLLBACK_ORIGINATED);
    }
    FileVersion current;
    try {
      current = committer.inspect(Path.of(record.resolvedRealPath()));
    } catch (UnprotectedFilesystemException | TaskWorkspaceBoundaryException e) {
      return new FileChangePreviewItem(
          record, false, FileVersion.ABSENT_HASH, false, INELIGIBLE_BLOCKED);
    }
    boolean matches = current.matches(record.postVersion());
    if (!matches) {
      return new FileChangePreviewItem(
          record, false, current.hashOrAbsent(), false, INELIGIBLE_EXTERNAL);
    }
    if (!record.rollbackStatus().isRetryable()) {
      return new FileChangePreviewItem(
          record, true, current.hashOrAbsent(), false, INELIGIBLE_STATUS);
    }
    if (record.preVersion().exists() && !snapshotManager.exists(record.snapshotPath())) {
      return new FileChangePreviewItem(
          record, true, current.hashOrAbsent(), false, INELIGIBLE_SNAPSHOT);
    }
    return new FileChangePreviewItem(record, true, current.hashOrAbsent(), true, null);
  }

  private List<FileChangeRecord> selectTargets(String runId, List<String> changeIds) {
    List<FileChangeRecord> all = changeStore.findByRunIdOrderBySeqAsc(runId);
    List<FileChangeRecord> targets;
    if (changeIds == null || changeIds.isEmpty()) {
      targets =
          all.stream()
              .filter(record -> record.attribution() == FileChangeAttribution.CONFIRMED)
              // 回退自身产生的记录不进自动目标集，否则第二次回退会把上一次的恢复再撤掉。
              .filter(record -> !record.operationType().isRollback())
              .toList();
    } else {
      Set<String> wanted = new LinkedHashSet<>(changeIds);
      Set<String> known = new LinkedHashSet<>();
      for (FileChangeRecord record : all) {
        known.add(record.changeId());
      }
      for (String id : wanted) {
        if (!known.contains(id)) {
          throw new IllegalArgumentException("changeIds 含有不属于该运行的变更 ID");
        }
      }
      targets = all.stream().filter(record -> wanted.contains(record.changeId())).toList();
    }
    return targets.stream()
        .sorted(Comparator.comparingInt(FileChangeRecord::changeSeq).reversed())
        .toList();
  }

  private RollbackItemResult rollbackOne(
      RunRecord run, FileChangeRecord record, Principal operator, String rollbackTraceId) {
    long startedNanos = System.nanoTime();
    RollbackItemResult result = rollbackCore(run, record, operator, rollbackTraceId);
    auditSink.recordRollback(
        new FileChangeAuditSink.RollbackAuditEntry(
            run.runId(),
            run.sessionId(),
            record.changeId(),
            ROLLBACK_TOOL_NAME,
            rollbackTraceId,
            operator.id(),
            rollbackTraceId,
            result.outcome() == RollbackItemOutcome.ROLLED_BACK,
            result.outcome().name(),
            result.detail(),
            (System.nanoTime() - startedNanos) / 1_000_000L));
    LOG.info(
        "文件变更回退: runId={} changeId={} outcome={}",
        sanitize(run.runId()),
        sanitize(record.changeId()),
        sanitize(result.outcome().name()));
    return result;
  }

  private RollbackItemResult rollbackCore(
      RunRecord run, FileChangeRecord record, Principal operator, String rollbackTraceId) {
    String expected = record.postVersion().hashOrAbsent();
    if (record.attribution() != FileChangeAttribution.CONFIRMED) {
      return item(
          record,
          RollbackItemOutcome.SKIPPED_UNCONFIRMED,
          expected,
          null,
          null,
          DETAIL_UNCONFIRMED);
    }
    if (record.operationType().isRollback()) {
      // 显式 changeIds 也拒绝对「回退记录」再回退，否则会撤销上一次恢复（与 previewOne 的判定保持一致）。
      return item(
          record,
          RollbackItemOutcome.INELIGIBLE_ROLLBACK_ORIGINATED,
          expected,
          null,
          null,
          DETAIL_ROLLBACK_ORIGINATED);
    }
    if (record.rollbackStatus() == RollbackStatus.ROLLED_BACK) {
      return item(
          record,
          RollbackItemOutcome.ALREADY_ROLLED_BACK,
          expected,
          expected,
          null,
          DETAIL_ALREADY);
    }
    if (record.rollbackStatus() == RollbackStatus.NOT_APPLICABLE) {
      return item(
          record, RollbackItemOutcome.NOT_APPLICABLE, expected, null, null, DETAIL_NOT_APPLICABLE);
    }
    if (record.rollbackStatus() == RollbackStatus.SNAPSHOT_EXPIRED) {
      return item(
          record, RollbackItemOutcome.SNAPSHOT_EXPIRED, expected, null, null, DETAIL_SNAPSHOT_GONE);
    }
    return rollbackActive(run, record, operator, rollbackTraceId, expected);
  }

  private RollbackItemResult rollbackActive(
      RunRecord run,
      FileChangeRecord record,
      Principal operator,
      String rollbackTraceId,
      String expected) {
    String artifactId = record.snapshotArtifactId();
    if (!record.preVersion().exists() || artifactId == null || artifactId.isBlank()) {
      // 删除型回退不读快照；未登记的快照不进入 034 清理范围，沿用 025 原有语义。
      return restoreFromSnapshot(run, record, operator, rollbackTraceId, expected);
    }
    SnapshotArtifactRegistry.SnapshotReference reference =
        new SnapshotArtifactRegistry.SnapshotReference("ROLLBACK", rollbackTraceId, operator.id());
    SnapshotArtifactRegistry.SnapshotAcquisition acquisition;
    try {
      acquisition = snapshotRegistry.acquire(artifactId, reference);
    } catch (RuntimeException unavailable) {
      // 无法核实即视为不可用：宁可拒绝回退，也不在清理进行中读到半删的快照。
      acquisition =
          new SnapshotArtifactRegistry.SnapshotAcquisition(
              false, com.sableos.core.artifact.ArtifactReasonCodes.STORAGE_UNVERIFIED);
    }
    if (!acquisition.available()) {
      markOutcome(
          record,
          RollbackStatus.SNAPSHOT_EXPIRED,
          DETAIL_SNAPSHOT_LOCKED + "(" + acquisition.reasonCode() + ")",
          null,
          operator,
          rollbackTraceId);
      return item(
          record,
          RollbackItemOutcome.SNAPSHOT_EXPIRED,
          expected,
          null,
          null,
          DETAIL_SNAPSHOT_LOCKED);
    }
    try {
      return restoreFromSnapshot(run, record, operator, rollbackTraceId, expected);
    } finally {
      // 释放失败只记日志：回退已经发生，不能让收尾异常丢掉结果或中断整批（含审计）。
      try {
        snapshotRegistry.release(artifactId, reference);
      } catch (RuntimeException releaseFailure) {
        LOG.warn(
            "释放写前快照保护引用失败: artifactId={} type={}",
            safe(artifactId),
            releaseFailure.getClass().getSimpleName());
      }
    }
  }

  private RollbackItemResult restoreFromSnapshot(
      RunRecord run,
      FileChangeRecord record,
      Principal operator,
      String rollbackTraceId,
      String expected) {
    boolean deleteTarget = !record.preVersion().exists();
    Optional<byte[]> snapshot =
        deleteTarget ? Optional.of(new byte[0]) : snapshotManager.read(record.snapshotPath());
    if (snapshot.isEmpty()) {
      markOutcome(
          record,
          RollbackStatus.SNAPSHOT_EXPIRED,
          DETAIL_SNAPSHOT_GONE,
          null,
          operator,
          rollbackTraceId);
      return item(
          record, RollbackItemOutcome.SNAPSHOT_EXPIRED, expected, null, null, DETAIL_SNAPSHOT_GONE);
    }
    if (!deleteTarget && !snapshotMatchesPreVersion(record, snapshot.get())) {
      // 快照内容必须就是写前版本：外部进程在「读版本」与「落快照」之间改过文件时，恢复错版本比不恢复更糟。
      markOutcome(
          record,
          RollbackStatus.SNAPSHOT_EXPIRED,
          DETAIL_SNAPSHOT_MISMATCH,
          null,
          operator,
          rollbackTraceId);
      return item(
          record,
          RollbackItemOutcome.SNAPSHOT_MISMATCH,
          expected,
          null,
          null,
          DETAIL_SNAPSHOT_MISMATCH);
    }
    String actual = currentHash(record);
    if (actual == null) {
      markOutcome(
          record, RollbackStatus.ROLLBACK_BLOCKED, DETAIL_BLOCKED, null, operator, rollbackTraceId);
      return item(
          record,
          RollbackItemOutcome.BLOCKED_BY_SANDBOX_OR_FS,
          expected,
          null,
          null,
          DETAIL_BLOCKED);
    }
    if (!actual.equals(expected)) {
      markOutcome(
          record,
          RollbackStatus.ROLLBACK_CONFLICT,
          DETAIL_CONFLICT,
          actual,
          operator,
          rollbackTraceId);
      return item(
          record, RollbackItemOutcome.CONFLICT_PRESERVED, expected, actual, null, DETAIL_CONFLICT);
    }
    return restore(
        run, record, operator, rollbackTraceId, expected, actual, snapshot.get(), deleteTarget);
  }

  /** CRLF 净化（保持 replaceAll 字面形态，findsecbugs 只认这种写法）。 */
  private static String safe(String value) {
    return (value == null) ? null : value.replaceAll("[\r\n]", "_");
  }

  private static boolean snapshotMatchesPreVersion(FileChangeRecord record, byte[] snapshotBytes) {
    return UnifiedDiffGenerator.sha256Hex(snapshotBytes).equals(record.preVersion().sha256());
  }

  private String currentHash(FileChangeRecord record) {
    try {
      return committer.inspect(Path.of(record.resolvedRealPath())).hashOrAbsent();
    } catch (UnprotectedFilesystemException | TaskWorkspaceBoundaryException e) {
      return null;
    }
  }

  private RollbackItemResult restore(
      RunRecord run,
      FileChangeRecord record,
      Principal operator,
      String rollbackTraceId,
      String expected,
      String actual,
      byte[] snapshotBytes,
      boolean deleteTarget) {
    try {
      FileCommitResult committed =
          committer.commit(
              new FileCommitRequest(
                  run.runId(),
                  run.sessionId(),
                  record.workspaceId(),
                  rollbackTraceId,
                  ROLLBACK_TOOL_NAME,
                  deleteTarget
                      ? FileOperationType.ROLLBACK_DELETE
                      : FileOperationType.ROLLBACK_RESTORE,
                  Path.of(record.resolvedRealPath()),
                  VersionCheckMode.REQUIRE_VERSION_MATCH,
                  record.postVersion(),
                  null,
                  deleteTarget,
                  deleteTarget
                      ? null
                      : content ->
                          new ContentTransformResult(
                              new String(snapshotBytes, StandardCharsets.UTF_8), DETAIL_RESTORED)));
      markOutcome(record, RollbackStatus.ROLLED_BACK, null, actual, operator, rollbackTraceId);
      return item(
          record,
          RollbackItemOutcome.ROLLED_BACK,
          expected,
          actual,
          committed.postVersion().hashOrAbsent(),
          deleteTarget ? DETAIL_DELETED : DETAIL_RESTORED);
    } catch (FileVersionConflictException e) {
      markOutcome(
          record,
          RollbackStatus.ROLLBACK_CONFLICT,
          DETAIL_CONFLICT,
          e.actualHash(),
          operator,
          rollbackTraceId);
      return item(
          record,
          RollbackItemOutcome.CONFLICT_PRESERVED,
          expected,
          e.actualHash(),
          null,
          DETAIL_CONFLICT);
    } catch (UnprotectedFilesystemException | TaskWorkspaceBoundaryException e) {
      markOutcome(
          record,
          RollbackStatus.ROLLBACK_BLOCKED,
          DETAIL_BLOCKED,
          actual,
          operator,
          rollbackTraceId);
      return item(
          record,
          RollbackItemOutcome.BLOCKED_BY_SANDBOX_OR_FS,
          expected,
          actual,
          null,
          DETAIL_BLOCKED);
    }
  }

  private void markOutcome(
      FileChangeRecord record,
      RollbackStatus status,
      String conflictReason,
      String actualHash,
      Principal operator,
      String rollbackTraceId) {
    changeStore.updateRollbackOutcome(
        record.changeId(),
        status,
        conflictReason,
        actualHash,
        operator.id(),
        Instant.now(clock),
        rollbackTraceId);
  }

  private static RollbackItemResult item(
      FileChangeRecord record,
      RollbackItemOutcome outcome,
      String expected,
      String actual,
      String restored,
      String detail) {
    return new RollbackItemResult(
        record.changeId(), record.resolvedRealPath(), outcome, expected, actual, restored, detail);
  }

  private RunRecord requireRun(String runId, Principal principal, RunAction action) {
    RunRecord run = runStore.findById(runId).orElseThrow(() -> new RunNotFoundException(runId));
    accessAuthorizer.requireRunAccess(principal, run, action);
    return run;
  }

  private static String sanitize(String value) {
    return value == null ? null : value.replaceAll("[\r\n]", "_");
  }
}
