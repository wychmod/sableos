package com.sableos.core.interaction;

import java.time.Instant;
import java.util.Set;

/** 一次等待请求与决定的聚合视图。 */
public record RunInteraction(
    String requestId,
    String runId,
    String sessionId,
    String traceId,
    InteractionType type,
    InteractionStatus status,
    String initiatorPrincipalId,
    Set<String> eligiblePrincipals,
    Set<String> eligibleRoles,
    String toolCallId,
    String toolName,
    String logicalTarget,
    String resolvedTarget,
    String targetVersion,
    String paramsHash,
    String paramsSummary,
    String promptPayloadJson,
    String decidedByPrincipalId,
    String decisionPayloadJson,
    String decisionNote,
    Instant decidedAt,
    ExecutionPhase executionPhase,
    ExecutionOutcome executionOutcome,
    Long executionToolInvocationId,
    String invalidationReason,
    long version,
    Instant expiresAt,
    Instant createdAt,
    Instant updatedAt) {

  public RunInteraction {
    eligiblePrincipals = (eligiblePrincipals == null) ? Set.of() : Set.copyOf(eligiblePrincipals);
    eligibleRoles = (eligibleRoles == null) ? Set.of() : Set.copyOf(eligibleRoles);
  }
}
