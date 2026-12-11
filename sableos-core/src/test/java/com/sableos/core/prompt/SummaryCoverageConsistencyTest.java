package com.sableos.core.prompt;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.context.ContextLoader;
import com.sableos.core.profile.Profile;
import com.sableos.core.provider.ProviderRequest;
import com.sableos.core.provider.ProviderResponse;
import com.sableos.core.provider.ProviderService;
import com.sableos.core.provider.ToolCallRequest;
import com.sableos.core.run.RunContext;
import com.sableos.core.run.RunMode;
import com.sableos.core.session.Session;
import com.sableos.core.tool.SableTool;
import com.sableos.core.tool.ToolCatalog;
import com.sableos.core.tool.ToolResult;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 047 US1 验收：真实 {@link PromptBuilder} + 真实 {@link ProviderBackedSessionSummarizer}（小窗口测试摘要模型）。
 *
 * <p>用捕获型 provider 拿到「摘要模型实际收到的请求」，逐条对照入库的 {@code covered_until_index} 与 {@code covered_digest}：
 *
 * <ol>
 *   <li>入库边界只对应实际送入的历史（不是原目标上界）；
 *   <li>摘要在工具配对边界停下，不拆散请求 / 结果；
 *   <li>预算之外的关键约定仍属未覆盖历史；
 *   <li>摘要失败（provider 抛错）时覆盖边界保持在原位置。
 * </ol>
 */
class SummaryCoverageConsistencyTest {

  /** 每条消息一个可检索标记，用来数「实际送入了几条」。 */
  private static final String[] MARKERS = {
    "MARK_0_EARLY_CONVENTION",
    "MARK_1_ASSISTANT_CALL",
    "MARK_2_TOOL_RESULT",
    "MARK_3_LONG_BACKGROUND",
    "MARK_4_ASSISTANT_REPLY",
    "MARK_5_KEY_CONVENTION",
    "MARK_6_ASSISTANT_ACK",
    "MARK_7_CURRENT_TASK"
  };

  @TempDir Path agentsDir;
  @TempDir Path bootstrapDir;
  @TempDir Path skillsRoot;

  private ContextLoader contextLoader;

  @BeforeEach
  void setUp() throws IOException {
    Path dir = agentsDir.resolve("coverage-agent");
    Files.createDirectories(dir);
    Files.writeString(dir.resolve("AGENT.md"), "你是覆盖一致性验收助手。", StandardCharsets.UTF_8);
    contextLoader = new ContextLoader(agentsDir, bootstrapDir, skillsRoot);
  }

  private static Profile profile() {
    return new Profile(
        "coverage-agent",
        "覆盖验收 Agent",
        new Profile.Identity("coverage-agent", "你是覆盖一致性验收助手。"),
        new Profile.ProviderRef("mock", "tiny-summarizer", null),
        List.of("web_fetch"),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        new Profile.Settings(4, 20));
  }

  /** 摘要模型窗口很小：足够触发摘要、只装得下前几个完整单元。 */
  private static ContextBudgetPolicy policy() {
    return new ContextBudgetPolicy(
        2048,
        256,
        0.25,
        1.10,
        1.20,
        256,
        0.40,
        400,
        200,
        ContextBudgetPolicy.DEFAULT_REF_CACHE_TTL,
        true,
        0.20,
        3,
        2,
        128,
        Map.of("tiny-summarizer", new ContextBudgetPolicy.ModelWindowOverride(700, 256, null)));
  }

  private PromptBuilder builder(SessionSummarizer summarizer, SessionSummaryStore store) {
    return new PromptBuilder(
        contextLoader,
        new SingleToolCatalog(),
        null,
        java.time.ZoneOffset.UTC,
        policy(),
        new CalibratingTokenEstimator(policy()),
        null,
        store,
        summarizer,
        null,
        null,
        null,
        null,
        false);
  }

  /** 8 条消息：工具配对在 [1,3)，关键约定在 index 5，当前任务在 index 7。 */
  private static Session session() {
    Session session = new Session("session-047-coverage", "coverage-agent", "web", "alice");
    session.appendUserMessage("先把早期约定记下来：" + MARKERS[0]);
    session.appendAssistantMessage(
        new ProviderResponse(
            MARKERS[1],
            List.of(new ToolCallRequest("call-t1", "web_fetch", "{\"url\":\"https://x\"}")),
            null));
    session.appendToolResult(
        "call-t1", "web_fetch", ToolResult.success(MARKERS[2] + "正文。".repeat(40)));
    session.appendUserMessage("再补一大段背景。" + MARKERS[3] + "背景。".repeat(180));
    session.appendAssistantMessage(
        new ProviderResponse(MARKERS[4] + "已读完。".repeat(180), List.of(), null));
    session.appendUserMessage("这里放一条关键约定：" + MARKERS[5]);
    session.appendAssistantMessage(new ProviderResponse(MARKERS[6] + "记下了。", List.of(), null));
    session.appendUserMessage("现在开始今天的任务：" + MARKERS[7]);
    return session;
  }

