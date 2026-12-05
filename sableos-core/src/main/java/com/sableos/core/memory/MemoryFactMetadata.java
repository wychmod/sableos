package com.sableos.core.memory;

import java.time.Instant;

/**
 * 长期记忆条目的来源、时效、作废与幂等关联元信息（027）。
 *
 * <p>所有字段均允许为 null，以兼容既有无元信息的手工记忆。
 *
 * @param candidateId 来源候选 ID（手工记忆为 null）
 * @param correlationId 确定性写入关联键（非空时后端唯一）
 * @param sourceRunId 来源运行 ID
 * @param sourceSessionId 来源会话 ID
 * @param category 分类
 * @param expiresAt 有效期截止时刻；null 表示永不过期
 * @param confirmedBy 确认操作者
 * @param confirmedAt 确认时刻
 * @param invalidatedAt 授权作废时刻；非空表示已作废
 * @param invalidatedBy 作废操作者
 */
public record MemoryFactMetadata(
    String candidateId,
    String correlationId,
    String sourceRunId,
    String sourceSessionId,
    MemoryCategory category,
    Instant expiresAt,
    String confirmedBy,
    Instant confirmedAt,
    Instant invalidatedAt,
    String invalidatedBy) {

  /** 全部字段为空的元信息（等价于既有无标签手工记忆）。 */
  public static MemoryFactMetadata empty() {
    return new MemoryFactMetadata(null, null, null, null, null, null, null, null, null, null);
  }

  /** 是否已被授权作废。 */
  public boolean isInvalidated() {
    return invalidatedAt != null;
  }

  /** 在给定时刻是否已过期（无有效期视为永不过期）。 */
  public boolean isExpiredAt(Instant now) {
    return expiresAt != null && !expiresAt.isAfter(now);
  }
}
