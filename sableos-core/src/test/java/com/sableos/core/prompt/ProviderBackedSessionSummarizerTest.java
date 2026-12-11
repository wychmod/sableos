package com.sableos.core.prompt;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.profile.Profile;
import com.sableos.core.provider.ProviderRequest;
import com.sableos.core.provider.ProviderResponse;
import com.sableos.core.provider.ProviderService;
import com.sableos.core.provider.ToolCallRequest;
import com.sableos.core.run.RunContext;
import com.sableos.core.session.Session;
import com.sableos.core.session.SessionMessage;
import com.sableos.core.tool.ToolResult;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 047 US1：摘要请求按摘要模型窗口组包，覆盖范围与模型实际收到的历史一致。
 *
 * <p>用一个「小窗口的测试摘要模型」（{@code ContextBudgetPolicy.modelWindows} 里显式声明）捕获实际请求，钉住：
 *
 * <ol>
 *   <li>摘要请求不拆散工具请求 / 结果配对；
 *   <li>{@code coveredMessageCount} 落在完整历史单元边界上，且等于实际送入的消息条数；
 *   <li>预算之外的关键约定仍属未覆盖历史（不在请求正文里，也不计入覆盖）；
 *   <li>装不下任何完整单元时不发起调用、返回 {@code coveredMessageCount=0} 的失败。
 * </ol>
 */
class ProviderBackedSessionSummarizerTest {

  private static final String CONVENTION = "CONVENTION_KEEP_2026";
  private static final String EARLY_FACT = "早期约定：日报每天八点发。";

  /** 捕获实际发往摘要模型的请求。 */
  private static final class CapturingProvider implements ProviderService {
    final List<ProviderRequest> requests = new ArrayList<>();
    final AtomicInteger calls = new AtomicInteger();
    private final String reply;

    CapturingProvider(String reply) {
      this.reply = reply;
    }

    @Override
    public ProviderResponse chat(String sessionId, Profile profile, ProviderRequest request) {
      calls.incrementAndGet();
      requests.add(request);
      return new ProviderResponse(reply, List.of(), null);
    }
  }

  /** 摘要模型的小窗口：输入预算被压到只装得下几条消息。 */
  private static ContextBudgetPolicy tinySummaryWindow(int windowTokens) {
    return new ContextBudgetPolicy(
        8192,
        256,
        0.25,
        1.10,
        1.20,
        1024,
        0.40,
        400,
        200,
        ContextBudgetPolicy.DEFAULT_REF_CACHE_TTL,
        true,
        0.70,
        4,
        2,
        512,
        Map.of(
            "tiny-summarizer",
            new ContextBudgetPolicy.ModelWindowOverride(windowTokens, 256, null)));
  }

  private static Profile profile() {
    return new Profile(
        "summary-agent",
        "摘要 Agent",
        new Profile.Identity("summary-agent", "你是摘要助手。"),
        new Profile.ProviderRef("mock", "tiny-summarizer", null),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        new Profile.Settings(4, 20));
  }

  private static ProviderBackedSessionSummarizer summarizer(
      ProviderService provider, ContextBudgetPolicy policy) {
    return new ProviderBackedSessionSummarizer(
        provider, "", "", policy, new CalibratingTokenEstimator(policy));
  }

  /**
   * 构造一段待覆盖历史：先是一个工具配对组，再是一条很长的正文，最后是一条「关键约定」。
   *
   * <p>工具配对组的开头放在最前，保证「预算只够前半段」时，被选中前缀必须在配对组之后整组停下。
   */
  private static List<SessionMessage> messagesWithToolPairThenConvention() {
    List<SessionMessage> messages = new ArrayList<>();
    messages.add(SessionMessage.user("先读一下项目说明。" + EARLY_FACT));
    messages.add(
        SessionMessage.assistant(
            new ProviderResponse(
                "我来读取。",
                List.of(
                    new ToolCallRequest("call-read-1", "read_file", "{\"path\":\"AGENTS.md\"}")),
                null)));
    messages.add(
        SessionMessage.tool(
            "call-read-1", "read_file", ToolResult.success("AGENTS.md 正文。" + "规则段落。".repeat(60))));
    messages.add(SessionMessage.user("后续补充说明。" + "细节。".repeat(200)));
    messages.add(
        SessionMessage.assistant(new ProviderResponse("收到。" + "细节。".repeat(200), List.of(), null)));
    messages.add(SessionMessage.user("最后的关键约定：" + CONVENTION));
    messages.add(
        SessionMessage.assistant(new ProviderResponse("约定已记下：" + CONVENTION, List.of(), null)));
    return messages;
  }

