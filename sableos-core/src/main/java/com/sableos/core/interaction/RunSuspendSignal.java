package com.sableos.core.interaction;

import com.sableos.core.provider.ToolCallRequest;

/** 协作式挂起信号：仅在交互运行路径内部由工具执行层透传至 ReActLoop。 */
public final class RunSuspendSignal extends RuntimeException {

  private final InteractionType interactionType;
  private final ToolCallRequest toolCall;
  private final InteractionQuestionPayload questionPayload;
  private final ResolvedTarget resolvedTarget;
  private final String promptPayloadJson;

  public RunSuspendSignal(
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
