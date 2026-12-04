package com.sableos.core.interaction;

import com.sableos.core.provider.ToolCallRequest;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;

/** 协作式挂起信号：仅在交互运行路径内部由工具执行层透传至 ReActLoop。 */
@SuppressFBWarnings(
    value = "SE_BAD_FIELD",
    justification = "确认误报：该信号只在进程内透传、从不序列化，挂起状态另由 SuspendedRunState 持久化。")
public final class RunSuspendException extends RuntimeException {

  private final InteractionType interactionType;
  private final ToolCallRequest toolCall;
  private final InteractionQuestionPayload questionPayload;
  private final ResolvedTarget resolvedTarget;
  private final String promptPayloadJson;

  public RunSuspendException(
      InteractionType interactionType,
      ToolCallRequest toolCall,
      InteractionQuestionPayload questionPayload,
      ResolvedTarget resolvedTarget,
      String promptPayloadJson) {
    super("运行挂起等待人工交互");
    this.interactionType = interactionType;
    this.toolCall = toolCall;
    this.questionPayload = questionPayload;
    this.resolvedTarget = resolvedTarget;
    this.promptPayloadJson = promptPayloadJson;
  }

  public InteractionType interactionType() {
    return interactionType;
  }

  public ToolCallRequest toolCall() {
    return toolCall;
  }

  public InteractionQuestionPayload questionPayload() {
    return questionPayload;
  }

  public ResolvedTarget resolvedTarget() {
    return resolvedTarget;
  }

  public String promptPayloadJson() {
    return promptPayloadJson;
  }
}
