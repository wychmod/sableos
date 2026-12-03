package com.sableos.core.provider;

import com.sableos.core.tool.SableTool;
import java.util.List;

/**
 * Provider 调用的输入（中立 DTO，不含任何 Spring AI 类型）：兼容单条拍平文本与结构化多角色消息。
 *
 * @param content 拍平文本（结构化消息优先；两者并存时忽略本字段）
 * @param messages 结构化多角色消息；空表表示沿用 {@code content} 的单条 UserMessage 行为
 * @param availableTools 本次可用工具；空列表 = 无可用工具（恒非 null）
 */
public record ProviderRequest(
    String content, List<ChatMessage> messages, List<SableTool> availableTools) {

  public ProviderRequest {
    messages = (messages == null) ? List.of() : List.copyOf(messages);
    availableTools = (availableTools == null) ? List.of() : List.copyOf(availableTools);
  }

  /** 向后兼容 16/17/26/27/30 节两参调用方：单条纯文本输入。 */
  public ProviderRequest(String content, List<SableTool> availableTools) {
    this(content, List.of(), availableTools);
  }

  /** 结构化多角色消息工厂（{@code content = null}）。 */
  public static ProviderRequest structured(
      List<ChatMessage> messages, List<SableTool> availableTools) {
    return new ProviderRequest(null, messages, availableTools);
  }

  /** 是否携带结构化消息。 */
  public boolean hasStructuredMessages() {
    return !messages.isEmpty();
  }
}
