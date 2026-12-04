package com.sableos.web.api.dto;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.core.interaction.InteractionQuestionPayload;
import com.sableos.core.interaction.InteractionType;
import com.sableos.core.interaction.RunInteraction;

/** 一次等待请求的对外视图，字段对齐 web-interaction-api §3.1。 */
public record RunInteractionView(
    String requestId,
    String runId,
    String sessionId,
    String interactionType,
    String status,
    String initiatorPrincipalId,
    String toolCallId,
    String toolName,
    String logicalTarget,
    String resolvedTarget,
    String targetVersion,
    String paramsHash,
    String paramsSummary,
    InteractionQuestionPayload question,
    String decidedByPrincipalId,
    String decisionNote,
    String decidedAt,
    String executionPhase,
    String executionOutcome,
    Long executionToolInvocationId,
    String invalidationReason,
    String expiresAt,
    String createdAt) {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  public static RunInteractionView from(RunInteraction interaction) {
    return new RunInteractionView(
        interaction.requestId(),
        interaction.runId(),
        interaction.sessionId(),
        interaction.type().name(),
        interaction.status().name(),
        interaction.initiatorPrincipalId(),
        interaction.toolCallId(),
        interaction.toolName(),
        interaction.logicalTarget(),
        interaction.resolvedTarget(),
        interaction.targetVersion(),
        interaction.paramsHash(),
        interaction.paramsSummary(),
        question(interaction),
        interaction.decidedByPrincipalId(),
        interaction.decisionNote(),
        text(interaction.decidedAt()),
        interaction.executionPhase().name(),
        interaction.executionOutcome().name(),
        interaction.executionToolInvocationId(),
        interaction.invalidationReason(),
        text(interaction.expiresAt()),
        text(interaction.createdAt()));
  }

  private static InteractionQuestionPayload question(RunInteraction interaction) {
    if (interaction.type() != InteractionType.QUESTION || interaction.promptPayloadJson() == null) {
      return null;
    }
    try {
      return MAPPER.readValue(interaction.promptPayloadJson(), InteractionQuestionPayload.class);
    } catch (JsonProcessingException ignored) {
      return null;
    }
  }

  private static String text(java.time.Instant instant) {
    return instant == null ? null : instant.toString();
  }
}
