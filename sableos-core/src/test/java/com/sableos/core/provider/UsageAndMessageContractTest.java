package com.sableos.core.provider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 020 契约：Usage 三态、ChatMessage 不变量与向后兼容构造器。 */
class UsageAndMessageContractTest {

  @Test
  @DisplayName("Usage 三态：null 保持 null，0 保持 0，正数保持正数")
  void usageThreeStates() {
    Usage missing = new Usage(100, 20, 120);
    assertThat(missing.cacheReadTokens()).isNull();
    assertThat(missing.cacheWriteTokens()).isNull();

    Usage explicitZero = new Usage(100, 20, 120, 0, 0);
    assertThat(explicitZero.cacheReadTokens()).isZero();
    assertThat(explicitZero.cacheWriteTokens()).isZero();

    Usage measured = new Usage(100, 20, 120, 60, 15);
    assertThat(measured.cacheReadTokens()).isEqualTo(60);
    assertThat(measured.cacheWriteTokens()).isEqualTo(15);
    // 基础口径原样保留，缓存是分解子口径
    assertThat(measured.promptTokens()).isEqualTo(100);
    assertThat(measured.totalTokens()).isEqualTo(120);
  }

  @Test
  @DisplayName("ChatMessage 角色不变量：TOOL_RESULT 必须带 id/name，其余不得携带")
  void chatMessageRoleInvariants() {
    ChatMessage tool = ChatMessage.toolResult("call-1", "web_fetch", "content");
    assertThat(tool.role()).isEqualTo(ChatMessage.Role.TOOL_RESULT);

    assertThatThrownBy(() -> ChatMessage.toolResult(null, "web_fetch", "x"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> ChatMessage.toolResult(" ", "web_fetch", "x"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> ChatMessage.toolResult("call-1", "", "x"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () ->
                new ChatMessage(
                    ChatMessage.Role.USER,
                    "x",
                    List.of(new ToolCallRequest("c", "t", "{}")),
                    null,
                    null))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  @DisplayName("ProviderRequest/ProviderResponse 旧构造器向后兼容")
  void providerRequestAndResponseBackwardCompatible() {
    ProviderRequest flat = new ProviderRequest("hi", List.of());
    assertThat(flat.hasStructuredMessages()).isFalse();
    assertThat(flat.content()).isEqualTo("hi");

    ProviderRequest structured =
        ProviderRequest.structured(List.of(ChatMessage.user("hi")), List.of());
    assertThat(structured.hasStructuredMessages()).isTrue();
    assertThat(structured.content()).isNull();

    ProviderResponse plain = new ProviderResponse("ok", List.of(), null);
    assertThat(plain.finishReason()).isEqualTo(FinishReason.UNKNOWN);
    ProviderResponse withCalls =
        new ProviderResponse(null, List.of(new ToolCallRequest("c", "t", "{}")), null);
    assertThat(withCalls.finishReason()).isEqualTo(FinishReason.TOOL_CALLS);
  }

  @Test
  @DisplayName("ModelCapability 校验边界与部分覆写来源")
  void modelCapabilityValidationAndOverride() {
    ModelCapability base =
        new ModelCapability(
            8192, 2048, true, true, false, ModelCapability.CapabilitySource.BUILTIN_DEFAULT);
    ModelCapability overridden = base.override(65536, null, null, null, true);
    assertThat(overridden.contextWindowTokens()).isEqualTo(65536);
    assertThat(overridden.maxOutputTokens()).isEqualTo(2048);
    assertThat(overridden.supportsCacheUsage()).isTrue();
    assertThat(overridden.source()).isEqualTo(ModelCapability.CapabilitySource.CONFIGURED);

    assertThatThrownBy(
            () ->
                new ModelCapability(
                    100, 100, true, true, false, ModelCapability.CapabilitySource.CONFIGURED))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
