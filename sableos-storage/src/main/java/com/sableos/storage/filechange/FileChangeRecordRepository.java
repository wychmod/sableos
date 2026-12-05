package com.sableos.storage.filechange;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** file_change_records 仓储（025）。 */
public interface FileChangeRecordRepository extends JpaRepository<FileChangeRecordEntity, String> {

  List<FileChangeRecordEntity> findByRunIdOrderByChangeSeqAsc(String runId);

  List<FileChangeRecordEntity> findByWorkspaceIdOrderByCreatedAtAscChangeIdAsc(String workspaceId);

  @Query(
      "select coalesce(max(r.changeSeq), 0) from FileChangeRecordEntity r where r.runId = :runId")
  int findMaxChangeSeq(@Param("runId") String runId);

  /**
   * 回退结果回写。
   *
   * <p>带状态前置条件：只有仍处在「可回退」状态的记录才允许改判，避免并发回退把 {@code ROLLED_BACK} 覆盖成 {@code
   * ROLLBACK_CONFLICT}（两个请求各自读到 ACTIVE 时后写者会静默改写前者的结论）。
   */
  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Query(
      "update FileChangeRecordEntity r set r.rollbackStatus = :status,"
          + " r.rollbackConflictReason = :conflictReason, r.rollbackActualHash = :actualHash,"
          + " r.rolledBackBy = :rolledBackBy, r.rolledBackAt = :rolledBackAt,"
          + " r.rollbackTraceId = :rollbackTraceId, r.updatedAt = :rolledBackAt"
          + " where r.changeId = :changeId and r.rollbackStatus in ('ACTIVE','NOT_APPLICABLE')")
  int updateRollbackOutcome(
      @Param("changeId") String changeId,
      @Param("status") String status,
      @Param("conflictReason") String conflictReason,
      @Param("actualHash") String actualHash,
      @Param("rolledBackBy") String rolledBackBy,
      @Param("rolledBackAt") java.time.Instant rolledBackAt,
      @Param("rollbackTraceId") String rollbackTraceId);
}
