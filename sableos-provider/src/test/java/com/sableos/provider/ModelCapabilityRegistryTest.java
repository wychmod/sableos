package com.sableos.provider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sableos.core.profile.Profile;
import com.sableos.core.provider.ModelCapability;
import com.sableos.core.provider.ModelCapabilityViolationException;
import com.sableos.core.provider.ProviderRequest;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.Prompt;

/** 020 TC-020-02：能力来源解析 + 不支持模型首次调用前拦截（上游调用 = 0）。 */
class ModelCapabilityRegistryTest {

  private static ProvidersProperties properties(ProvidersProperties.ModelConfig config) {
    return new ProvidersProperties(
        List.of(
            new ProvidersProperties.Provider(
                "deepseek", "openai", "key", "https://example.com", Map.of("rich", config)),
            new ProvidersProperties.Provider("mock", "mock", null, null)));
  }

  private static Profile profile(String provider, String model) {
    return new Profile(
        "agent",
        null,
        null,
        new Profile.ProviderRef(provider, model, null),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        null);
  }

  @Test
  @DisplayName("三层解析：显式配置 > 内置基线 > 保守兜底，来源标记正确")
  void resolvesThreeLayers() {
    ConfiguredModelCapabilityRegistry registry =
        new ConfiguredModelCapabilityRegistry(
            properties(new ProvidersProperties.ModelConfig(65536, 4096, true, true, true)));

    assertThat(registry.resolve("deepseek", "rich").source())
        .isEqualTo(ModelCapability.CapabilitySource.CONFIGURED);
    assertThat(registry.resolve("deepseek", "rich").contextWindowTokens()).isEqualTo(65536);
    assertThat(registry.resolve("deepseek", "deepseek-chat").source())
        .isEqualTo(ModelCapability.CapabilitySource.BUILTIN_DEFAULT);
    assertThat(registry.resolve("deepseek", "custom-unknown-x").source())
        .isEqualTo(ModelCapability.CapabilitySource.CONSERVATIVE_FALLBACK);
    assertThat(registry.resolve("deepseek", "custom-unknown-x").contextWindowTokens())
        .isEqualTo(8192);
  }

  @Test
  @DisplayName("部分字段覆写继承基线，来源仍是 CONFIGURED")
  void partialOverrideInheritsBase() {
    ConfiguredModelCapabilityRegistry registry =
        new ConfiguredModelCapabilityRegistry(
            properties(new ProvidersProperties.ModelConfig(65536, null, null, null, null)));
    ModelCapability capability = registry.resolve("deepseek", "rich");
    assertThat(capability.contextWindowTokens()).isEqualTo(65536);
    assertThat(capability.supportsNativeToolCalling()).isTrue();
    assertThat(capability.source()).isEqualTo(ModelCapability.CapabilitySource.CONFIGURED);
  }

  @Test
  @DisplayName("不支持原生工具调用时，带工具请求在发往上游前拦截（调用数 = 0）")
  void unsupportedNativeToolsRejectedBeforeUpstream() {
    ChatModel model = Mockito.mock(ChatModel.class);
    ProvidersProperties props =
        properties(new ProvidersProperties.ModelConfig(16384, 2048, false, false, false));
    SpringAiProviderServiceImpl service =
        new SpringAiProviderServiceImpl(
            Map.of("deepseek", model),
            props,
            new ToolSchemaAdapter(),
            Mockito.mock(com.sableos.core.provider.LlmCallAuditor.class));

    assertThatThrownBy(
            () ->
                service.chat(
                    "s-1",
                    profile("deepseek", "rich"),
                    new ProviderRequest("hi", List.of(new StubTool()))))
        .isInstanceOf(ModelCapabilityViolationException.class)
        .satisfies(
            error ->
                assertThat(((ModelCapabilityViolationException) error).requiredCapability())
                    .isEqualTo("nativeToolCalling"));
    Mockito.verifyNoInteractions(model);
  }

  @Test
  @DisplayName("流式入口遇到不支持增量的模型退回同步整段交付，不抛能力异常")
  void nonStreamingModelFallsBackToSyncDelivery() {
    ChatModel model = Mockito.mock(ChatModel.class);
    org.springframework.ai.chat.messages.AssistantMessage message =
        new org.springframework.ai.chat.messages.AssistantMessage("full");
    Mockito.when(model.call(Mockito.any(Prompt.class)))
        .thenReturn(
            new org.springframework.ai.chat.model.ChatResponse(
                List.of(new org.springframework.ai.chat.model.Generation(message))));
    ProvidersProperties props =
        properties(new ProvidersProperties.ModelConfig(16384, 2048, false, true, false));
    SpringAiProviderServiceImpl service =
        new SpringAiProviderServiceImpl(
            Map.of("deepseek", model),
            props,
            new ToolSchemaAdapter(),
            Mockito.mock(com.sableos.core.provider.LlmCallAuditor.class));

    StringBuilder delivered = new StringBuilder();
    service.chatStream(
        "s-1",
        profile("deepseek", "rich"),
        new ProviderRequest("hi", List.of()),
        (text, streaming) -> delivered.append(text),
        null);

    assertThat(delivered.toString()).isEqualTo("full");
  }

  private static final class StubTool implements com.sableos.core.tool.SableTool {
    @Override
    public String getName() {
      return "http_get";
    }

    @Override
    public String getDescription() {
      return "test tool";
    }

    @Override
    public String getInputSchema() {
      return "{\"type\":\"object\"}";
    }

    @Override
    public com.sableos.core.tool.ToolResult execute(com.fasterxml.jackson.databind.JsonNode input) {
      return com.sableos.core.tool.ToolResult.success("ok");
    }
  }
}