  @Test
  @DisplayName("入库边界 / 指纹只对应实际送入摘要的历史，工具配对不拆散，预算外约定仍未覆盖")
  void storedCoverageMatchesActuallySentPrefix() {
    Session session = session();
    CapturingSummarizerProvider provider = new CapturingSummarizerProvider("较早对话摘要。");
    InMemorySummaryStore store = new InMemorySummaryStore();
    ProviderBackedSessionSummarizer summarizer =
        new ProviderBackedSessionSummarizer(
            provider, "", "", policy(), new CalibratingTokenEstimator(policy()));

    PromptBuildResult built = builder(summarizer, store).buildWithBudget(session, profile());

    assertThat(provider.requests).hasSize(1);
    String sent = provider.requests.get(0).content();

    // 1) 实际送入的消息条数：从标记 0 开始的一段连续前缀。
    int sentCount = 0;
    for (int index = 0; index < MARKERS.length; index++) {
      if (sent.contains(MARKERS[index])) {
        sentCount++;
      } else {
        break;
      }
    }
    assertThat(sentCount).as("摘要请求应至少送入第一个完整单元").isGreaterThanOrEqualTo(1);

    // 2) 工具配对未被拆散：index 1 与 2 同进同出。
    boolean assistantIn = sent.contains(MARKERS[1]);
    boolean toolIn = sent.contains(MARKERS[2]);
    assertThat(assistantIn).as("工具请求与结果必须同进同出").isEqualTo(toolIn);

    // 3) 入库边界 = 实际送入的连续前缀，指纹只对应这段历史。
    SessionSummary active = store.active.orElseThrow();
    assertThat(active.coveredUntilIndex()).isEqualTo(sentCount);
    assertThat(active.coveredDigest()).isEqualTo(HistoryUnit.digest(session.messages(), sentCount));
    assertThat(active.coveredUntilIndex()).isLessThan(session.messages().size() - 1);

    // 4) 预算之外的关键约定（index 5）仍属未覆盖历史：不在摘要请求里，也不计入覆盖。
    assertThat(sent).doesNotContain(MARKERS[5]);
    assertThat(sentCount).isLessThanOrEqualTo(5);
    // 损失兜底：未覆盖的消息要么在历史里、要么属于当前轮，不能两头都丢。
    assertThat(built.request().content()).contains(MARKERS[7]);

    // 5) 边界对齐完整历史单元：其右侧不是 TOOL 结果。
    if (active.coveredUntilIndex() < session.messages().size()) {
      assertThat(session.messages().get(active.coveredUntilIndex()).role())
          .isNotEqualTo(com.sableos.core.session.MessageRole.TOOL);
    }
    assertThat(store.failures).isEmpty();
  }

  @Test
  @DisplayName("摘要模型失败：覆盖边界保持在原位置，未覆盖消息仍进历史")
  void failureKeepsOriginalBoundary() {
    Session session = session();
    InMemorySummaryStore store = new InMemorySummaryStore();
    ProviderBackedSessionSummarizer okSummarizer =
        new ProviderBackedSessionSummarizer(
            new CapturingSummarizerProvider("较早对话摘要。"),
            "",
            "",
            policy(),
            new CalibratingTokenEstimator(policy()));
    builder(okSummarizer, store).buildWithBudget(session, profile());
    int oldBoundary = store.active.orElseThrow().coveredUntilIndex();

    // 追加新历史并触发第二次摘要，但摘要 provider 抛错。新历史保持很短，确保它能留在历史预算内。
    session.appendUserMessage("继续积累。" + "继续。".repeat(20));
    session.appendAssistantMessage(new ProviderResponse("收到。" + "继续。".repeat(20), List.of(), null));
    session.appendUserMessage("当前任务继续：" + MARKERS[7]);
    ProviderBackedSessionSummarizer failingSummarizer =
        new ProviderBackedSessionSummarizer(
            new FailingProvider(), "", "", policy(), new CalibratingTokenEstimator(policy()));

    PromptBuildResult built = builder(failingSummarizer, store).buildWithBudget(session, profile());

    assertThat(store.active.orElseThrow().coveredUntilIndex()).isEqualTo(oldBoundary);
    assertThat(store.failures).isNotEmpty();
    assertThat(built.appliedSummary().coveredUntilIndex()).isEqualTo(oldBoundary);
    // 失败不吞消息：当前任务与失败边界之后的近期历史仍在上下文里。
    assertThat(built.request().content()).contains(MARKERS[7], "继续积累");
  }

