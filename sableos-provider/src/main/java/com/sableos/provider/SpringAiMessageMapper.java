package com.sableos.provider;

import com.sableos.core.provider.ChatMessage;
import com.sableos.core.provider.ProviderRequest;
import java.util.ArrayList;
import java.util.List;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;

/**
 * 中立 {@link ChatMessage} → Spring AI 原生消息翻译器（020 research D-03）。
 *
 * <p>只做 DTO 转换、不执行工具；连续 {@code TOOL_RESULT} 合并为一个 {@link ToolResponseMessage}， 其响应列表按原序展开为独立的上游
 * {@code role="tool"} 消息。
 */
public class SpringAiMessageMapper {

  /**
   * 翻译结构化消息；空表时退回单条 {@link UserMessage}（16 节兼容行为）。
   *
   * @param request 本次请求
   * @return Spring AI 消息列表
   */
  public List<Message> toSpringAiMessages(ProviderRequest request) {
    if (request == null || !request.hasStructuredMessages()) {
      return List.of(new UserMessage(request == null ? "" : orEmpty(request.content())));
    }
    List<Message> messages = new ArrayList<>(request.messages().size());
    List<ToolResponseMessage.ToolResponse> pendingResponses = new ArrayList<>();
    for (ChatMessage message : request.messages()) {
      if (message.role() == ChatMessage.Role.TOOL_RESULT) {
        pendingResponses.add(
            new ToolResponseMessage.ToolResponse(
                message.toolCallId(), message.toolName(), orEmpty(message.content())));
        continue;
      }
      flushToolResponses(messages, pendingResponses);
      messages.add(toSpringAiMessage(message));
    }
    flushToolResponses(messages, pendingResponses);
    return List.copyOf(messages);
  }

  private static void flushToolResponses(
      List<Message> messages, List<ToolResponseMessage.ToolResponse> pending) {
    if (pending.isEmpty()) {
      return;
    }
    messages.add(ToolResponseMessage.builder().responses(List.copyOf(pending)).build());
    pending.clear();
  }

  private static Message toSpringAiMessage(ChatMessage message) {
    return switch (message.role()) {
      case SYSTEM -> new SystemMessage(orEmpty(message.content()));
      case USER -> new UserMessage(orEmpty(message.content()));
      case ASSISTANT -> toAssistantMessage(message);
      case TOOL_RESULT -> throw new IllegalArgumentException("TOOL_RESULT 必须由调用方合并处理");
    };
  }

  private static AssistantMessage toAssistantMessage(ChatMessage message) {
    if (message.toolCalls().isEmpty()) {
      return new AssistantMessage(orEmpty(message.content()));
    }
    List<AssistantMessage.ToolCall> calls =
        message.toolCalls().stream()
            .map(
                call ->
                    new AssistantMessage.ToolCall(
                        call.id(), "function", call.name(), call.argumentsJson()))
            .toList();
    return AssistantMessage.builder().content(orEmpty(message.content())).toolCalls(calls).build();
  }

  private static String orEmpty(String value) {
    return value == null ? "" : value;
  }
}
