package com.sableos.core.delegation;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** 工单持久化端口（依赖倒置，JPA 实现落 {@code sableos-storage}）。 */
public interface WorkOrderStore {

  /** 幂等创建结果。 */
  record CreateResult(WorkOrder workOrder, boolean created) {}

  /**
   * 原子幂等创建：最终裁决是数据库唯一约束 {@code UNIQUE(parent_run_id, idempotency_key)}。
   *
   * <p>命中既有行且 {@code requestFingerprint} 相同 → {@code CreateResult(existing, false)}； 命中既有行但指纹不同 → 抛
   * {@link DelegationConflictException}（{@code IDEMPOTENCY_KEY_CONFLICT}）。
   */
  CreateResult createOrGetExisting(WorkOrder candidate);

  Optional<WorkOrder> findById(String workOrderId);

  Optional<WorkOrder> findByChildRunId(String childRunId);

  List<WorkOrder> findByParentRunId(String parentRunId);

  int countByParentRunId(String parentRunId);

  boolean markRunning(String workOrderId, Instant startedAt, Instant updatedAt);

  boolean markWaitingInput(String workOrderId, long activeDurationMs, Instant updatedAt);

  boolean resumeRunning(String workOrderId, Instant updatedAt);

  /** 单终态条件 CAS：仅当 {@code status IN ('CREATED','RUNNING','WAITING_INPUT')} 时生效。 */
  boolean transitionToTerminal(
      String workOrderId,
      WorkOrderStatus terminalStatus,
      String resultSummary,
      String errorMessage,
      long activeDurationMs,
      Integer promptTokens,
      Integer completionTokens,
      Integer totalTokens,
      Instant finishedAt);
}
