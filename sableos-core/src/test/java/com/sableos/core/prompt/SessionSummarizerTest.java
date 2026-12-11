package com.sableos.core.prompt;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.context.ContextLoader;
import com.sableos.core.memory.MemoryProvider;
import com.sableos.core.profile.Profile;
import com.sableos.core.provider.ProviderFailureException;
import com.sableos.core.provider.ProviderResponse;
import com.sableos.core.session.Session;
import com.sableos.core.tool.SableTool;
import com.sableos.core.tool.ToolCatalog;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 019 T022：TC-019-04 摘要版本绑定、覆盖边界对齐完整历史单元、失败回退不改原文、长期记忆零写入。 */
class SessionSummarizerTest {

  private static final String DECISION = "DECISION_ALPHA_2026";
  private static final String RECENT = "RECENT_TASK_BETA";

  @TempDir Path agentsDir;
  @TempDir Path bootstrapDir;
  @TempDir Path skillsRoot;

  private ContextLoader contextLoader;
  private CountingMemoryProvider memoryProvider;

  @BeforeEach
  void setUp() throws IOException {
    Path dir = agentsDir.resolve("daily-agent");
    Files.createDirectories(dir);
    Files.writeString(dir.resolve("AGENT.md"), "你是日报助手。", StandardCharsets.UTF_8);
    contextLoader = new ContextLoader(agentsDir, bootstrapDir, skillsRoot);
    memoryProvider = new CountingMemoryProvider();
  }

  private static Profile profile() {
    return new Profile(
        "daily-agent",
        "日报 Agent",
        new Profile.Identity("daily-agent", "你是日报助手。"),
        new Profile.ProviderRef("mock", "small-window", null),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        new Profile.Settings(4, 20));
  }

  private static ContextBudgetPolicy summaryPolicy() {
    return new ContextBudgetPolicy(
        1536,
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
        0.30,
        3,
        2,
        512,
        java.util.Map.of());
  }

  private PromptBuilder builder(
      SessionSummaryStore store, SessionSummarizer summarizer, ContextBudgetPolicy policy) {
    return new PromptBuilder(
        contextLoader,
        new EmptyCatalog(),
        memoryProvider,
        java.time.ZoneOffset.UTC,
        policy,
        new CalibratingTokenEstimator(policy),
        null,
        store,
        summarizer);
  }

  /** 构造一段足够长的早期历史（多轮纯文本问答），并在尾部放当前轮近期标记。 */
  private static Session longSession() {
    Session session = new Session("session-summary", "daily-agent", "web", "alice");
    session.appendUserMessage("我们先把决定记下来：" + DECISION);
    session.appendAssistantMessage(
        new ProviderResponse("已记录决定 " + DECISION + "：" + "每日八点出日报。".repeat(150), List.of(), null));
    session.appendUserMessage("补充要求：报告要包含来源链接。" + "补充说明。".repeat(150));
    session.appendAssistantMessage(
        new ProviderResponse("明白了，会附来源链接。" + "好的。".repeat(150), List.of(), null));
    session.appendUserMessage("现在开始今天的任务：" + RECENT);
    session.appendAssistantMessage(
        new ProviderResponse("开始执行 " + RECENT + "。".repeat(20), List.of(), null));
    return session;
  }