  @Test
  @DisplayName("摘要模型窗口连一个完整单元都装不下：记 FAILED，原 ACTIVE 不动")
  void noUnitFitsKeepsBoundary() {
    Session session = session();
    InMemorySummaryStore store = new InMemorySummaryStore();
    // 已有 ACTIVE：直接伪造一条边界为 0 的（等价于「尚未覆盖任何历史」的起点不可用），先用真实摘要建立一条。
    ProviderBackedSessionSummarizer okSummarizer =
        new ProviderBackedSessionSummarizer(
            new CapturingSummarizerProvider("较早对话摘要。"),
            "",
            "",
            policy(),
            new CalibratingTokenEstimator(policy()));
    builder(okSummarizer, store).buildWithBudget(session, profile());
    int oldBoundary = store.active.orElseThrow().coveredUntilIndex();

    // 窗口 256、预留 256 → 可用输入 0：任何单元都装不下。
    ContextBudgetPolicy zeroBudget =
        new ContextBudgetPolicy(
            8192,
            256,
            0.25,
            1.10,
            1.20,
            256,
            0.40,
            400,
            200,
            ContextBudgetPolicy.DEFAULT_REF_CACHE_TTL,
            true,
            0.20,
            3,
            2,
            128,
            Map.of("tiny-summarizer", new ContextBudgetPolicy.ModelWindowOverride(256, 256, null)));
    ProviderBackedSessionSummarizer starvedSummarizer =
        new ProviderBackedSessionSummarizer(
            new CapturingSummarizerProvider("不应发送"),
            "",
            "",
            zeroBudget,
            new CalibratingTokenEstimator(zeroBudget));

    session.appendUserMessage("又一段新历史。" + "更多。".repeat(200));
    session.appendAssistantMessage(
        new ProviderResponse("好的。" + "更多。".repeat(200), List.of(), null));
    session.appendUserMessage("当前任务：" + MARKERS[7]);
    PromptBuildResult built =
        new PromptBuilder(
                contextLoader,
                new SingleToolCatalog(),
                null,
                java.time.ZoneOffset.UTC,
                policy(),
                new CalibratingTokenEstimator(policy()),
                null,
                store,
                starvedSummarizer,
                null,
                null,
                null,
                null,
                false)
            .buildWithBudget(session, profile());

    assertThat(store.active.orElseThrow().coveredUntilIndex()).isEqualTo(oldBoundary);
    assertThat(store.failures).isNotEmpty();
    assertThat(store.failures.get(store.failures.size() - 1).errorMessage())
        .contains("装不下任何完整历史单元");
    assertThat(built.appliedSummary().coveredUntilIndex()).isEqualTo(oldBoundary);
  }