  @Test
  @DisplayName("小窗口摘要请求：不拆散工具配对，覆盖前缀落在完整单元边界，预算外约定未被覆盖")
  void summarizedPrefixKeepsToolPairingAndStopsAtUnitBoundary() {
    // 窗口刻意小：固定说明 + 已有摘要 + 输出要求先吃掉大部分，只剩一两单元的空间。
    ContextBudgetPolicy policy = tinySummaryWindow(640);
    CapturingProvider provider = new CapturingProvider("较早对话摘要。");
    List<SessionMessage> toCover = messagesWithToolPairThenConvention();
    int target = 99;

    SessionSummarizer.SummaryGenerationResult result =
        summarizer(provider, policy).summarize(session(), profile(), null, toCover, target, 128);

    assertThat(provider.calls.get()).isEqualTo(1);
    assertThat(result.success()).isTrue();
    int covered = result.coveredMessageCount();
    assertThat(covered).isGreaterThan(0).isLessThan(toCover.size());

    // 1) 覆盖前缀恰好是完整历史单元边界：下一个单元不能从 TOOL 结果中间开始。
    List<HistoryUnit> units = HistoryUnit.slice(toCover);
    int coveredUnits = 0;
    int count = 0;
    for (HistoryUnit unit : units) {
      if (count + unit.messages().size() > covered) {
        break;
      }
      count += unit.messages().size();
      coveredUnits++;
    }
    assertThat(count).as("覆盖条数必须落在完整单元边界上").isEqualTo(covered);
    assertThat(coveredUnits).isGreaterThanOrEqualTo(1);
    HistoryUnit next = units.size() > coveredUnits ? units.get(coveredUnits) : null;
    assertThat(next == null ? covered : next.startIndex()).isEqualTo(covered);

    // 2) 工具配对没有被拆散：送进请求的正文里，ASSISTANT 的工具请求与其结果同进同出。
    String request = provider.requests.get(0).content();
    boolean pairSelected = units.get(1).endIndex() <= covered;
    if (pairSelected) {
      assertThat(request).contains("read_file");
      assertThat(request).contains("AGENTS.md 正文");
    }
    // 结构化消息仍为空（摘要请求是单段文本），不伪造配对。
    assertThat(provider.requests.get(0).hasStructuredMessages()).isFalse();

    // 3) 预算之外的「关键约定」仍属未覆盖历史：既不在请求正文，也不计入覆盖。
    assertThat(request).doesNotContain(CONVENTION);
    assertThat(covered).isLessThan(toCover.size());

    // 4) 请求正文的起始段包含固定说明与已有摘要占位（组包口径稳定）。
    assertThat(request).contains(ProviderBackedSessionSummarizer.INSTRUCTION);
    assertThat(request).contains("## 新增待覆盖对话");
  }

  @Test
  @DisplayName("摘要模型窗口连一个完整单元都装不下：零调用，返回 coveredMessageCount=0 的失败")
  void noUnitFitsReturnsFailureWithoutCallingModel() {
    // 窗口 256、预留 256 → 可用输入为 0；固定说明都装不下。
    ContextBudgetPolicy policy = tinySummaryWindow(256);
    CapturingProvider provider = new CapturingProvider("不应被调用");

    SessionSummarizer.SummaryGenerationResult result =
        summarizer(provider, policy)
            .summarize(session(), profile(), null, messagesWithToolPairThenConvention(), 99, 128);

    assertThat(result.success()).isFalse();
    assertThat(result.coveredMessageCount()).isZero();
    assertThat(result.errorMessage()).contains("装不下任何完整历史单元");
    assertThat(provider.calls.get()).isZero();
  }

