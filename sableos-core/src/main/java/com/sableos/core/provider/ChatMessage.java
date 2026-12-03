package com.sableos.core.provider;

import java.util.List;
import java.util.Objects;

/**
 * 中立的多角色消息（020 契约 §1）：不含任何 Spring AI 类型，由 provider 模块翻译为上游协议消息。
 *
 * <p>角色字段不变量在构造期强校验：{@code TOOL_RESULT} 必须携带非空白 {@code toolCallId} 与 {@code toolName}， 其余角色不得携带；只有
 * {@code ASSISTANT} 允许携带非空 {@code toolCalls}。
 *
 * @param role 角色
 * @param content 正文；{@code TOOL_RESULT} 与 {@code SYSTEM}/{@code USER} 不得为 null
 * @param toolCalls 模型发起的工具调用（仅 ASSISTANT 可非空）
 * @param toolCallId 对应的上游工具调用标识（仅 TOOL_RESULT）
 * @param toolName 工具名（仅 TOOL_RESULT）
 */
public record ChatMessage(
    Role role,
    String content,
    List<ToolCallRequest> toolCalls,
    String toolCallId,
    String toolName) {

  /** 原生消息角色。 */
  public enum Role {
    SYSTEM,
    USER,
    ASSISTANT,
    TOOL_RESULT
  }

  public ChatMessage {
    Objects.requireNonNull(role, "role 不能为空");
    toolCalls = (toolCalls == null) ? List.of() : List.copyOf(toolCalls);
    if (role == Role.TOOL_RESULT) {
      if (toolCallId == null || toolCallId.isBlank()) {
        throw new IllegalArgumentException("TOOL_RESULT 的 toolCallId 不能为空");
      }
      if (toolName == null || toolName.isBlank()) {
        throw new IllegalArgumentException("TOOL_RESULT 的 toolName 不能为空");
      }
      if (!toolCalls.isEmpty()) {
        throw new IllegalArgumentException("TOOL_RESULT 不得携带 toolCalls");
      }
    } else if (toolCallId != null || toolName != null) {
      throw new IllegalArgumentException(role + " 不得携带 toolCallId / toolName");
    }
    if (role != Role.ASSISTANT && !toolCalls.isEmpty()) {
      throw new IllegalArgumentException(role + " 不得携带 toolCalls");
    }
  }

  /** 系统指令。 */
  public static ChatMessage system(String content) {
    return new ChatMessage(Role.SYSTEM, content == null ? "" : content, List.of(), null, null);
  }

  /** 用户消息。 */
  public static ChatMessage user(String content) {
    return new ChatMessage(Role.USER, content == null ? "" : content, List.of(), null, null);
  }

  /** 助手消息（可携带工具调用）。 */
  public static ChatMessage assistant(String content, List<ToolCallRequest> toolCalls) {
    return new ChatMessage(Role.ASSISTANT, content, toolCalls, null, null);
  }

  /** 工具结果（必须与某个 {@code AssistantMessage.ToolCall.id()} 配对）。 */
  public static ChatMessage toolResult(String toolCallId, String toolName, String content) {
    return new ChatMessage(
        Role.TOOL_RESULT, content == null ? "" : content, List.of(), toolCallId, toolName);
  }
}
