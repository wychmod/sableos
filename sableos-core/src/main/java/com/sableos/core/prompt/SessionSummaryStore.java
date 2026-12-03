package com.sableos.core.prompt;

import java.util.List;
import java.util.Optional;

/**
 * 会话摘要持久化端口（契约 §4.2，由 {@code sableos-storage} 实现）。
 *
 * <p>关键不变量：同一 {@code session_id} 任意时刻至多一条 {@code ACTIVE}；写 {@code FAILED} 记录时绝不修改或覆盖既有 {@code
 * ACTIVE}；本接口及其实现不得写长期记忆。
 */
public interface SessionSummaryStore {

  /** 查询会话当前最新一条 {@code ACTIVE} 摘要。 */
  Optional<SessionSummary> findLatestActive(String sessionId);

  /** 查询会话的全部摘要审计记录（含四种状态，按版本号倒序）。 */
  List<SessionSummary> listBySession(String sessionId);

  /** 在单事务内将旧 {@code ACTIVE} 置为 {@code SUPERSEDED}，并持久化新 {@code ACTIVE} 摘要（版本号自增）。 */
  SessionSummary saveActive(SaveActiveSummaryCommand command);

  /** 持久化一条 {@code FAILED} 审计记录；严禁修改或删除先前的 {@code ACTIVE} 摘要。 */
  SessionSummary recordFailure(RecordSummaryFailureCommand command);

  /** 将已失效的 {@code ACTIVE} 摘要标记为 {@code INVALIDATED}（例如重启后发现 coveredDigest 不匹配）。 */
  void markInvalidated(Long summaryId, String reason);

  /**
   * 保存新 ACTIVE 摘要。
   *
   * @param sessionId 会话标识
   * @param historyVersion 生成时观测到的历史版本
   * @param coveredUntilIndex 覆盖半开上界
   * @param coveredDigest 被覆盖区的指纹
   * @param summaryText 摘要正文（非空）
   * @param summaryTokens 摘要估算 token
   * @param runId 018 运行 ID（可空）
   * @param llmCallId 对应 llm_calls.id（可空）
   */
  record SaveActiveSummaryCommand(
      String sessionId,
      long historyVersion,
      int coveredUntilIndex,
      String coveredDigest,
      String summaryText,
      int summaryTokens,
      String runId,
      Long llmCallId) {}

  /**
   * 记录一次失败的摘要尝试。
   *
   * @param sessionId 会话标识
   * @param historyVersion 观测到的历史版本
   * @param attemptedCoveredUntilIndex 本次尝试覆盖的上界
   * @param attemptedCoveredDigest 本次尝试覆盖区的指纹
   * @param runId 018 运行 ID（可空）
   * @param llmCallId 对应 llm_calls.id（可空；失败调用也可能已落审计）
   * @param errorMessage 可读原因（已脱敏）
   */
  record RecordSummaryFailureCommand(
      String sessionId,
      long historyVersion,
      int attemptedCoveredUntilIndex,
      String attemptedCoveredDigest,
      String runId,
      Long llmCallId,
      String errorMessage) {}
}
