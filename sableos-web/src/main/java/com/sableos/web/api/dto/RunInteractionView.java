package com.sableos.web.api.dto;

import com.sableos.core.interaction.InteractionStatus;
import com.sableos.core.interaction.InteractionType;
import com.sableos.core.interaction.RunInteraction;

/** 一次等待请求的对外视图。 */
public record RunInteractionView(
    String requestId,
    String runId,
    String sessionId,
    String traceId,
    InteractionType type,
    InteractionStatus status,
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
    String decidedAt,
    String executionPhase,
    String executionOutcome,
    String invalidationReason,
    String expiresAt,
    String createdAt) {

  public static RunInteractionView from(RunInteraction interaction) {
    return new RunInteractionView(
        interaction.requestId(),
        interaction.runId(),
        interaction.sessionId(),
        interaction.traceId(),
        interaction.type(),
        interaction.status(),
        interaction.toolCallId(),
        interaction.toolName(),
        interaction.logicalTarget(),
        interaction.resolvedTarget(),
        interaction.targetVersion(),
        interaction.paramsHash(),
        interaction.paramsSummary(),
        interaction.promptPayloadJson(),
        interaction.decidedByPrincipalId(),
        interaction.decisionPayloadJson(),
        interaction.decisionNote(),
        text(interaction.decidedAt()),
        interaction.executionPhase().name(),
        interaction.executionOutcome().name(),
        interaction.invalidationReason(),
        text(interaction.expiresAt()),
        text(interaction.createdAt()));
  }

  private static String text(java.time.Instant instant) {
    return instant == null ? null : instant.toString();
  }
}
