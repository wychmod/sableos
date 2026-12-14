package com.sableos.core.delegation;

/**
 * 054：续派被拒的专用原因码。
 *
 * <p>与 {@link DelegationRejectionReason} 分开，是因为续派有一批「来源工单不合规」的原因，混进 023 的枚举会让既有按码检索的口径变宽，
 * 也更容易把「首派门禁」与「续派门禁」混为一谈。两者都由 {@link DelegationConflictException} 承载（{@code reason()} 返回 023 枚举），
 * 本枚举放在异常的 {@link DelegationConflictException#detail()} 里供审计与消息使用。
 */
public enum ContinuationRejectionReason {
  /** 来源工单不存在（含被删除 / 编号拼错）。 */
  SOURCE_NOT_FOUND,
  /** 来源工单不属于当前父会话：其他主会话不能通过工单编号续派。 */
  SOURCE_SESSION_MISMATCH,
  /** 来源工单不属于当前主体（会话属主不同）。 */
  SOURCE_OWNER_MISMATCH,
  /** 来源工单状态不是 COMPLETED（WAITING_INPUT / FAILED / CANCELLED / TIMED_OUT / 仍在飞）。 */
  SOURCE_NOT_COMPLETED,
  /** 来源工单含写工具，只读续派不适用。 */
  SOURCE_NOT_READ_ONLY,
  /** 来源工单的子会话不存在或已被归档。 */
  CHILD_SESSION_UNUSABLE,
  /** 来源工单的目标 Agent 与本次续派目标不一致。 */
  TARGET_PROFILE_MISMATCH,
  /** 本轮重新计算的三方交集已不再包含来源工单当时的工具（撤权 / 下线 / 目标收窄）。 */
  SOURCE_GRANT_REVOKED
}
