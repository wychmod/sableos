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

  /**
   * 查询某运行上「已批准、但尚未派发」的请求（023 取消联动用）。
   *
   * <p>这类行停在 {@code APPROVED + PRE_EXEC}：人工已批准，但执行前复检还没走完（取消 / 崩溃 / 进程退出）。 它们既不在 {@link
   * #findPendingByRunId}（那查的是 {@code PENDING}）的范围内，也不是 {@link
   * #findDispatchingUnknown}（那查的是已经派发过的），因此必须单独一条查询才能收口。
   *
   * @param runId 运行标识
   * @return 该运行上全部 {@code APPROVED + PRE_EXEC} 的请求，按创建时间升序
   */
  List<RunInteraction> findApprovedPreExecByRunId(String runId);

  /**
   * 查询已过期、却仍停在 {@code APPROVED + PRE_EXEC} 的请求（启动对账用）。
   *
   * <p>批准后进程崩溃、或在执行前被取消却未能落库的请求会永久悬空：既不会被 {@link #findExpiredPending}（只扫 {@code PENDING}）收成超时，也不会被
   * {@link #findDispatchingUnknown} （只扫 {@code DISPATCHING/UNKNOWN}）对账。以 {@code expiresAt}
   * 为判据收口——一个已经过了请求有效期的 批准动作，绝不应再被执行。
   *
   * @param now 当前时刻
   * @param limit 单批上限
   * @return 已过期但仍未执行的批准请求
   */
  List<RunInteraction> findExpiredApprovedPreExec(Instant now, int limit);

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
