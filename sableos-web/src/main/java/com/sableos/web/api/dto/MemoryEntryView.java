package com.sableos.web.api.dto;

import com.sableos.core.memory.MemoryEntryRecord;
import java.time.Instant;

/** 结构化长期记忆条目视图（027，含来源、时效与作废状态）。 */
public record MemoryEntryView(
    String entryId,
    String profileName,
    String scope,
    String content,
    String category,
    String sourceRunId,
    String sourceSessionId,
    String correlationId,
    String confirmedBy,
    Instant confirmedAt,
    Instant createdAt,
    Instant expiresAt,
    boolean expired,
    Instant invalidatedAt,
    String invalidatedBy) {

  /** 由领域对象转换；{@code now} 用于判定是否已过期。 */
  public static MemoryEntryView from(MemoryEntryRecord record, Instant now) {
    var metadata = record.metadata();
    return new MemoryEntryView(
        record.entryId(),
        record.profileName(),
        record.scope() == null ? null : record.scope().name(),
        record.content(),
        metadata == null || metadata.category() == null ? null : metadata.category().name(),
        metadata == null ? null : metadata.sourceRunId(),
        metadata == null ? null : metadata.sourceSessionId(),
        metadata == null ? null : metadata.correlationId(),
        metadata == null ? null : metadata.confirmedBy(),
        metadata == null ? null : metadata.confirmedAt(),
        record.createdAt(),
        metadata == null ? null : metadata.expiresAt(),
        record.isExpiredAt(now),
        metadata == null ? null : metadata.invalidatedAt(),
        metadata == null ? null : metadata.invalidatedBy());
  }
}
