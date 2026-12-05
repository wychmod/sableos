package com.sableos.storage.memory;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * {@code memory_candidates} 表的 Spring Data JPA 仓库（027）。
 *
 * <p>所有状态迁移都是条件 {@code UPDATE}：{@code WHERE id = :id AND status = :expected}，
 * 影响行数即「本次迁移是否真正生效」，是并发安全的最终屏障。
 */
public interface MemoryCandidateRepository extends JpaRepository<MemoryCandidateEntity, String> {

  Optional<MemoryCandidateEntity> findByProfileNameAndId(String profileName, String id);

  List<MemoryCandidateEntity> findBySourceRunIdOrderByCreatedAtDesc(String sourceRunId);

  Optional<MemoryCandidateEntity> findFirstByProfileNameAndFactFingerprintAndStatus(
      String profileName, String factFingerprint, String status);

  @Query(
      "SELECT c FROM MemoryCandidateEntity c WHERE c.profileName = :profileName "
          + "AND (:status IS NULL OR c.status = :status) ORDER BY c.createdAt DESC")
  List<MemoryCandidateEntity> findByProfileAndOptionalStatus(
      @Param("profileName") String profileName, @Param("status") String status);

  @Query(
      "SELECT c FROM MemoryCandidateEntity c WHERE c.status IN ('WRITING', 'PENDING_RECONCILIATION')")
  List<MemoryCandidateEntity> findUnfinishedWrites();

  @Modifying
  @Query(
      "UPDATE MemoryCandidateEntity c SET c.status = 'EXPIRED', c.updatedAt = :now "
          + "WHERE c.status = 'PENDING' AND c.expiresAt IS NOT NULL AND c.expiresAt <= :now")
  int expirePendingBefore(@Param("now") Instant now);

  @Modifying
  @Query(
      "UPDATE MemoryCandidateEntity c SET c.status = 'WRITING', c.writeStage = 'PRE_SUBMIT', "
          + "c.targetScope = :targetScope, c.approvedContent = :approvedContent, c.category = :category, "
          + "c.expiresAt = :expiresAt, c.factFingerprint = :factFingerprint, c.correlationId = :correlationId, "
          + "c.reviewedBy = :reviewedBy, c.reviewedAt = :reviewedAt, c.attemptCount = c.attemptCount + 1, "
          + "c.updatedAt = :reviewedAt WHERE c.id = :id AND c.status = 'PENDING'")
  int claimForWrite(
      @Param("id") String id,
      @Param("targetScope") String targetScope,
      @Param("approvedContent") String approvedContent,
      @Param("category") String category,
      @Param("expiresAt") Instant expiresAt,
      @Param("factFingerprint") String factFingerprint,
      @Param("correlationId") String correlationId,
      @Param("reviewedBy") String reviewedBy,
      @Param("reviewedAt") Instant reviewedAt);

  @Modifying
  @Query(
      "UPDATE MemoryCandidateEntity c SET c.status = 'WRITING', c.writeStage = 'PRE_SUBMIT', "
          + "c.reviewedBy = :operatorId, c.attemptCount = c.attemptCount + 1, c.updatedAt = :now "
          + "WHERE c.id = :id AND c.status = 'PENDING_RECONCILIATION'")
  int reclaimFromReconciliation(
      @Param("id") String id, @Param("operatorId") String operatorId, @Param("now") Instant now);

  @Modifying
  @Query(
      "UPDATE MemoryCandidateEntity c SET c.writeStage = 'SUBMITTING', c.updatedAt = :now "
          + "WHERE c.id = :id AND c.status = 'WRITING' AND c.writeStage = 'PRE_SUBMIT'")
  int markSubmitting(@Param("id") String id, @Param("now") Instant now);

  @Modifying
  @Query(
      "UPDATE MemoryCandidateEntity c SET c.status = 'PENDING', c.writeStage = 'FAILED_RETRYABLE', "
          + "c.statusReason = :reason, c.updatedAt = :now WHERE c.id = :id AND c.status = 'WRITING'")
  int rollbackToRetryablePending(
      @Param("id") String id, @Param("reason") String reason, @Param("now") Instant now);

  @Modifying
  @Query(
      "UPDATE MemoryCandidateEntity c SET c.status = 'APPROVED', c.writeStage = :stage, "
          + "c.writtenEntryId = :writtenEntryId, c.statusReason = :statusReason, c.updatedAt = :now "
          + "WHERE c.id = :id AND c.status IN ('WRITING', 'PENDING_RECONCILIATION')")
  int markApproved(
      @Param("id") String id,
      @Param("stage") String stage,
      @Param("writtenEntryId") String writtenEntryId,
      @Param("statusReason") String statusReason,
      @Param("now") Instant now);

  @Modifying
  @Query(
      "UPDATE MemoryCandidateEntity c SET c.status = 'APPROVED', c.writeStage = 'DEDUPLICATED', "
          + "c.targetScope = :targetScope, c.approvedContent = :approvedContent, c.category = :category, "
          + "c.expiresAt = :expiresAt, c.factFingerprint = :factFingerprint, c.correlationId = :correlationId, "
          + "c.writtenEntryId = :existingEntryId, c.statusReason = 'DUPLICATE_FACT_REUSED', "
          + "c.reviewedBy = :reviewedBy, c.reviewedAt = :reviewedAt, c.updatedAt = :reviewedAt "
          + "WHERE c.id = :id AND c.status = 'PENDING'")
  int markDeduplicatedApproved(
      @Param("id") String id,
      @Param("targetScope") String targetScope,
      @Param("approvedContent") String approvedContent,
      @Param("category") String category,
      @Param("expiresAt") Instant expiresAt,
      @Param("factFingerprint") String factFingerprint,
      @Param("correlationId") String correlationId,
      @Param("existingEntryId") String existingEntryId,
      @Param("reviewedBy") String reviewedBy,
      @Param("reviewedAt") Instant reviewedAt);

  @Modifying
  @Query(
      "UPDATE MemoryCandidateEntity c SET c.status = 'PENDING_RECONCILIATION', c.writeStage = 'AMBIGUOUS', "
          + "c.statusReason = :reason, c.updatedAt = :now "
          + "WHERE c.id = :id AND c.status IN ('WRITING', 'PENDING_RECONCILIATION')")
  int markPendingReconciliation(
      @Param("id") String id, @Param("reason") String reason, @Param("now") Instant now);

  @Modifying
  @Query(
      "UPDATE MemoryCandidateEntity c SET c.statusReason = :reason, c.updatedAt = :now "
          + "WHERE c.id = :id AND c.status = 'PENDING_RECONCILIATION'")
  int recordReconciliationIndeterminate(
      @Param("id") String id, @Param("reason") String reason, @Param("now") Instant now);

  @Modifying
  @Query(
      "UPDATE MemoryCandidateEntity c SET c.status = 'REJECTED', c.reviewedBy = :reviewedBy, "
          + "c.reviewedAt = :reviewedAt, c.statusReason = :reason, c.updatedAt = :reviewedAt "
          + "WHERE c.id = :id AND c.status = 'PENDING'")
  int markRejected(
      @Param("id") String id,
      @Param("reviewedBy") String reviewedBy,
      @Param("reason") String reason,
      @Param("reviewedAt") Instant reviewedAt);
}