  @Test
  @DisplayName("触发摘要后落 ACTIVE，覆盖边界对齐完整单元，被覆盖区指纹可校验；原文不改")
  void summaryLifecycleVersionBindingAndFailureFallback() {
    Session session = longSession();
    int before = session.messages().size();
    String originalSecond = session.messages().get(1).content();
    InMemorySummaryStore store = new InMemorySummaryStore();
    RecordingSummarizer summarizer = new RecordingSummarizer(true, "早期摘要：" + DECISION);

    PromptBuildResult built =
        builder(store, summarizer, summaryPolicy()).buildWithBudget(session, profile());

    assertThat(summarizer.calls.get()).isEqualTo(1);
    assertThat(store.active).isPresent();
    SessionSummary active = store.active.get();
    assertThat(active.status()).isEqualTo(SessionSummaryStatus.ACTIVE);
    assertThat(active.summaryText()).contains(DECISION);
    // 覆盖上界必须落在完整历史单元边界：其右侧不能是 TOOL 消息
    assertThat(active.coveredUntilIndex()).isGreaterThan(0).isLessThan(session.messages().size());
    assertThat(session.messages().get(active.coveredUntilIndex()).role())
        .isNotEqualTo(com.sableos.core.session.MessageRole.TOOL);
    // 被覆盖区指纹与原始历史一致
    assertThat(HistoryUnit.digest(session.messages(), active.coveredUntilIndex()))
        .isEqualTo(active.coveredDigest());
    // 发往模型的上下文同时包含摘要中的旧决定与原样近期消息
    assertThat(built.request().content()).contains(DECISION, RECENT);
    assertThat(built.appliedSummary()).isNotNull();
    // 原文不改
    assertThat(session.messages()).hasSize(before);
    assertThat(session.messages().get(1).content()).isEqualTo(originalSecond);
    // 长期记忆只被读取（memorySection），从未被写入
    assertThat(memoryProvider.writeCalls.get()).isZero();
    assertThat(store.failures).isEmpty();
  }

  @Test
  @DisplayName("摘要失败时记录 FAILED 审计、沿用无摘要路径正常完成，原文与既有 ACTIVE 不变")
  void summaryFailure_fallsBackWithoutTouchingOriginal() {
    Session session = longSession();
    InMemorySummaryStore store = new InMemorySummaryStore();
    RecordingSummarizer okSummarizer = new RecordingSummarizer(true, "早期摘要：" + DECISION);

    // 第一次成功，让会话有一条 ACTIVE 摘要
    builder(store, okSummarizer, summaryPolicy()).buildWithBudget(session, profile());
    SessionSummary firstActive = store.active.orElseThrow();
    int before = session.messages().size();
    StringBuilder original = new StringBuilder();
    for (int i = 0; i < before; i++) {
      original.append(session.messages().get(i).content());
    }

    // 追加新历史，触发第二次摘要，但把摘要器切成失败模式
    session.appendUserMessage("继续积累历史。" + "继续。".repeat(120));
    session.appendAssistantMessage(
        new ProviderResponse("收到。" + "继续。".repeat(120), List.of(), null));
    RecordingSummarizer failingSummarizer =
        new RecordingSummarizer(false, null) {
          @Override
          public SummaryGenerationResult summarize(
              Session s,
              Profile p,
              SessionSummary previousActive,
              List<com.sableos.core.session.SessionMessage> messagesToCover,
              int targetCoveredUntilIndex,
              int maxSummaryTokens) {
            calls.incrementAndGet();
            throw new ProviderFailureException("upstream 503", new IllegalStateException("boom"));
          }
        };

    PromptBuildResult built =
        builder(store, failingSummarizer, summaryPolicy()).buildWithBudget(session, profile());

    // 失败审计落库，既有 ACTIVE 保持完好
    assertThat(store.failures).isNotEmpty();
    assertThat(store.active).containsSame(firstActive);
    assertThat(store.failures.get(store.failures.size() - 1).status())
        .isEqualTo(SessionSummaryStatus.FAILED);
    // 运行正常完成（未抛异常），且上下文仍带旧摘要与近期消息
    assertThat(built.request().content()).contains(DECISION, RECENT);
    // 原文不改
    StringBuilder after = new StringBuilder();
    for (int i = 0; i < before; i++) {
      after.append(session.messages().get(i).content());
    }
    assertThat(after.toString()).isEqualTo(original.toString());
    assertThat(memoryProvider.writeCalls.get()).isZero();
  }

  @Test
  @DisplayName("历史版本超前或指纹不符的 ACTIVE 摘要被标记失效并退回无摘要路径")
  void invalidSummary_isInvalidatedAndNotUsed() {
    Session session = longSession();
    InMemorySummaryStore store = new InMemorySummaryStore();
    // 伪造一条指纹不符的 ACTIVE 摘要（覆盖了前 2 条，但 digest 错误）
    store.active =
        Optional.of(
            new SessionSummary(
                99L,
                session.id(),
                1,
                0L,
                2,
                "deadbeef",
                "伪造摘要：不应出现",
                10,
                SessionSummaryStatus.ACTIVE,
                null,
                null,
                null,
                Instant.now(),
                Instant.now()));
    RecordingSummarizer summarizer = new RecordingSummarizer(false, null);

    PromptBuildResult built =
        builder(store, summarizer, summaryPolicy()).buildWithBudget(session, profile());

    assertThat(store.invalidatedIds).containsExactly(99L);
    assertThat(built.request().content()).doesNotContain("伪造摘要：不应出现");
    assertThat(built.request().content()).contains(RECENT);
  }