  @Test
  @DisplayName("049 P-1：ACTIVE 摘要装不下本轮预算时，覆盖区回退到历史路径，不静默丢段")
  void activeSummaryTooLargeFallsBackToHistoryInsteadOfDroppingCoveredRegion() {
    Session session = session();
    // 手工放一条「覆盖前 3 条（0..2，含一个完整工具配对组）」的 ACTIVE 摘要，正文刻意很长。
    int coveredUntil = 3;
    int coveredUnits =
        HistoryUnit.slice(session.messages()).stream()
            .takeWhile(unit -> unit.endIndex() <= coveredUntil)
            .toList()
            .size();
    InMemorySummaryStore store = new InMemorySummaryStore();
    store.active =
        Optional.of(
            new SessionSummary(
                1L,
                session.id(),
                1,
                0L,
                coveredUntil,
                HistoryUnit.digest(session.messages(), coveredUntil),
                "较早摘要：" + "摘要正文。".repeat(600),
                900,
                SessionSummaryStatus.ACTIVE,
                null,
                null,
                null,
                java.time.Instant.now(),
                java.time.Instant.now()));

    ContextDiagnosticsStore diagnosticsStore = new ContextDiagnosticsStore();
    // summarizer=null → 本轮不触发再摘要，只考察「既有 ACTIVE 摘要装不下」这一条路径。
    PromptBuilder promptBuilder =
        new PromptBuilder(
            contextLoader,
            new SingleToolCatalog(),
            null,
            java.time.ZoneOffset.UTC,
            fallbackPolicy(),
            new CalibratingTokenEstimator(fallbackPolicy()),
            null,
            store,
            null,
            null,
            null,
            null,
            diagnosticsStore,
            false);

    PromptBuildResult built;
    try (ContextDiagnosticsContext.Scope diag = ContextDiagnosticsContext.open()) {
      built = promptBuilder.buildWithBudget(session, profile());
    }

    // 1) 摘要段确实没进上下文。
    assertThat(built.request().content()).doesNotContain("摘要正文");
    assertThat(built.appliedSummary()).as("ACTIVE 记录本身仍然可用，只是本轮没注入").isNotNull();
    assertThat(built.appliedSummary().coveredUntilIndex()).isEqualTo(coveredUntil);

    // 2) 覆盖区不再被静默丢掉：每条被覆盖的消息要么进了上下文，要么被明确诊断为「摘要没注入」。
    ContextDiagnostics diagnostics = built.diagnostics();
    assertThat(diagnostics).isNotNull();
    assertThat(diagnostics.summaryCoveredUntilIndex()).as("摘要未注入时生效覆盖上界必须是 0").isZero();
    assertThat(diagnostics.decisions())
        .as("没有任何单元进摘要，就不该再有 SUMMARY_COVERED")
        .noneSatisfy(
            d -> assertThat(d.reason()).isEqualTo(ContextDiagnostics.Reason.SUMMARY_COVERED));

    for (int index = 0; index < coveredUnits; index++) {
      HistoryUnit unit = HistoryUnit.slice(session.messages()).get(index);
      String marker = MARKERS[index];
      boolean inContext = built.request().content().contains(marker);
      boolean diagnosed =
          diagnostics.decisions().stream()
              .anyMatch(
                  d ->
                      d.reason() == ContextDiagnostics.Reason.SUMMARY_NOT_INJECTED
                          && unit.startIndex() == d.startIndex()
                          && unit.endIndex() == d.endIndex());
      assertThat(inContext || diagnosed)
          .as("覆盖区单元 %s 既没进摘要也没进历史，也没被诊断为 SUMMARY_NOT_INJECTED", marker)
          .isTrue();
    }
    // 至少有一个被覆盖的单元真的回到了上下文（证明回退到历史路径，而不是只改了个标签）。
    boolean anyCoveredBackInContext = false;
    for (int index = 0; index < coveredUnits; index++) {
      anyCoveredBackInContext |= built.request().content().contains(MARKERS[index]);
    }
    assertThat(anyCoveredBackInContext).as("覆盖区必须至少有一个单元回退到历史").isTrue();
  }

  /**
   * 049 P-1 用的紧预算：窗口够装必需段 + 当前轮，但远小于上面那条长摘要。
   *
   * <p>与 {@link #policy()} 的区别只在窗口与单结果额度——保留摘要开关为 true，走的才是 {@code applySummary}。
   */
  private static ContextBudgetPolicy fallbackPolicy() {
    return new ContextBudgetPolicy(
        1400,
        256,
        0.25,
        1.10,
        1.20,
        256,
        0.40,
        400,
        200,
        ContextBudgetPolicy.DEFAULT_REF_CACHE_TTL,
        true,
        0.20,
        3,
        2,
        128,
        Map.of("tiny-summarizer", new ContextBudgetPolicy.ModelWindowOverride(1400, 256, null)));
  }

  @Test
  @DisplayName("诊断与摘要一致：覆盖原因与请求序号可在运行上下文下按 runId 取回")
  void diagnosticsRecordSummaryCoveredUnits() {
    Session session = session();
    InMemorySummaryStore store = new InMemorySummaryStore();
    ProviderBackedSessionSummarizer summarizer =
        new ProviderBackedSessionSummarizer(
            new CapturingSummarizerProvider("较早对话摘要。"),
            "",
            "",
            policy(),
            new CalibratingTokenEstimator(policy()));
    ContextDiagnosticsStore diagnosticsStore = new ContextDiagnosticsStore();
    PromptBuilder promptBuilder =
        new PromptBuilder(
            contextLoader,
            new SingleToolCatalog(),
            null,
            java.time.ZoneOffset.UTC,
            policy(),
            new CalibratingTokenEstimator(policy()),
            null,
            store,
            summarizer,
            null,
            null,
            null,
            diagnosticsStore,
            false);

    try (RunContext.Scope ignored =
        RunContext.open(
            new RunContext(
                "run_047_diag", null, session.id(), "test", RunMode.NORMAL, null, null, null))) {
      try (ContextDiagnosticsContext.Scope diag = ContextDiagnosticsContext.open()) {
        PromptBuildResult built = promptBuilder.buildWithBudget(session, profile());
        assertThat(built.diagnostics()).isNotNull();
      }
      ContextDiagnosticsStore.RunContext snapshot =
          diagnosticsStore.find("run_047_diag").orElseThrow();
      assertThat(snapshot.turns()).hasSize(1);
      ContextDiagnostics first = snapshot.turns().get(0);
      assertThat(first.requestSeq()).isEqualTo(1);
      assertThat(first.summaryCoveredUntilIndex())
          .isEqualTo(store.active.orElseThrow().coveredUntilIndex());
      // 摘要覆盖区的单元都记了 SUMMARY_COVERED 原因，且不带任何正文。
      assertThat(first.decisions())
          .filteredOn(d -> d.reason() == ContextDiagnostics.Reason.SUMMARY_COVERED)
          .allSatisfy(
              d -> assertThat(d.kind()).isEqualTo(ContextDiagnostics.Kind.HISTORY_UNIT_SKIPPED));
      for (String marker : MARKERS) {
        assertThat(serialize(first)).doesNotContain(marker);
      }
    }
  }

