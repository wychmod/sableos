package com.sableos.web.api.dto;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.core.interaction.ApprovalPreview;
import com.sableos.core.interaction.InteractionQuestionPayload;
import com.sableos.core.interaction.InteractionType;
import com.sableos.core.interaction.RunInteraction;

/**
 * 一次等待请求的对外视图，字段对齐 web-interaction-api §3.1。
 *
 * <p>042 追加四个 diff 预览字段：全部可空，非文件类工具与旧载荷都是 {@code null}。预览只是展示辅助， 不参与任何批准判定（判定仍读 {@code
 * targetVersion} / {@code paramsHash} / {@code resolvedTarget}）。
 */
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
    String createdAt,
    String diffPreview,
    Boolean diffPreviewTruncated,
    Boolean diffPreviewRedacted,
    String diffFingerprint) {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  public static RunInteractionView from(RunInteraction interaction) {
    ApprovalPreview preview =
        ApprovalPreview.fromPayload(interaction.promptPayloadJson()).orElse(null);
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
        text(interaction.createdAt()),
        preview == null ? null : preview.diffPreview(),
        preview == null ? null : preview.truncated(),
        preview == null ? null : preview.redacted(),
        preview == null ? null : preview.diffFingerprint());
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