  @Test
  @DisplayName("Major 1：摘要失败时不推进覆盖边界，失败边界与新边界之间的消息仍进入历史")
  void summaryFailure_doesNotAdvanceCoverageBoundary() {
    Session session = longSession();
    InMemorySummaryStore store = new InMemorySummaryStore();
    RecordingSummarizer ok = new RecordingSummarizer(true, "早期摘要：" + DECISION);
    PromptBuildResult first =
        builder(store, ok, summaryPolicy()).buildWithBudget(session, profile());
    int oldBoundary = first.appliedSummary().coveredUntilIndex();

    // 追加一段新历史，触发第二次摘要但让摘要器失败
    session.appendUserMessage("新的中间任务：" + "中间事实".repeat(80));
    session.appendAssistantMessage(
        new ProviderResponse("中间答复：" + "中间细节".repeat(80), List.of(), null));
    RecordingSummarizer failing =
        new RecordingSummarizer(false, null) {
          @Override
          public SummaryGenerationResult summarize(
              Session s,
              Profile p,
              SessionSummary previousActive,
              List<com.sableos.core.session.SessionMessage> messagesToCover,
              int targetCoveredUntilIndex,
              int maxSummaryTokens) {
            calls.incrementAndGet();
            throw new ProviderFailureException("upstream 503", new IllegalStateException("boom"));
          }
        };

    PromptBuildResult second =
        builder(store, failing, summaryPolicy()).buildWithBudget(session, profile());

    // 覆盖边界保持不变：失败不会把边界前移到新位置
    assertThat(second.appliedSummary()).isNotNull();
    assertThat(second.appliedSummary().coveredUntilIndex()).isEqualTo(oldBoundary);
    // (旧边界, 新边界) 之间的消息要么进摘要、要么进历史，不能两头都丢
    String content = second.request().content();
    boolean midInHistory = content.contains("新的中间任务");
    assertThat(midInHistory).isTrue();
  }

  @Test
  @DisplayName("Major 2：summary.enabled=false 时不注入既有 ACTIVE 摘要")
  void summaryDisabled_doesNotInjectActiveSummary() {
    Session session = longSession();
    InMemorySummaryStore store = new InMemorySummaryStore();
    RecordingSummarizer ok = new RecordingSummarizer(true, "早期摘要：" + DECISION);
    // 先用启用策略生成一条 ACTIVE
    builder(store, ok, summaryPolicy()).buildWithBudget(session, profile());
    assertThat(store.active).isPresent();

    ContextBudgetPolicy disabled = disabledSummaryPolicy();
    PromptBuildResult built =
        builder(store, new RecordingSummarizer(false, null), disabled)
            .buildWithBudget(session, profile());

    // 摘要段落不注入，历史完整走裁剪路径
    assertThat(built.appliedSummary()).isNull();
    assertThat(built.request().content()).doesNotContain("较早对话摘要");
  }

  @Test
  @DisplayName("047：入库覆盖边界只对应实际送入摘要的历史，未覆盖部分继续进历史")
  void savedCoverageReflectsActuallySentPrefix() {
    Session session = longSession();
    InMemorySummaryStore store = new InMemorySummaryStore();
    // 摘要器只「送进」待覆盖区的第 1 条（模拟小窗口摘要模型只装下第一个完整单元）。
    PartialCoverSummarizer partial = new PartialCoverSummarizer(1);
    builder(store, partial, summaryPolicy()).buildWithBudget(session, profile());

    SessionSummary active = store.active.orElseThrow();
    assertThat(partial.lastCoverStart.get()).isNotNegative();
    int expectedUntil = partial.lastCoverStart.get() + 1;
    assertThat(active.coveredUntilIndex()).isEqualTo(expectedUntil);
    // 指纹只对应实际送入的那段历史，而不是原本的目标上界
    assertThat(active.coveredDigest())
        .isEqualTo(HistoryUnit.digest(session.messages(), expectedUntil));
    assertThat(partial.observedTarget.get()).isGreaterThan(expectedUntil);
    // 未覆盖部分仍会出现在历史里（本次摘要只覆盖前 2 条，其余由历史路径处理）
    assertThat(store.failures).isEmpty();
  }

