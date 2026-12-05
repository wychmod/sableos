package com.sableos.storage.memory;

import com.sableos.core.memory.CandidateStatus;
import com.sableos.core.memory.CandidateWriteStage;
import com.sableos.core.memory.MemoryCandidate;
import com.sableos.core.memory.MemoryCandidateStore;
import com.sableos.core.memory.MemoryCategory;
import com.sableos.core.memory.MemoryFactScope;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.transaction.annotation.Transactional;

/**
 * {@link MemoryCandidateStore} 的 JPA 实现（027）。
 *
 * <p>所有状态迁移都落到条件 {@code UPDATE}，返回值取影响行数 {@code > 0}；内存锁不参与持久化并发控制， 因此不存在「在 {@code synchronized} 里做
 * JDBC」导致虚拟线程被钉住的问题。
 */
public class JpaMemoryCandidateStore implements MemoryCandidateStore {

  private static final int DEFAULT_LIST_LIMIT = 50;

  private final MemoryCandidateRepository repository;

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：repository 是注入的 Spring Data 协作者，本类不暴露它也不返回其内部集合。"
              + "撤销条件：新增暴露该字段的 getter 或 public 字段。")
  public JpaMemoryCandidateStore(MemoryCandidateRepository repository) {
    this.repository = Objects.requireNonNull(repository, "repository 不能为空");
  }

  @Override
  @Transactional(rollbackFor = Exception.class)
  public MemoryCandidate insert(MemoryCandidate candidate) {
    Objects.requireNonNull(candidate, "candidate 不能为空");
    MemoryCandidateEntity entity = new MemoryCandidateEntity();
    entity.setId(candidate.id());
    entity.setProfileName(candidate.profileName());
    entity.setSourceRunId(candidate.sourceRunId());
    entity.setSourceSessionId(candidate.sourceSessionId());
    entity.setSourceOwnerPrincipalId(candidate.sourceOwnerPrincipalId());
    entity.setSourceVisibility(candidate.sourceVisibility());
    entity.setExtractionLlmCallId(candidate.extractionLlmCallId());
    entity.setExtractionTraceId(candidate.extractionTraceId());
    entity.setFactSummary(candidate.factSummary());
    entity.setApprovedContent(candidate.approvedContent());
    entity.setCategory(name(candidate.category(), MemoryCategory.FACT));
    entity.setSuggestedScope(name(candidate.suggestedScope(), MemoryFactScope.ARCHIVAL));
    entity.setTargetScope(candidate.targetScope() == null ? null : candidate.targetScope().name());
    entity.setFactFingerprint(candidate.factFingerprint());
    entity.setCorrelationId(candidate.correlationId());
    entity.setStatus(candidate.status().name());
    entity.setWriteStage(candidate.writeStage().name());
    entity.setWrittenEntryId(candidate.writtenEntryId());
    entity.setSensitiveFlagged(candidate.sensitiveFlagged());
    entity.setStatusReason(candidate.statusReason());
    entity.setAttemptCount(candidate.attemptCount());
    entity.setSuggestedExpiresAt(candidate.suggestedExpiresAt());
    entity.setExpiresAt(candidate.expiresAt());
    entity.setReviewedBy(candidate.reviewedBy());
    entity.setReviewedAt(candidate.reviewedAt());
    entity.setCreatedAt(candidate.createdAt());
    entity.setUpdatedAt(candidate.updatedAt());
    return toRecord(repository.save(entity));
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<MemoryCandidate> findById(String candidateId) {
    return repository.findById(candidateId).map(JpaMemoryCandidateStore::toRecord);
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<MemoryCandidate> findByProfileAndId(String profileName, String candidateId) {
    return repository
        .findByProfileNameAndId(profileName, candidateId)
        .map(JpaMemoryCandidateStore::toRecord);
  }

  @Override
  @Transactional(readOnly = true)
  public List<MemoryCandidate> listByProfile(
      String profileName, CandidateStatus statusFilter, int limit) {
    String status = statusFilter == null ? null : statusFilter.name();
    List<MemoryCandidateEntity> rows =
        repository.findByProfileAndOptionalStatus(profileName, status);
    int cap = limit <= 0 ? DEFAULT_LIST_LIMIT : limit;
    List<MemoryCandidate> result = new ArrayList<>(Math.min(rows.size(), cap));
    for (MemoryCandidateEntity row : rows) {
      if (result.size() >= cap) {
        break;
      }
      result.add(toRecord(row));
    }
    return List.copyOf(result);
  }

  @Override
  @Transactional(readOnly = true)
  public List<MemoryCandidate> listBySourceRunId(String sourceRunId) {
    return repository.findBySourceRunIdOrderByCreatedAtDesc(sourceRunId).stream()
        .map(JpaMemoryCandidateStore::toRecord)
        .toList();
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<MemoryCandidate> findApprovedByFingerprint(
      String profileName, String factFingerprint) {
    return repository
        .findFirstByProfileNameAndFactFingerprintAndStatus(
            profileName, factFingerprint, CandidateStatus.APPROVED.name())
        .map(JpaMemoryCandidateStore::toRecord);
  }

  @Override
  @Transactional(rollbackFor = Exception.class)
  public int expirePendingBefore(Instant now) {
    return repository.expirePendingBefore(now);
  }

  @Override
  @Transactional(rollbackFor = Exception.class)
  public boolean claimForWrite(
      String candidateId,
      MemoryFactScope targetScope,
      String approvedContent,
      MemoryCategory category,
      Instant expiresAt,
      String factFingerprint,
      String correlationId,
      String reviewedBy,
      Instant reviewedAt) {
    return repository.claimForWrite(
            candidateId,
            targetScope.name(),
            approvedContent,
            name(category, MemoryCategory.FACT),
            expiresAt,
            factFingerprint,
            correlationId,
            reviewedBy,
            reviewedAt)
        > 0;
  }

  @Override
  @Transactional(rollbackFor = Exception.class)
  public boolean reclaimFromReconciliation(String candidateId, String operatorId, Instant now) {
    return repository.reclaimFromReconciliation(candidateId, operatorId, now) > 0;
  }

  @Override
  @Transactional(rollbackFor = Exception.class)
  public boolean markSubmitting(String candidateId, Instant now) {
    return repository.markSubmitting(candidateId, now) > 0;
  }

  @Override
  @Transactional(rollbackFor = Exception.class)
  public boolean rollbackToRetryablePending(String candidateId, String reason, Instant now) {
    return repository.rollbackToRetryablePending(candidateId, reason, now) > 0;
  }

  @Override
  @Transactional(rollbackFor = Exception.class)
  public boolean markApproved(
      String candidateId,
      CandidateWriteStage stage,
      String writtenEntryId,
      String statusReason,
      Instant now) {
    return repository.markApproved(candidateId, stage.name(), writtenEntryId, statusReason, now)
        > 0;
  }

  @Override
  @Transactional(rollbackFor = Exception.class)
  public boolean markDeduplicatedApproved(
      String candidateId,
      MemoryFactScope targetScope,
      String approvedContent,
      MemoryCategory category,
      Instant expiresAt,
      String factFingerprint,
      String correlationId,
      String existingEntryId,
      String reviewedBy,
      Instant reviewedAt) {
    return repository.markDeduplicatedApproved(
            candidateId,
            targetScope.name(),
            approvedContent,
            name(category, MemoryCategory.FACT),
            expiresAt,
            factFingerprint,
            correlationId,
            existingEntryId,
            reviewedBy,
            reviewedAt)
        > 0;
  }

  @Override
  @Transactional(rollbackFor = Exception.class)
  public boolean markPendingReconciliation(String candidateId, String reason, Instant now) {
    return repository.markPendingReconciliation(candidateId, reason, now) > 0;
  }

  @Override
  @Transactional(rollbackFor = Exception.class)
  public boolean recordReconciliationIndeterminate(String candidateId, String reason, Instant now) {
    return repository.recordReconciliationIndeterminate(candidateId, reason, now) > 0;
  }

  @Override
  @Transactional(rollbackFor = Exception.class)
  public boolean markRejected(
      String candidateId, String reviewedBy, String reason, Instant reviewedAt) {
    return repository.markRejected(candidateId, reviewedBy, reason, reviewedAt) > 0;
  }

  @Override
  @Transactional(readOnly = true)
  public List<MemoryCandidate> findUnfinishedWrites() {
    return repository.findUnfinishedWrites().stream()
        .map(JpaMemoryCandidateStore::toRecord)
        .toList();
  }

  private static String name(MemoryCategory category, MemoryCategory fallback) {
    return (category == null ? fallback : category).name();
  }

  private static String name(MemoryFactScope scope, MemoryFactScope fallback) {
    return (scope == null ? fallback : scope).name();
  }

  private static MemoryCandidate toRecord(MemoryCandidateEntity entity) {
    return new MemoryCandidate(
        entity.getId(),
        entity.getProfileName(),
        entity.getSourceRunId(),
        entity.getSourceSessionId(),
        entity.getSourceOwnerPrincipalId(),
        entity.getSourceVisibility(),
        entity.getExtractionLlmCallId(),
        entity.getExtractionTraceId(),
        entity.getFactSummary(),
        entity.getApprovedContent(),
        parseCategory(entity.getCategory()),
        parseScope(entity.getSuggestedScope()),
        parseScope(entity.getTargetScope()),
        entity.getFactFingerprint(),
        entity.getCorrelationId(),
        CandidateStatus.valueOf(entity.getStatus()),
        CandidateWriteStage.valueOf(entity.getWriteStage()),
        entity.getWrittenEntryId(),
        entity.isSensitiveFlagged(),
        entity.getStatusReason(),
        entity.getAttemptCount(),
        entity.getSuggestedExpiresAt(),
        entity.getExpiresAt(),
        entity.getReviewedBy(),
        entity.getReviewedAt(),
        entity.getCreatedAt(),
        entity.getUpdatedAt());
  }

  private static MemoryCategory parseCategory(String value) {
    return (value == null || value.isBlank()) ? null : MemoryCategory.valueOf(value);
  }

  private static MemoryFactScope parseScope(String value) {
    return (value == null || value.isBlank()) ? null : MemoryFactScope.valueOf(value);
  }
}
