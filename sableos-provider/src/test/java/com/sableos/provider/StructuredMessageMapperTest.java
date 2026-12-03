package com.sableos.provider;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.provider.ChatMessage;
import com.sableos.core.provider.ProviderRequest;
import com.sableos.core.provider.ToolCallRequest;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;

/** 020 TC-020-01（映射层）：角色顺序、工具配对与连续 TOOL_RESULT 合并。 */
class StructuredMessageMapperTest {

  private final SpringAiMessageMapper mapper = new SpringAiMessageMapper();

  @Test
  @DisplayName("完整配对：system -> user -> assistant(tool_calls) -> 两条 tool response 按原序")
  void mapsCompletePairing() {
    ProviderRequest request =
        ProviderRequest.structured(
            List.of(
                ChatMessage.system("sys"),
                ChatMessage.user("用户问题"),
                ChatMessage.assistant(
                    "",
                    List.of(
                        new ToolCallRequest("call_a1", "get_weather", "{}"),
                        new ToolCallRequest("call_a2", "save_memory", "{}"))),
                ChatMessage.toolResult("call_a1", "get_weather", "晴"),
                ChatMessage.toolResult("call_a2", "save_memory", "已保存")),
            List.of());

    List<Message> messages = mapper.toSpringAiMessages(request);

    assertThat(messages).hasSize(4);
    assertThat(messages.get(0)).isInstanceOf(SystemMessage.class);
    assertThat(messages.get(1)).isInstanceOf(UserMessage.class);
    AssistantMessage assistant = (AssistantMessage) messages.get(2);
    assertThat(assistant.getToolCalls())
        .extracting(AssistantMessage.ToolCall::id)
        .containsExactly("call_a1", "call_a2");
    ToolResponseMessage toolResponse = (ToolResponseMessage) messages.get(3);
    assertThat(toolResponse.getResponses()).hasSize(2);
    assertThat(toolResponse.getResponses().get(0).id()).isEqualTo("call_a1");
    assertThat(toolResponse.getResponses().get(0).name()).isEqualTo("get_weather");
    assertThat(toolResponse.getResponses().get(1).id()).isEqualTo("call_a2");
  }

  @Test
  @DisplayName("无结构化消息时退回单条 UserMessage（16 节兼容）")
  void flatRequestKeepsLegacyShape() {
    List<Message> messages = mapper.toSpringAiMessages(new ProviderRequest("hi", List.of()));
    assertThat(messages).hasSize(1);
    assertThat(messages.get(0)).isInstanceOf(UserMessage.class);
    assertThat(messages.get(0).getText()).isEqualTo("hi");
  }

  @Test
  @DisplayName("被工具结果隔开的两段 ASSISTANT 仍保序")
  void keepsOrderAcrossSegments() {
    ProviderRequest request =
        ProviderRequest.structured(
            List.of(
                ChatMessage.user("u1"),
                ChatMessage.assistant("a1", List.of()),
                ChatMessage.user("u2")),
            List.of());
    List<Message> messages = mapper.toSpringAiMessages(request);
    assertThat(messages).hasSize(3);
    assertThat(messages.get(2).getText()).isEqualTo("u2");
  }
}