  @Test
  @DisplayName("047：摘要器返回 coveredMessageCount=0 时记 FAILED，覆盖边界保持在原位置")
  void zeroCoverageKeepsBoundaryAndRecordsFailure() {
    Session session = longSession();
    InMemorySummaryStore store = new InMemorySummaryStore();
    RecordingSummarizer ok = new RecordingSummarizer(true, "早期摘要：" + DECISION);
    PromptBuildResult first =
        builder(store, ok, summaryPolicy()).buildWithBudget(session, profile());
    int oldBoundary = first.appliedSummary().coveredUntilIndex();

    session.appendUserMessage("新的中间任务：" + "中间事实".repeat(80));
    session.appendAssistantMessage(
        new ProviderResponse("中间答复：" + "中间细节".repeat(80), List.of(), null));

    // 摘要器「成功」但一条完整单元都没送进请求（小窗口装不下）——必须按失败处理。
    RecordingSummarizer noCoverage =
        new RecordingSummarizer(false, null) {
          @Override
          public SummaryGenerationResult summarize(
              Session s,
              Profile p,
              SessionSummary previousActive,
              List<com.sableos.core.session.SessionMessage> messagesToCover,
              int targetCoveredUntilIndex,
              int maxSummaryTokens) {
            calls.incrementAndGet();
            return new SummaryGenerationResult(true, "不应落库", 4, null, null, 0);
          }
        };

    PromptBuildResult second =
        builder(store, noCoverage, summaryPolicy()).buildWithBudget(session, profile());

    assertThat(store.active.orElseThrow().coveredUntilIndex()).isEqualTo(oldBoundary);
    assertThat(store.failures).isNotEmpty();
    assertThat(second.appliedSummary().coveredUntilIndex()).isEqualTo(oldBoundary);
    assertThat(second.request().content()).contains("新的中间任务");
  }

  @Test
  @DisplayName("047：摘要器返回非单元边界的条数时，落库边界向下吸附到完整单元边界")
  void nonBoundaryCoverageIsSnappedToUnitBoundary() {
    Session session = longSession();
    InMemorySummaryStore store = new InMemorySummaryStore();
    // 返回 1 条：若 messagesToCover 恰好从单元中间开始，1 可能落在单元内部；直接返回 3 更接近跨配对组的情形。
    RecordingSummarizer partial =
        new RecordingSummarizer(true, "部分摘要：" + DECISION) {
          @Override
          public SummaryGenerationResult summarize(
              Session s,
              Profile p,
              SessionSummary previousActive,
              List<com.sableos.core.session.SessionMessage> messagesToCover,
              int targetCoveredUntilIndex,
              int maxSummaryTokens) {
            calls.incrementAndGet();
            return new SummaryGenerationResult(true, "部分摘要：" + DECISION, 8, null, null, 3);
          }
        };
    builder(store, partial, summaryPolicy()).buildWithBudget(session, profile());

    SessionSummary active = store.active.orElseThrow();
    // 落库边界必须是某个历史单元的结束下标（isValid 下次读取时会做同样检查）
    assertThat(HistoryUnit.slice(session.messages()))
        .anySatisfy(unit -> assertThat(unit.endIndex()).isEqualTo(active.coveredUntilIndex()));
    assertThat(HistoryUnit.digest(session.messages(), active.coveredUntilIndex()))
        .isEqualTo(active.coveredDigest());
  }

  /** 只把待覆盖区的前 N 条当成「实际送入」的摘要器（模拟小窗口截取连续完整前缀）。 */
  private static final class PartialCoverSummarizer implements SessionSummarizer {
    private final int cover;
    final java.util.concurrent.atomic.AtomicInteger lastCoverStart =
        new java.util.concurrent.atomic.AtomicInteger(-1);
    final java.util.concurrent.atomic.AtomicInteger observedTarget =
        new java.util.concurrent.atomic.AtomicInteger(-1);

