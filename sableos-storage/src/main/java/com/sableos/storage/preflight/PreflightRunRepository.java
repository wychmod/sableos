package com.sableos.storage.preflight;

import java.time.Instant;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** preflight_runs 仓储（030）。条件更新是投递资格与收敛的唯一依据。 */
public interface PreflightRunRepository extends JpaRepository<PreflightRunEntity, String> {

  /**
   * 报告正文与安全明细更新。
   *
   * <p>投递列不在这里出现：投递状态只能经下面三个条件更新迁移，避免报告写入覆盖已有结论。
   */
  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Query(
      "update PreflightRunEntity r set r.previewText = :previewText,"
          + " r.previewTruncated = :previewTruncated,"
          + " r.detailsJson = :detailsJson, r.updatedAt = :observedAt"
          + " where r.runId = :runId")
  int updateReport(
      @Param("runId") String runId,
      @Param("previewText") String previewText,
      @Param("previewTruncated") boolean previewTruncated,
      @Param("detailsJson") String detailsJson,
      @Param("observedAt") Instant observedAt);

  /** 原子取得唯一投递资格：{@code NOT_REQUESTED -> IN_PROGRESS}，条件更新影响行数即资格。 */
  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Query(
      "update PreflightRunEntity r set r.testDeliveryStatus = 'IN_PROGRESS',"
          + " r.testDeliveryCallId = :toolCallId, r.testDeliveryTargetAlias = :targetAlias,"
          + " r.testDeliveryAt = :now, r.testDeliveryReason = null, r.updatedAt = :now"
          + " where r.runId = :runId and r.testDeliveryStatus = 'NOT_REQUESTED'")
  int claimTestDelivery(
      @Param("runId") String runId,
      @Param("toolCallId") String toolCallId,
      @Param("targetAlias") String targetAlias,
      @Param("now") Instant now);

  /** 未发送的选择：{@code NOT_REQUESTED -> SIMULATED / FAILED}，已有结论时影响行数为 0。 */
  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Query(
      "update PreflightRunEntity r set r.testDeliveryStatus = :status,"
          + " r.testDeliveryCallId = :toolCallId, r.testDeliveryTargetAlias = :targetAlias,"
          + " r.testDeliveryReason = :reason, r.testDeliveryAt = :now, r.updatedAt = :now"
          + " where r.runId = :runId and r.testDeliveryStatus = 'NOT_REQUESTED'")
  int recordTestDeliveryWithoutSend(
      @Param("runId") String runId,
      @Param("status") String status,
      @Param("toolCallId") String toolCallId,
      @Param("targetAlias") String targetAlias,
      @Param("reason") String reason,
      @Param("now") Instant now);

  /** 实际发送收尾：仅在 {@code IN_PROGRESS} 时补最终结论。 */
  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Query(
      "update PreflightRunEntity r set r.testDeliveryStatus = :status,"
          + " r.testDeliveryReason = :reason, r.testDeliveryAt = :now, r.updatedAt = :now"
          + " where r.runId = :runId and r.testDeliveryStatus = 'IN_PROGRESS'")
  int settleTestDelivery(
      @Param("runId") String runId,
      @Param("status") String status,
      @Param("reason") String reason,
      @Param("now") Instant now);

  /** 启动对账：进程重启后仍未收敛的投递一律记 {@code UNKNOWN}，绝不重发。 */
  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Query(
      "update PreflightRunEntity r set r.testDeliveryStatus = 'UNKNOWN',"
          + " r.testDeliveryReason = :reason, r.updatedAt = :now"
          + " where r.testDeliveryStatus = 'IN_PROGRESS'")
  int markUnfinishedDeliveryUnknown(@Param("reason") String reason, @Param("now") Instant now);

  List<PreflightRunEntity> findByTestDeliveryStatus(String status);
}
