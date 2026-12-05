package com.sableos.storage.filechange;

import com.sableos.core.filechange.CommitProtectionLevel;
import com.sableos.core.filechange.FileChangeAttribution;
import com.sableos.core.filechange.FileChangeRecord;
import com.sableos.core.filechange.FileChangeStore;
import com.sableos.core.filechange.FileOperationType;
import com.sableos.core.filechange.FileVersion;
import com.sableos.core.filechange.RollbackStatus;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.orm.jpa.JpaSystemException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/** {@link FileChangeStore} 的 JPA 实现（025）。 */
public class JpaFileChangeStore implements FileChangeStore {

  private final FileChangeRecordRepository repository;
  private final Clock clock;
  private final PlatformTransactionManager transactionManager;
  private final TransactionTemplate transactions;

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：repository 与 clock 是注入的 Spring 协作者，本类不暴露它们、也不返回其内部集合。" + "撤销条件：新增暴露这些字段的 getter。")
  public JpaFileChangeStore(
      FileChangeRecordRepository repository,
      Clock clock,
      PlatformTransactionManager transactionManager) {
    this.repository = repository;
    this.clock = clock == null ? Clock.systemUTC() : clock;
    this.transactionManager = transactionManager;
    this.transactions = new TransactionTemplate(transactionManager);
  }

  /**
   * 落一条变更记录。
   *
   * <p>序号冲突用「独立事务重试」处理：同 run 的并发提交落不同条带，{@code nextChangeSeq} 读到的 max 可能已被别人占走， 唯一索引 {@code
   * uk_file_change_records_run_seq} 兜住重复；撞上后必须换新事务重新取号（同事务里 EntityManager 已被 标记为 rollback-only，再
   * flush 只会再撞一次）。
   */
  @Override
  public void insert(FileChangeRecord record) {
    try {
      transactions.executeWithoutResult(status -> repository.saveAndFlush(toEntity(record)));
    } catch (DataIntegrityViolationException | JpaSystemException e) {
      if (!isDuplicate(e)) {
        throw e;
      }
      TransactionTemplate retry = new TransactionTemplate(transactionManager);
      retry.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
      retry.executeWithoutResult(
          status -> {
            FileChangeRecordEntity entity = toEntity(record);
            entity.setChangeSeq(repository.findMaxChangeSeq(record.runId()) + 1);
            entity.insertAsNew();
            repository.saveAndFlush(entity);
          });
    }
  }

  private FileChangeRecordEntity toEntity(FileChangeRecord record) {
    FileChangeRecordEntity entity = new FileChangeRecordEntity();
    entity.setChangeId(record.changeId());
    entity.setRunId(record.runId());
    entity.setSessionId(record.sessionId());
    entity.setWorkspaceId(record.workspaceId());
    entity.setToolCallId(record.toolCallId());
    entity.setToolName(record.toolName());
    entity.setOperationType(record.operationType().name());
    entity.setAttribution(record.attribution().name());
    entity.setChangeSeq(record.changeSeq());
    entity.setRequestedPath(record.requestedPath());
    entity.setResolvedRealPath(record.resolvedRealPath());
    applyVersion(
        record.preVersion(),
        entity::setPreExists,
        entity::setPreVersionHash,
        entity::setPreSizeBytes,
        entity::setPreMtimeEpochMs,
        entity::setPreFileKey);
    applyVersion(
        record.postVersion(),
        entity::setPostExists,
        entity::setPostVersionHash,
        entity::setPostSizeBytes,
        entity::setPostMtimeEpochMs,
        entity::setPostFileKey);
    entity.setDiffSha256(record.diffSha256());
    entity.setDiffPreview(record.diffPreview());
    entity.setApprovalInteractionId(record.approvalInteractionId());
    entity.setSnapshotArtifactId(record.snapshotArtifactId());
    entity.setSnapshotPath(record.snapshotPath());
    entity.setProtectionLevel(record.protectionLevel().name());
    entity.setRollbackStatus(record.rollbackStatus().name());
    entity.setRollbackConflictReason(record.rollbackConflictReason());
    entity.setRollbackActualHash(record.rollbackActualHash());
    entity.setRolledBackBy(record.rolledBackBy());
    entity.setRolledBackAt(record.rolledBackAt());
    entity.setRollbackTraceId(record.rollbackTraceId());
    entity.setTraceId(record.traceId());
    entity.setCreatedAt(record.createdAt() == null ? Instant.now(clock) : record.createdAt());
    entity.setUpdatedAt(record.updatedAt() == null ? Instant.now(clock) : record.updatedAt());
    entity.insertAsNew();
    return entity;
  }

