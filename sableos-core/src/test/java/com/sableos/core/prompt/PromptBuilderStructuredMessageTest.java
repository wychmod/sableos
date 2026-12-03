package com.sableos.core.prompt;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.context.ContextLoader;
import com.sableos.core.memory.MemoryProvider;
import com.sableos.core.profile.Profile;
import com.sableos.core.provider.ChatMessage;
import com.sableos.core.provider.ProviderResponse;
import com.sableos.core.provider.ToolCallRequest;
import com.sableos.core.session.Session;
import com.sableos.core.tool.SableTool;
import com.sableos.core.tool.ToolCatalog;
import com.sableos.core.tool.ToolResult;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 020 TC-020-02：原生配对构建 + 旧会话缺 toolCallId 兼容降级（不伪造 ID）。 */
class PromptBuilderStructuredMessageTest {

  @TempDir Path agentsDir;
  @TempDir Path bootstrapDir;
  @TempDir Path skillsRoot;

  private ContextLoader contextLoader;

  @BeforeEach
  void setUp() throws IOException {
    Path dir = agentsDir.resolve("daily-agent");
    Files.createDirectories(dir);
    Files.writeString(dir.resolve("AGENT.md"), "你是日报助手。", StandardCharsets.UTF_8);
    contextLoader = new ContextLoader(agentsDir, bootstrapDir, skillsRoot);
  }

  private static Profile profile() {
    return new Profile(
        "daily-agent",
        "日报 Agent",
        new Profile.Identity("daily-agent", "你是日报助手。"),
        new Profile.ProviderRef("mock", "small-window", null),
        List.of("web_fetch"),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        new Profile.Settings(4, 20));
  }

  private static ContextBudgetPolicy policy() {
    return new ContextBudgetPolicy(
        16384,
        1024,
        0.25,
        1.10,
        1.20,
        4096,
        0.40,
        400,
        200,
        ContextBudgetPolicy.DEFAULT_REF_CACHE_TTL,
        false,
        0.70,
        4,
        2,
        512,
        java.util.Map.of());
  }

  private PromptBuilder builder() {
    return new PromptBuilder(
        contextLoader,
        new SingleToolCatalog(),
        (MemoryProvider) p -> null,
        java.time.ZoneOffset.UTC,
        policy(),
        new CalibratingTokenEstimator(policy()),
        null,
        null,
        null);
  }

  @Test
  @DisplayName("完整配对：产出原生 ASSISTANT(toolCalls) + TOOL_RESULT(toolCallId)")
  void completePairingProducesNativeMessages() {
    Session session = new Session("s-native", "daily-agent", "web", "alice");
    session.appendUserMessage("查天气并记录");
    session.appendAssistantMessage(
        new ProviderResponse(
            null,
            List.of(
                new ToolCallRequest("call_a1", "web_fetch", "{}"),
                new ToolCallRequest("call_a2", "web_fetch", "{}")),
            null));
    session.appendToolResult("call_a1", "web_fetch", ToolResult.success("晴 22C"));
    session.appendToolResult("call_a2", "web_fetch", ToolResult.success("已记录"));

    PromptBuildResult built = builder().buildWithBudget(session, profile());
    List<ChatMessage> messages = built.request().messages();

    assertThat(messages.get(0).role()).isEqualTo(ChatMessage.Role.SYSTEM);
    assertThat(messages)
        .extracting(ChatMessage::role)
        .contains(ChatMessage.Role.USER, ChatMessage.Role.ASSISTANT);
    ChatMessage assistant =
        messages.stream()
            .filter(m -> m.role() == ChatMessage.Role.ASSISTANT && !m.toolCalls().isEmpty())
            .findFirst()
            .orElseThrow();
    assertThat(assistant.toolCalls())
        .extracting(ToolCallRequest::id)
        .containsExactly("call_a1", "call_a2");
    List<ChatMessage> toolResults =
        messages.stream().filter(m -> m.role() == ChatMessage.Role.TOOL_RESULT).toList();
    assertThat(toolResults)
        .extracting(ChatMessage::toolCallId)
        .containsExactly("call_a1", "call_a2");
  }

