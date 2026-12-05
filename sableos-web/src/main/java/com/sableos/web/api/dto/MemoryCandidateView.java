package com.sableos.web.api.dto;

import com.sableos.core.memory.MemoryCandidate;
import java.time.Instant;

/** 候选列表与详情响应 DTO（027）。 */
public record MemoryCandidateView(
    String id,
    String profileName,
    String sourceRunId,
    String sourceSessionId,
    Long extractionLlmCallId,
    String extractionTraceId,
    String factSummary,
    String approvedContent,
    String category,
    String suggestedScope,
    String targetScope,
    String correlationId,
    String status,
    String writeStage,
    String writtenEntryId,
    boolean sensitiveFlagged,
    String statusReason,
    int attemptCount,
    Instant suggestedExpiresAt,
    Instant expiresAt,
    String reviewedBy,
    Instant reviewedAt,
    Instant createdAt,
    Instant updatedAt) {

  /** 由领域对象转换。 */
  public static MemoryCandidateView from(MemoryCandidate candidate) {
    return new MemoryCandidateView(
        candidate.id(),
        candidate.profileName(),
        candidate.sourceRunId(),
        candidate.sourceSessionId(),
        candidate.extractionLlmCallId(),
        candidate.extractionTraceId(),
        candidate.factSummary(),
        candidate.approvedContent(),
        name(candidate.category()),
        name(candidate.suggestedScope()),
        name(candidate.targetScope()),
        candidate.correlationId(),
        candidate.status().name(),
        candidate.writeStage().name(),
        candidate.writtenEntryId(),
        candidate.sensitiveFlagged(),
        candidate.statusReason(),
        candidate.attemptCount(),
        candidate.suggestedExpiresAt(),
        candidate.expiresAt(),
        candidate.reviewedBy(),
        candidate.reviewedAt(),
        candidate.createdAt(),
        candidate.updatedAt());
  }

  private static String name(Enum<?> value) {
    return value == null ? null : value.name();
  }
}
