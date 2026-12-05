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
   * <p>命中既有行时返回 {@code CreateResult(existing, false)}；<b>是否构成「同键异参冲突」由调用方比对 {@code
   * requestFingerprint} 后判定</b>（见 {@code DelegationService} 的 replay 路径），本端口不做业务裁决。
   */
  CreateResult createOrGetExisting(WorkOrder candidate);

  Optional<WorkOrder> findById(String workOrderId);

  Optional<WorkOrder> findByChildRunId(String childRunId);

  List<WorkOrder> findByParentRunId(String parentRunId);

  int countByParentRunId(String parentRunId);

  /** 统计父运行下<b>仍非终态</b>的工单数（配额口径：终态工单不再占用单父运行名额）。 */
  int countActiveByParentRunId(String parentRunId);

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