  @Override
  @Transactional(readOnly = true)
  public int nextChangeSeq(String runId) {
    return repository.findMaxChangeSeq(runId) + 1;
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<FileChangeRecord> findById(String changeId) {
    return repository.findById(changeId).map(JpaFileChangeStore::toRecord);
  }

  @Override
  @Transactional(readOnly = true)
  public List<FileChangeRecord> findByRunIdOrderBySeqAsc(String runId) {
    return repository.findByRunIdOrderByChangeSeqAsc(runId).stream()
        .map(JpaFileChangeStore::toRecord)
        .toList();
  }

  @Override
  @Transactional(readOnly = true)
  public List<FileChangeRecord> findByWorkspaceId(String workspaceId) {
    return repository.findByWorkspaceIdOrderByCreatedAtAscChangeIdAsc(workspaceId).stream()
        .map(JpaFileChangeStore::toRecord)
        .toList();
  }

  @Override
  @Transactional(rollbackFor = Exception.class)
  public void updateRollbackOutcome(
      String changeId,
      RollbackStatus status,
      String conflictReason,
      String actualHash,
      String rolledBackBy,
      Instant rolledBackAt,
      String rollbackTraceId) {
    repository.updateRollbackOutcome(
        changeId,
        status.name(),
        conflictReason,
        actualHash,
        rolledBackBy,
        rolledBackAt == null ? Instant.now(clock) : rolledBackAt,
        rollbackTraceId);
  }

  /** 是否唯一约束 / 主键冲突（沿用 024 的判定口径，跨 SQLite 与 PostgreSQL 方言）。 */
  private static boolean isDuplicate(Throwable error) {
    Throwable cursor = error;
    while (cursor != null) {
      String message = cursor.getMessage();
      if (message != null) {
        String lower = message.toLowerCase(Locale.ROOT);
        if (lower.contains("unique constraint")
            || lower.contains("duplicate key")
            || lower.contains("duplicate entry")
            || lower.contains("primary key")
            || lower.contains("constraint failed")) {
          return true;
        }
      }
      cursor = cursor.getCause();
    }
    return false;
  }

  private static void applyVersion(
      FileVersion version,
      java.util.function.Consumer<Boolean> exists,
      java.util.function.Consumer<String> hash,
      java.util.function.Consumer<Long> size,
      java.util.function.Consumer<Long> mtime,
      java.util.function.Consumer<String> fileKey) {
    if (version == null) {
      exists.accept(false);
      hash.accept(null);
      size.accept(null);
      mtime.accept(null);
      fileKey.accept(null);
      return;
    }
    exists.accept(version.exists());
    hash.accept(version.sha256());
    size.accept(version.exists() ? version.sizeBytes() : null);
    mtime.accept(version.lastModifiedAt() == null ? null : version.lastModifiedAt().toEpochMilli());
    fileKey.accept(version.fileKey());
  }

  private static FileChangeRecord toRecord(FileChangeRecordEntity entity) {
    return new FileChangeRecord(
        entity.getChangeId(),
        entity.getRunId(),
        entity.getSessionId(),
        entity.getWorkspaceId(),
        entity.getToolCallId(),
        entity.getToolName(),
        FileOperationType.valueOf(entity.getOperationType()),
        FileChangeAttribution.valueOf(entity.getAttribution()),
        entity.getChangeSeq(),
        entity.getRequestedPath(),
        entity.getResolvedRealPath(),
        new FileVersion(
            entity.getResolvedRealPath(),
            entity.isPreExists(),
            entity.getPreVersionHash(),
            entity.getPreSizeBytes() == null ? -1L : entity.getPreSizeBytes(),
            entity.getPreMtimeEpochMs() == null
                ? null
                : Instant.ofEpochMilli(entity.getPreMtimeEpochMs()),
            entity.getPreFileKey()),
        new FileVersion(
            entity.getResolvedRealPath(),
            entity.isPostExists(),
            entity.getPostVersionHash(),
            entity.getPostSizeBytes() == null ? -1L : entity.getPostSizeBytes(),
            entity.getPostMtimeEpochMs() == null
                ? null
                : Instant.ofEpochMilli(entity.getPostMtimeEpochMs()),
            entity.getPostFileKey()),
        entity.getDiffSha256(),
        entity.getDiffPreview(),
        entity.getApprovalInteractionId(),
        entity.getSnapshotArtifactId(),
        entity.getSnapshotPath(),
        CommitProtectionLevel.valueOf(entity.getProtectionLevel()),
        RollbackStatus.valueOf(entity.getRollbackStatus()),
        entity.getRollbackConflictReason(),
        entity.getRollbackActualHash(),
        entity.getRolledBackBy(),
        entity.getRolledBackAt(),
        entity.getRollbackTraceId(),
        entity.getTraceId(),
        entity.getCreatedAt(),
        entity.getUpdatedAt());
  }
}
