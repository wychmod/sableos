package com.sableos.core.prompt;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.context.ContextLoader;
import com.sableos.core.memory.MemoryProvider;
import com.sableos.core.profile.Profile;
import com.sableos.core.provider.ChatMessage;
import com.sableos.core.provider.ProviderResponse;
import com.sableos.core.provider.ToolCallRequest;
import com.sableos.core.run.CancellationToken;
import com.sableos.core.run.RunContext;
import com.sableos.core.run.RunMode;
import com.sableos.core.session.Session;
import com.sableos.core.session.SessionMessage;
import com.sableos.core.tool.SableTool;
import com.sableos.core.tool.ToolCatalog;
import com.sableos.core.tool.ToolResult;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 058：恢复时给「缺结果」的调用补中断说明。
 *
 * <p>要求只有一条：<b>只改模型可见副本</b>。会话历史与工具审计一个字节都不能动，说明按调用标识现算，重复恢复不累积，也绝不触发工具执行。
 */
class PromptBuilderResumeNoticeTest {

  private static final String TOOL = "web_fetch";

  @TempDir Path agentsDir;
  @TempDir Path bootstrapDir;
  @TempDir Path skillsRoot;

  private ContextLoader contextLoader;
  private final AtomicInteger executions = new AtomicInteger();

  @BeforeEach
  void setUp() throws IOException {
    Path dir = agentsDir.resolve("daily-agent");
    Files.createDirectories(dir);
    Files.writeString(dir.resolve("AGENT.md"), "你是日报助手。", StandardCharsets.UTF_8);
    contextLoader = new ContextLoader(agentsDir, bootstrapDir, skillsRoot);
  }

  @Test
  @DisplayName("同轮两个同名调用只缺第二个结果：第一个保持原结果，第二个补一条中断说明")
  void onlyMissingCallGetsNotice() {
    Session session = twoCallsOnlyFirstAnswered();
    List<SessionMessage> before = session.messages();

    List<ChatMessage> messages = build(session, Set.of("call_b"));

    List<ChatMessage> toolResults = toolResults(messages);
    assertThat(toolResults).extracting(ChatMessage::toolCallId).containsExactly("call_a", "call_b");
    assertThat(toolResults.get(0).content()).isEqualTo("结果A");
    assertThat(toolResults.get(1).content()).isEqualTo(PromptBuilder.RESUME_INTERRUPTED_NOTICE);
    // 说明不是工具结果：没有触发执行，也没有写回会话。
    assertThat(executions.get()).isZero();
    assertThat(session.messages()).isEqualTo(before);
  }

  @Test
  @DisplayName("重复恢复不重复补写：同一标识每次只产生一条说明，会话历史不变")
  void repeatedResumeDoesNotDuplicate() {
    Session session = twoCallsOnlyFirstAnswered();
    List<SessionMessage> before = session.messages();

    List<ChatMessage> first = build(session, Set.of("call_b"));
    List<ChatMessage> second = build(session, Set.of("call_b"));

    assertThat(second).isEqualTo(first);
    assertThat(toolResults(second))
        .filteredOn(message -> PromptBuilder.RESUME_INTERRUPTED_NOTICE.equals(message.content()))
        .hasSize(1);
    assertThat(session.messages()).isEqualTo(before);
  }

  @Test
  @DisplayName("没有核对结论点名时保持 020 的兼容降级，不补任何说明")
  void withoutVerdictKeepsLegacyDowngrade() {
    Session session = twoCallsOnlyFirstAnswered();

    List<ChatMessage> messages = build(session, Set.of());

    assertThat(toolResults(messages)).isEmpty();
    assertThat(messages)
        .anyMatch(message -> message.content() != null && message.content().contains("旧会话兼容表达"));
  }

  @Test
  @DisplayName("缺失的调用未被核对结论点名时宁可不补，也不伪造")
  void unlistedMissingCallIsNotNoticed() {
    Session session = twoCallsOnlyFirstAnswered();

    List<ChatMessage> messages = build(session, Set.of("call_other"));

    assertThat(toolResults(messages)).isEmpty();
  }

  @Test
  @DisplayName("说明文本是固定短语，不含工具参数或结果原文")
  void noticeIsAFixedPhrase() {
    Session session = twoCallsOnlyFirstAnswered();

    String notice =
        toolResults(build(session, Set.of("call_b"))).stream()
            .filter(message -> PromptBuilder.RESUME_INTERRUPTED_NOTICE.equals(message.content()))
            .findFirst()
            .orElseThrow()
            .content();

    assertThat(notice).isEqualTo("上次调用中断，结果未确认，请先核对");
  }

  // ---------------------------------------------------------------- 夹具

  private static List<ChatMessage> toolResults(List<ChatMessage> messages) {
    return messages.stream()
        .filter(message -> message.role() == ChatMessage.Role.TOOL_RESULT)
        .toList();
  }

  /** 一次助手发起两个同名调用，只有第一个回了结果。 */
  private Session twoCallsOnlyFirstAnswered() {
    Session session = new Session("s-resume-notice", "daily-agent", "web", "alice");
    session.appendUserMessage("抓两个网页");
    session.appendAssistantMessage(
        new ProviderResponse(
            null,
            List.of(
                new ToolCallRequest("call_a", TOOL, "{}"),
                new ToolCallRequest("call_b", TOOL, "{}")),
            null));
    session.appendToolResult("call_a", TOOL, ToolResult.success("结果A"));
    return session;
  }

  /** 在给定的恢复说明标识下组装一次提示，返回模型可见消息。 */
  private List<ChatMessage> build(Session session, Set<String> noticeIds) {
    RunContext context =
        new RunContext(
            "run_058",
            null,
            session.id(),
            "cli_resume",
            RunMode.NORMAL,
            null,
            new CancellationToken(),
            null);
    try (RunContext.Scope ignored = RunContext.open(context)) {
      context.resumeNoticeToolCallIds(noticeIds);
      return builder().buildWithBudget(session, profile()).request().messages();
    }
  }

  private static Profile profile() {
    return new Profile(
        "daily-agent",
        "日报 Agent",
        new Profile.Identity("daily-agent", "你是日报助手。"),
        new Profile.ProviderRef("mock", "small-window", null),
        List.of(TOOL),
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
        new CountingCatalog(),
        (MemoryProvider) p -> null,
        java.time.ZoneOffset.UTC,
        policy(),
        new CalibratingTokenEstimator(policy()),
        null,
        null,
        null);
  }

  /** 任何一次工具执行都会被计数：补中断说明绝不能触发执行。 */
  private final class CountingCatalog implements ToolCatalog {

    @Override
    public List<SableTool> toolsFor(Profile profile) {
      return List.of(tool());
    }

    @Override
    public SableTool find(String name) {
      return tool();
    }

    private SableTool tool() {
      return new SableTool() {
        @Override
        public String getName() {
          return TOOL;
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
          executions.incrementAndGet();
          return ToolResult.success("executed");
        }
      };
    }
  }
}