  private static String serialize(ContextDiagnostics diagnostics) {
    StringBuilder out = new StringBuilder();
    for (ContextDiagnostics.ContextDecision d : diagnostics.decisions()) {
      out.append(d.kind())
          .append(d.reason())
          .append(d.startIndex())
          .append(d.endIndex())
          .append(d.estimatedTokens())
          .append(d.toolName())
          .append(d.toolCallId())
          .append(d.refId());
    }
    return out.toString();
  }

  /** 捕获摘要请求正文的 provider（摘要回复固定）。 */
  private static final class CapturingSummarizerProvider implements ProviderService {
    final List<ProviderRequest> requests = new ArrayList<>();
    private final String reply;

    CapturingSummarizerProvider(String reply) {
      this.reply = reply;
    }

    @Override
    public ProviderResponse chat(String sessionId, Profile profile, ProviderRequest request) {
      requests.add(request);
      return new ProviderResponse(reply, List.of(), null);
    }
  }

  private static final class FailingProvider implements ProviderService {
    @Override
    public ProviderResponse chat(String sessionId, Profile profile, ProviderRequest request) {
      throw new com.sableos.core.provider.ProviderFailureException(
          "upstream 503", new IllegalStateException("boom"));
    }
  }

  private static final class SingleToolCatalog implements ToolCatalog {
    @Override
    public List<SableTool> toolsFor(Profile profile) {
      return List.of(
          new SableTool() {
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
          });
    }

    @Override
    public SableTool find(String name) {
      return null;
    }
  }

  /** 纯内存摘要存储（单 ACTIVE + 失败审计）。 */
  private static final class InMemorySummaryStore implements SessionSummaryStore {
    Optional<SessionSummary> active = Optional.empty();
    final List<SessionSummary> failures = new ArrayList<>();
    private final AtomicInteger version = new AtomicInteger();

    @Override
    public Optional<SessionSummary> findLatestActive(String sessionId) {
      return active;
    }

    @Override
    public List<SessionSummary> listBySession(String sessionId) {
      List<SessionSummary> all = new ArrayList<>();
      active.ifPresent(all::add);
      all.addAll(failures);
      return all;
    }

    @Override
    public SessionSummary saveActive(SaveActiveSummaryCommand command) {
      int next = version.incrementAndGet();
      SessionSummary saved =
          new SessionSummary(
              (long) next,
              command.sessionId(),
              next,
              command.historyVersion(),
              command.coveredUntilIndex(),
              command.coveredDigest(),
              command.summaryText(),
              command.summaryTokens(),
              SessionSummaryStatus.ACTIVE,
              command.runId(),
              command.llmCallId(),
              null,
              java.time.Instant.now(),
              java.time.Instant.now());
      active = Optional.of(saved);
      return saved;
    }

    @Override
    public SessionSummary recordFailure(RecordSummaryFailureCommand command) {
      int next = version.incrementAndGet();
      SessionSummary failed =
          new SessionSummary(
              (long) next,
              command.sessionId(),
              next,
              command.historyVersion(),
              command.attemptedCoveredUntilIndex(),
              command.attemptedCoveredDigest(),
              null,
              0,
              SessionSummaryStatus.FAILED,
              command.runId(),
              command.llmCallId(),
              command.errorMessage(),
              java.time.Instant.now(),
              java.time.Instant.now());
      failures.add(failed);
      return failed;
    }

    @Override
    public void markInvalidated(Long summaryId, String reason) {
      active = Optional.empty();
    }
  }
}