  @Test
  @DisplayName("摘要模型返回空内容：失败且覆盖 0，不假装覆盖了历史")
  void emptyModelReplyFailsWithoutCoverage() {
    ContextBudgetPolicy policy = tinySummaryWindow(640);
    CapturingProvider provider = new CapturingProvider("   ");

    SessionSummarizer.SummaryGenerationResult result =
        summarizer(provider, policy)
            .summarize(session(), profile(), null, messagesWithToolPairThenConvention(), 99, 128);

    assertThat(result.success()).isFalse();
    assertThat(result.coveredMessageCount()).isZero();
    assertThat(result.errorMessage()).contains("空内容");
    assertThat(provider.calls.get()).isEqualTo(1);
  }

  @Test
  @DisplayName("摘要模型调用异常：失败且覆盖 0，覆盖边界保持不动")
  void providerFailureYieldsZeroCoverage() {
    ContextBudgetPolicy policy = tinySummaryWindow(640);
    ProviderService failing =
        new ProviderService() {
          @Override
          public ProviderResponse chat(String sessionId, Profile profile, ProviderRequest request) {
            throw new com.sableos.core.provider.ProviderFailureException(
                "upstream 503", new IllegalStateException("boom"));
          }
        };

    SessionSummarizer.SummaryGenerationResult result =
        summarizer(failing, policy)
            .summarize(session(), profile(), null, messagesWithToolPairThenConvention(), 99, 128);

    assertThat(result.success()).isFalse();
    assertThat(result.coveredMessageCount()).isZero();
    assertThat(result.errorMessage()).doesNotContain("\n");
  }

  @Test
  @DisplayName("已有摘要计入输入预算：已有摘要越长，能覆盖的新增历史越少")
  void previousSummaryConsumesBudget() {
    ContextBudgetPolicy policy = tinySummaryWindow(640);
    List<SessionMessage> toCover = messagesWithToolPairThenConvention();

    CapturingProvider bare = new CapturingProvider("摘要");
    int withoutPrevious =
        summarizer(bare, policy)
            .summarize(session(), profile(), null, toCover, 99, 128)
            .coveredMessageCount();

    SessionSummary previous =
        new SessionSummary(
            1L,
            "session-summary-047",
            1,
            0L,
            0,
            "digest",
            "已有摘要。" + "历史事项。".repeat(300),
            300,
            SessionSummaryStatus.ACTIVE,
            null,
            null,
            null,
            java.time.Instant.now(),
            java.time.Instant.now());
    CapturingProvider withPrevious = new CapturingProvider("摘要");
    int withPrev =
        summarizer(withPrevious, policy)
            .summarize(session(), profile(), previous, toCover, 99, 128)
            .coveredMessageCount();

    assertThat(withPrev).isLessThan(withoutPrevious);
  }

  @Test
  @DisplayName("无待覆盖消息时直接沿用已有摘要，不调用模型")
  void emptyCoverListReusesPreviousSummary() {
    CapturingProvider provider = new CapturingProvider("不应被调用");
    SessionSummary previous =
        new SessionSummary(
            1L,
            "session-summary-047",
            1,
            0L,
            0,
            "digest",
            "旧摘要",
            4,
            SessionSummaryStatus.ACTIVE,
            null,
            null,
            null,
            java.time.Instant.now(),
            java.time.Instant.now());

    SessionSummarizer.SummaryGenerationResult result =
        summarizer(provider, tinySummaryWindow(640))
            .summarize(session(), profile(), previous, List.of(), 99, 128);

    assertThat(result.success()).isTrue();
    assertThat(result.summaryText()).isEqualTo("旧摘要");
    assertThat(result.coveredMessageCount()).isZero();
    assertThat(provider.calls.get()).isZero();
    assertThat(RunContext.currentRunId()).isNull();
  }

  private static Session session() {
    return new Session("session-summary-047", "summary-agent", "web", "alice");
  }
}
