package com.sableos.core.hook;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Hook 执行审计与原子占坑去重契约（依赖倒置）：由 {@code sableos-storage} 提供 JPA 实现。
 *
 * <p>去重键为 {@code UNIQUE (hook_id, event_id)}；{@link #tryClaim} 必须在独立短事务中完成插入， 绝不在持事务期间执行外部 HTTP
 * 或慢逻辑。
 */
public interface HookExecutionAuditor {

  /**
   * 原子占坑（短事务 INSERT，利用 {@code UNIQUE (hook_id, event_id)}）。
   *
   * @return 首次占坑成功返回已分配主键 ID；已存在返回 {@link Optional#empty()}（调用方跳过执行）
   */
  Optional<Long> tryClaim(HookExecutionRecord initialRunningRecord);

  /** 收尾更新（第二段短事务 UPDATE）：写入最终状态、决定、原因、耗时与完成时刻。 */
  void complete(
      long executionId,
      HookDecision decision,
      HookExecutionStatus status,
      HookExecutionMode executionMode,
      String sanitizedReason,
      long durationMs,
      Instant finishedAt);

  Optional<HookExecutionRecord> findByHookIdAndEventId(String hookId, String eventId);

  /** 按 runId 查询该次运行的全部 Hook 审计记录（按 createdAt ASC, id ASC 排序）。 */
  List<HookExecutionRecord> findByRunId(String runId);
}
