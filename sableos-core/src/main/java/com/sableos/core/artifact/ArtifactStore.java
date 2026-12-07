package com.sableos.core.artifact;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 产物登记与清理流水的持久化端口（034 / 数据模型 §2）。实现在 {@code sableos-storage}，绑定单一工作区。
 *
 * <p>所有写入方法自带事务边界：{@code claim} 在同一事务内复核资格并写唯一删除资格令牌；{@code settle} 在同一事务内写登记状态、 生产端派生状态与逐项流水。
 */
public interface ArtifactStore {

  /** 登记产物并挂接初始保护引用。 */
  TemporaryArtifact insert(TemporaryArtifact draft, List<ArtifactReference> references);

  /** 按 ID 查询；不在本工作区返回空。 */
  Optional<TemporaryArtifact> find(String artifactId);

  /** 预览分页：{@code publishedAt DESC, artifactId DESC}，从游标位置之后继续。 */
  List<TemporaryArtifact> page(
      ArtifactCategory category, int limit, Instant publishedBefore, String artifactIdBefore);

  /** 有效保护引用数。 */
  int countReferences(String artifactId);

  /** 批量有效保护引用数。 */
  Map<String, Integer> countReferences(List<String> artifactIds);

  /**
   * 在同一写事务内申请保护引用：先复核可用性，不可用时不落引用。
   *
   * @return 可用性与是否落库
   */
  ProtectResult protect(String artifactId, ArtifactReference reference, Instant now);

  /** 释放保护引用。 */
  void release(String artifactId, ArtifactReference reference);

  /** 只向后推的保留期延长；已进入删除资格或已删除时不生效。 */
  boolean extend(String artifactId, Instant retainUntil, String reasonCode, Instant now);

  /**
   * 受理一个清理批次：写批次与逐项 {@code PENDING} 流水。
   *
   * @throws ArtifactNotFoundException 任一 ID 不在本工作区
   */
  CleanupRunRecord createRun(
      String idempotencyKey,
      String selectionDigest,
      String actor,
      List<String> artifactIds,
      String traceId,
      String runtimeInstanceId,
      Instant now);

  Optional<CleanupRunRecord> findRun(String cleanupRunId);

  Optional<CleanupRunRecord> findRunByIdempotency(String actor, String idempotencyKey);

  /** 条件更新 {@code QUEUED -> RUNNING}。 */
  boolean markRunning(String cleanupRunId, String runtimeInstanceId, Instant now);

  /**
   * 为一项申请删除资格：单事务内读取登记与引用、调用 {@code evaluator} 复核、条件更新 {@code ACTIVE -> CLAIMING_DELETE} 并写逐项
   * {@code CLAIMED}。资格写失败（并发引用 / 延长）时重读重判，最终受保护则写逐项 {@code RETAINED}。
   */
  ClaimOutcome claim(
      String cleanupRunId,
      String artifactId,
      String claimToken,
      Instant now,
      ClaimEvaluator evaluator);

  /** 结算一项：登记状态、生产端派生状态与逐项结果同事务写回。 */
  void settle(SettleCommand command);

  /** 按逐项流水收敛批次状态。 */
  void finishRun(String cleanupRunId, Instant now);

  /**
   * 未收敛批次（{@code QUEUED} / {@code RUNNING}），供启动对账。
   *
   * <p>只返回<b>非本进程实例</b>受理的批次：本进程活动中的资格与批次不能被自己的启动对账夺走。
   */
  List<String> findUnfinishedRunIds(String runtimeInstanceId);

  /**
   * 撤销一个尚未执行的批次（执行器拒绝时用）：删逐项流水与批次行，释放幂等键。
   *
   * <p>只允许撤销仍为 {@code QUEUED} 且无已结算项的批次；不触碰任何产物登记与文件。
   */
  void abandonRun(String cleanupRunId);

  /** 旧实例遗留批次按中断结算：未执行项保留并记 {@code RESTART_INTERRUPTED}。 */
  void reconcileInterruptedRun(String cleanupRunId, Instant now);

  /** 仍处于删除资格的登记，供启动对账；排除本进程实例自己受理的批次。 */
  List<TemporaryArtifact> findClaiming(String runtimeInstanceId);

  /** 启动对账时按核实结果补记登记与资格。 */
  void reconcileClaim(String artifactId, ReconcileOutcome outcome, Instant now);

  /** 保护引用申请结果。 */
  record ProtectResult(ArtifactAvailability availability, boolean referencePersisted) {}

  /** 删除资格申请结果。 */
  record ClaimOutcome(boolean claimed, String reasonCode, TemporaryArtifact artifact) {}

  /** 资格复核回调：入参为登记与当前有效引用数。 */
  @FunctionalInterface
  interface ClaimEvaluator {
    ArtifactRetentionPolicy.ArtifactEligibilityResult evaluate(
        TemporaryArtifact artifact, int referenceCount);
  }

  /** 结算输入。 */
  record SettleCommand(
      String cleanupRunId,
      String artifactId,
      String claimToken,
      SettleOutcome outcome,
      long releasedBytes,
      String reasonCode,
      Instant now) {}

  /** 物理删除结果分类。 */
  enum SettleOutcome {
    /** 由本次调用确认删除。 */
    DELETED,
    /** 执行时已缺失。 */
    ALREADY_ABSENT,
    /** 失败但原文件完好。 */
    FAILED_PRESENT,
    /** 失败且结果存疑。 */
    FAILED_UNKNOWN
  }

  /** 启动对账的补记结果。 */
  enum ReconcileOutcome {
    /** 确认缺失。 */
    ABSENT,
    /** 确认完好、可重试。 */
    INTACT,
    /** 仍无法确认。 */
    UNKNOWN
  }

  /** 批次与逐项流水快照。 */
  record CleanupRunRecord(
      String cleanupRunId,
      CleanupRunStatus status,
      String executedBy,
      String idempotencyKey,
      String selectionDigest,
      String traceId,
      String runtimeInstanceId,
      Instant requestedAt,
      Instant startedAt,
      Instant finishedAt,
      List<ItemRecord> items) {

    public CleanupRunRecord {
      items = items == null ? List.of() : List.copyOf(items);
    }
  }

  /** 逐项流水快照。 */
  record ItemRecord(
      String artifactId,
      ArtifactCategory category,
      CleanupItemState state,
      String reasonCode,
      long requestedSizeBytes,
      long releasedBytes,
      Instant finalizedAt,
      String claimToken) {}
}