  @Test
  @DisplayName("完整配对且结果超预算：TOOL_RESULT 使用压缩内容而非原文")
  void compressedToolResultFlowsIntoStructuredMessage() {
    String page = "HEAD " + "h".repeat(60_000) + " MID_SECRET " + "t".repeat(60_000) + " TAIL";
    Session session = new Session("s-compress", "daily-agent", "web", "alice");
    session.appendUserMessage("查长网页");
    session.appendAssistantMessage(
        new ProviderResponse(
            null, List.of(new ToolCallRequest("call_c1", "web_fetch", "{}")), null));
    session.appendToolResult("call_c1", "web_fetch", ToolResult.success(page));

    PromptBuildResult built = builder().buildWithBudget(session, profile());
    List<ChatMessage> toolResults =
        built.request().messages().stream()
            .filter(message -> message.role() == ChatMessage.Role.TOOL_RESULT)
            .toList();

    assertThat(toolResults).hasSize(1);
    assertThat(toolResults.get(0).toolCallId()).isEqualTo("call_c1");
    assertThat(toolResults.get(0).content())
        .contains("大工具结果已按上下文预算压缩")
        .doesNotContain("MID_SECRET");
  }

  @Test
  @DisplayName("旧会话缺 toolCallId：不伪造 ID，整组降级为兼容文本且保留全部事实")
  void legacyMissingToolCallIdDowngradesWithoutFabrication() {
    Session session = new Session("s-legacy", "daily-agent", "web", "alice");
    session.appendUserMessage("查天气并记录");
    session.appendAssistantMessage(
        new ProviderResponse(
            null, List.of(new ToolCallRequest("call_1", "web_fetch", "{}")), null));
    // 旧路径：不带 toolCallId
    session.appendToolResult("web_fetch", ToolResult.success("晴 22C"));

    PromptBuildResult built = builder().buildWithBudget(session, profile());

    List<ChatMessage> messages = built.request().messages();
    assertThat(messages).noneMatch(m -> m.role() == ChatMessage.Role.TOOL_RESULT);
    String flattened =
        messages.stream().map(ChatMessage::content).reduce("", (a, b) -> a + "\n" + b);
    assertThat(flattened).contains("查天气并记录", "晴 22C", "历史记录（旧会话兼容表达");
    // 原文未被篡改
    assertThat(session.messages().get(2).toolCallId()).isNull();
    assertThat(session.messages().get(2).content()).isEqualTo("晴 22C");
  }

  @Test
  @DisplayName("结果数少于调用数：同样降级，绝不按顺序硬塞 ID")
  void partialPairingDowngrades() {
    Session session = new Session("s-partial", "daily-agent", "web", "alice");
    session.appendUserMessage("两个工具");
    session.appendAssistantMessage(
        new ProviderResponse(
            null,
            List.of(
                new ToolCallRequest("call_a", "web_fetch", "{}"),
                new ToolCallRequest("call_b", "web_fetch", "{}")),
            null));
    session.appendToolResult("call_a", "web_fetch", ToolResult.success("结果A"));

    PromptBuildResult built = builder().buildWithBudget(session, profile());
    assertThat(built.request().messages()).noneMatch(m -> m.role() == ChatMessage.Role.TOOL_RESULT);
  }

  private static final class SingleToolCatalog implements ToolCatalog {
    @Override
    public List<SableTool> toolsFor(Profile profile) {
      return List.of(tool());
    }

    @Override
    public SableTool find(String name) {
      return tool();
    }

    private static SableTool tool() {
      return new SableTool() {
        @Override
        public String getName() {
          return "web_fetch";
        }

        @Override
        public String getDescription() {
          return "抓取网页";
        }

        @Override
        public String getInputSchema() {
          return "{\"type\":\"object\"}";
        }

        @Override
        public ToolResult execute(com.fasterxml.jackson.databind.JsonNode input) {
          return ToolResult.success("ok");
        }
      };
    }
  }
}
