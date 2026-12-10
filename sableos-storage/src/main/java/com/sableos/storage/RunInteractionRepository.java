package com.sableos.storage;

import java.time.Instant;
import java.util.List;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

/** run_interactions 表仓储。所有状态迁移均为带 version 条件的 CAS。 */
public interface RunInteractionRepository extends JpaRepository<RunInteractionEntity, String> {

  List<RunInteractionEntity> findByRunIdOrderByCreatedAtAsc(String runId);

  List<RunInteractionEntity> findByRunIdAndStatusOrderByCreatedAtAsc(String runId, String status);

  List<RunInteractionEntity> findByStatusAndExpiresAtLessThanEqualOrderByExpiresAtAsc(
      String status, Instant now, Pageable pageable);

  List<RunInteractionEntity> findByExecutionPhaseAndExecutionOutcome(
      String executionPhase, String executionOutcome);

  /** APPROVED 且停在 PRE_EXEC 的请求：已批准、尚未派发（取消联动与过期对账用）。 */
  List<RunInteractionEntity> findByRunIdAndStatusAndExecutionPhaseOrderByCreatedAtAsc(
      String runId, String status, String executionPhase);

  /** 已过期、却仍停在 PRE_EXEC 的批准请求；单次扫描有上限，避免启动期一把捞全表。 */
  List<RunInteractionEntity>
      findByStatusAndExecutionPhaseAndExpiresAtLessThanEqualOrderByExpiresAtAsc(
          String status, String executionPhase, Instant now, Pageable pageable);

  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Transactional(rollbackFor = Exception.class)
  @Query(
      """
      update RunInteractionEntity r
      set r.status = :status,
          r.decidedByPrincipalId = :principalId,
          r.decisionPayloadJson = :payloadJson,
          r.decisionNote = :note,
          r.decidedAt = :now,
          r.executionPhase = :executionPhase,
          r.invalidationReason = :invalidationReason,
          r.version = r.version + 1,
          r.updatedAt = :now
      where r.requestId = :requestId
        and r.status = 'PENDING'
        and r.version = :expectedVersion
      """)
  int casTransitionFromPending(
      String requestId,
      long expectedVersion,
      String status,
      String principalId,
      String payloadJson,
      String note,
      String executionPhase,
      String invalidationReason,
      Instant now);

  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Transactional(rollbackFor = Exception.class)
  @Query(
      """
      update RunInteractionEntity r
      set r.executionPhase = 'DISPATCHING',
          r.executionOutcome = 'UNKNOWN',
          r.version = r.version + 1,
          r.updatedAt = :now
      where r.requestId = :requestId
        and r.status = 'APPROVED'
        and r.executionPhase = 'PRE_EXEC'
        and r.version = :expectedVersion
      """)
  int casMarkDispatching(String requestId, long expectedVersion, Instant now);

  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Transactional(rollbackFor = Exception.class)
  @Query(
      """
      update RunInteractionEntity r
      set r.executionPhase = :finalPhase,
          r.executionOutcome = 'CONFIRMED',
          r.executionToolInvocationId = :toolInvocationId,
          r.version = r.version + 1,
          r.updatedAt = :now
      where r.requestId = :requestId and r.executionPhase = 'DISPATCHING'
      """)
  int markExecutionConfirmed(
      String requestId, Long toolInvocationId, String finalPhase, Instant now);

  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Transactional(rollbackFor = Exception.class)
  @Query(
      """
      update RunInteractionEntity r
      set r.executionPhase = :finalPhase,
          r.executionOutcome = :finalOutcome,
          r.invalidationReason = :reason,
          r.version = r.version + 1,
          r.updatedAt = :now
      where r.requestId = :requestId
        and r.executionPhase <> 'COMPLETED'
        and r.executionPhase <> 'RECONCILED'
        and r.executionPhase <> 'RECONCILED_UNKNOWN'
      """)
  int markExecutionClosed(
      String requestId, String finalPhase, String finalOutcome, String reason, Instant now);
}
