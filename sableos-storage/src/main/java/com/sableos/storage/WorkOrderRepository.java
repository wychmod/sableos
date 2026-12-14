package com.sableos.storage;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** work_orders 仓储（023）：状态迁移一律走条件 CAS UPDATE，返回受影响行数。 */
public interface WorkOrderRepository extends JpaRepository<WorkOrderEntity, String> {

  List<WorkOrderEntity> findByParentRunIdOrderByCreatedAtAsc(String parentRunId);

  /** 054：按父会话列出全部工单（含续派链），用于子会话查询索引回查。 */
  List<WorkOrderEntity> findByParentSessionIdOrderByCreatedAtDesc(String parentSessionId);

  /** 054：按子会话列出全部工单（首次 + 各次续派），按创建时间正序。 */
  List<WorkOrderEntity> findByChildSessionIdOrderByCreatedAtAsc(String childSessionId);

  Optional<WorkOrderEntity> findByChildRunId(String childRunId);

  Optional<WorkOrderEntity> findByParentRunIdAndIdempotencyKey(
      String parentRunId, String idempotencyKey);

  int countByParentRunId(String parentRunId);

  int countByParentRunIdAndStatusIn(String parentRunId, List<String> statuses);

  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Query(
      "UPDATE WorkOrderEntity w SET w.status = 'RUNNING', w.startedAt = :startedAt, w.updatedAt = :updatedAt"
          + " WHERE w.workOrderId = :workOrderId AND w.status = 'CREATED'")
  int markRunning(
      @Param("workOrderId") String workOrderId,
      @Param("startedAt") Instant startedAt,
      @Param("updatedAt") Instant updatedAt);

  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Query(
      "UPDATE WorkOrderEntity w SET w.status = 'WAITING_INPUT', w.activeDurationMs = :activeDurationMs,"
          + " w.updatedAt = :updatedAt WHERE w.workOrderId = :workOrderId AND w.status = 'RUNNING'")
  int markWaitingInput(
      @Param("workOrderId") String workOrderId,
      @Param("activeDurationMs") long activeDurationMs,
      @Param("updatedAt") Instant updatedAt);

  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Query(
      "UPDATE WorkOrderEntity w SET w.status = 'RUNNING', w.updatedAt = :updatedAt"
          + " WHERE w.workOrderId = :workOrderId AND w.status = 'WAITING_INPUT'")
  int resumeRunning(
      @Param("workOrderId") String workOrderId, @Param("updatedAt") Instant updatedAt);

  /** 单终态 CAS：只有非终态才允许进入终态，重复取消 / 迟到超时影响行数恒为 0。 */
  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Query(
      "UPDATE WorkOrderEntity w SET w.status = :terminalStatus, w.resultSummary = :resultSummary,"
          + " w.errorMessage = :errorMessage, w.activeDurationMs = :activeDurationMs,"
          + " w.promptTokens = :promptTokens, w.completionTokens = :completionTokens,"
          + " w.totalTokens = :totalTokens, w.finishedAt = :finishedAt, w.updatedAt = :finishedAt"
          + " WHERE w.workOrderId = :workOrderId AND w.status IN ('CREATED','RUNNING','WAITING_INPUT')")
  int transitionToTerminal(
      @Param("workOrderId") String workOrderId,
      @Param("terminalStatus") String terminalStatus,
      @Param("resultSummary") String resultSummary,
      @Param("errorMessage") String errorMessage,
      @Param("activeDurationMs") long activeDurationMs,
      @Param("promptTokens") Integer promptTokens,
      @Param("completionTokens") Integer completionTokens,
      @Param("totalTokens") Integer totalTokens,
      @Param("finishedAt") Instant finishedAt);
}
