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

  /**
   * 054：按父会话列出全部工单（含续派链），按创建时间倒序。
   *
   * <p>用于子会话查询索引的「索引缺失 / 进程重启后从数据库补查」。索引是运行期内存缓存，数据库始终是事实源。
   */
  List<WorkOrder> findByParentSessionId(String parentSessionId);

  /**
   * 054：按子会话列出全部工单（首次 + 各次续派），按创建时间正序。
   *
   * <p>续派校验用它确认「同一子会话的上一张工单已终结」，串行语义由 AgentService 的会话锁兜底， 这里只负责给出真实历史顺序。
   */
  List<WorkOrder> findByChildSessionId(String childSessionId);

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
