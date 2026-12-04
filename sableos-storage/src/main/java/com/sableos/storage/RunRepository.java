package com.sableos.storage;

import java.time.Instant;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

/** runs 表仓储。终态更新带状态条件，避免后写覆盖先确定的终态。 */
public interface RunRepository extends JpaRepository<RunEntity, String> {

  List<RunEntity> findByStatusIn(List<String> statuses);

  List<RunEntity> findByStatus(String status);

  List<RunEntity> findBySessionIdAndStatus(String sessionId, String status);

  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Transactional(rollbackFor = Exception.class)
  @Query(
      """
      update RunEntity r
      set r.status = 'WAITING_INPUT',
          r.waitingRequestId = :requestId,
          r.suspendedStateJson = :suspendedStateJson,
          r.lastSeq = :seq,
          r.updatedAt = :now
      where r.runId = :runId and r.status = 'RUNNING'
      """)
  int markWaiting(String runId, String requestId, String suspendedStateJson, long seq, Instant now);

  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Transactional(rollbackFor = Exception.class)
  @Query(
      """
      update RunEntity r
      set r.status = 'RUNNING',
          r.waitingRequestId = null,
          r.suspendedStateJson = null,
          r.deadlineAt = :deadlineAt,
          r.updatedAt = :now
      where r.runId = :runId
        and r.status = 'WAITING_INPUT'
        and r.waitingRequestId = :requestId
      """)
  int resumeFromWaiting(String runId, String requestId, Instant deadlineAt, Instant now);

  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Transactional(rollbackFor = Exception.class)
  @Query(
      """
      update RunEntity r
      set r.status = 'RUNNING', r.startedAt = :startedAt, r.updatedAt = :startedAt
      where r.runId = :runId and r.status = 'ACCEPTED'
      """)
  int markRunning(String runId, Instant startedAt);

  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Transactional(rollbackFor = Exception.class)
  @Query(
      """
      update RunEntity r
      set r.status = :status,
          r.terminalReason = :reason,
          r.errorMessage = :error,
          r.partialOutputIncomplete = :partial,
          r.lastSeq = :seq,
          r.finishedAt = :finishedAt,
          r.updatedAt = :finishedAt
      where r.runId = :runId
        and (r.status = 'ACCEPTED' or r.status = 'RUNNING' or r.status = 'WAITING_INPUT')
      """)
  int transitionToTerminal(
      String runId,
      String status,
      String reason,
      String error,
      boolean partial,
      long seq,
      Instant finishedAt);

  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Transactional(rollbackFor = Exception.class)
  @Query(
      """
      update RunEntity r
      set r.lastSeq = :seq, r.updatedAt = :now, r.partialOutputIncomplete = :partial
      where r.runId = :runId
        and (r.status = 'ACCEPTED' or r.status = 'RUNNING' or r.status = 'WAITING_INPUT')
      """)
  int noteProgress(String runId, long seq, Instant now, boolean partial);
}