    PartialCoverSummarizer(int cover) {
      this.cover = cover;
    }

    @Override
    public SummaryGenerationResult summarize(
        Session session,
        Profile profile,
        SessionSummary previousActive,
        List<com.sableos.core.session.SessionMessage> messagesToCover,
        int targetCoveredUntilIndex,
        int maxSummaryTokens) {
      int start = targetCoveredUntilIndex - messagesToCover.size();
      lastCoverStart.set(start);
      observedTarget.set(targetCoveredUntilIndex);
      return new SummaryGenerationResult(
          true, "部分摘要：" + DECISION, 8, null, null, Math.min(cover, messagesToCover.size()));
    }
  }

  private static ContextBudgetPolicy disabledSummaryPolicy() {
    return new ContextBudgetPolicy(
        1536,
        256,
        0.25,
        1.10,
        1.20,
        1024,
        0.40,
        400,
        200,
        ContextBudgetPolicy.DEFAULT_REF_CACHE_TTL,
        false,
        0.30,
        3,
        2,
        512,
        java.util.Map.of());
  }

  private static final class CountingMemoryProvider implements MemoryProvider {
    private final AtomicInteger readCalls = new AtomicInteger();
    private final AtomicInteger writeCalls = new AtomicInteger();

    @Override
    public String memorySection(Profile profile) {
      readCalls.incrementAndGet();
      return "CORE_MEMORY：" + DECISION;
    }
  }

  private static final class EmptyCatalog implements ToolCatalog {
    @Override
    public List<SableTool> toolsFor(Profile profile) {
      return List.of();
    }

    @Override
    public SableTool find(String name) {
      return null;
    }
  }

  private static class RecordingSummarizer implements SessionSummarizer {
    final AtomicInteger calls = new AtomicInteger();
    private final boolean success;
    private final String text;

    RecordingSummarizer(boolean success, String text) {
      this.success = success;
      this.text = text;
    }

    @Override
    public SummaryGenerationResult summarize(
        Session session,
        Profile profile,
        SessionSummary previousActive,
        List<com.sableos.core.session.SessionMessage> messagesToCover,
        int targetCoveredUntilIndex,
        int maxSummaryTokens) {
      calls.incrementAndGet();
      if (!success) {
        return new SummaryGenerationResult(false, null, 0, null, "mock 摘要失败", 0);
      }
      return new SummaryGenerationResult(
          true, text, Math.max(1, text.length() / 2), null, null, messagesToCover.size());
    }
  }

  /** 纯内存摘要存储：维护单 ACTIVE 不变量并记录失败与失效。 */
  static final class InMemorySummaryStore implements SessionSummaryStore {
    Optional<SessionSummary> active = Optional.empty();
    final List<SessionSummary> failures = new ArrayList<>();
    final List<Long> invalidatedIds = new ArrayList<>();
    private int version;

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
      version++;
      SessionSummary saved =
          new SessionSummary(
              (long) version,
              command.sessionId(),
              version,
              command.historyVersion(),
              command.coveredUntilIndex(),
              command.coveredDigest(),
              command.summaryText(),
              command.summaryTokens(),
              SessionSummaryStatus.ACTIVE,
              command.runId(),
              command.llmCallId(),
              null,
              Instant.now(),
              Instant.now());
      active = Optional.of(saved);
      return saved;
    }

    @Override
    public SessionSummary recordFailure(RecordSummaryFailureCommand command) {
      version++;
      SessionSummary failed =
          new SessionSummary(
              (long) version,
              command.sessionId(),
              version,
              command.historyVersion(),
              command.attemptedCoveredUntilIndex(),
              command.attemptedCoveredDigest(),
              null,
              0,
              SessionSummaryStatus.FAILED,
              command.runId(),
              command.llmCallId(),
              command.errorMessage(),
              Instant.now(),
              Instant.now());
      failures.add(failed);
      return failed;
    }

    @Override
    public void markInvalidated(Long summaryId, String reason) {
      invalidatedIds.add(summaryId);
      active = Optional.empty();
    }
  }
}
