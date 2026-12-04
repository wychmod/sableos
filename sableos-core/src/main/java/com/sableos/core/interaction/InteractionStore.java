package com.sableos.core.interaction;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** 交互请求持久化契约（由 storage 模块实现）。 */
public interface InteractionStore {

  void insert(RunInteraction interaction);

  Optional<RunInteraction> findById(String requestId);

  List<RunInteraction> findByRunIdOrderByCreatedAtAsc(String runId);

  Optional<RunInteraction> findPendingByRunId(String runId);

  List<RunInteraction> findExpiredPending(Instant now, int limit);

  List<RunInteraction> findDispatchingUnknown();

  /** 唯一允许离开 PENDING 的原子更新：requestId + status=PENDING + version 全匹配才成功。 */
  boolean casTransitionFromPending(
      String requestId,
      long expectedVersion,
      InteractionStatus targetStatus,
      String decidedByPrincipalId,
      String decisionPayloadJson,
      String decisionNote,
      ExecutionPhase initialExecutionPhase,
      String invalidationReason,
      Instant now);

  /** PRE_EXEC -> DISPATCHING 且 outcome=UNKNOWN，在调用外部工具前独立提交。 */
  boolean casMarkDispatching(String requestId, long expectedVersion, Instant now);

  /** DISPATCHING -> COMPLETED 且 outcome=CONFIRMED，绑定审计行。 */
  boolean markExecutionConfirmed(
      String requestId, Long toolInvocationId, ExecutionPhase finalPhase, Instant now);

  /** 门禁拦截 / 取消 / 未知对账收口。 */
  boolean markExecutionClosed(
      String requestId,
      ExecutionPhase finalPhase,
      ExecutionOutcome finalOutcome,
      String invalidationReason,
      Instant now);
}
