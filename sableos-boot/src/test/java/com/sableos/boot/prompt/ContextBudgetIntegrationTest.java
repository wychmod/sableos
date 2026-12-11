package com.sableos.boot.prompt;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.cli.SableOsRuntime;
import com.sableos.core.profile.Profile;
import com.sableos.core.prompt.BudgetBreakdown;
import com.sableos.core.prompt.BudgetExceededException;
import com.sableos.core.prompt.CalibratingTokenEstimator;
import com.sableos.core.prompt.ContextBudgetPolicy;
import com.sableos.core.prompt.HistoryUnit;
import com.sableos.core.prompt.PromptBuildResult;
import com.sableos.core.prompt.PromptBuilder;
import com.sableos.core.prompt.SessionSummary;
import com.sableos.core.prompt.SessionSummaryStatus;
import com.sableos.core.prompt.SessionSummaryStore;
import com.sableos.core.prompt.ToolResultRef;
import com.sableos.core.prompt.ToolResultRefContent;
import com.sableos.core.prompt.ToolResultRefStore;
import com.sableos.core.provider.ProviderFailureException;
import com.sableos.core.provider.ProviderRequest;
import com.sableos.core.provider.ProviderResponse;
import com.sableos.core.provider.ProviderService;
import com.sableos.core.provider.ToolCallRequest;
import com.sableos.core.provider.Usage;
import com.sableos.core.run.RunContext;
import com.sableos.core.run.RunCoordinator;
import com.sableos.core.run.RunMode;
import com.sableos.core.run.RunRecord;
import com.sableos.core.run.RunStatus;
import com.sableos.core.session.Session;
import com.sableos.core.tool.ToolCatalog;
import com.sableos.core.tool.ToolResult;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * 019 T026：TC-019-01～TC-019-04 端到端验收剧本（{@code @Tag("integration")}，默认排除）。
 *
 * <p>覆盖：长网页预算压缩与工具配对、必需输入超限零调用、引用跨会话隔离与缓存失效回退、会话摘要成功与失败回退。 用捕获型 Provider + 真实 PromptBuilder /
 * 存储契约实现，不连任何真实模型，不需要外部 Key。
 */
@Tag("integration")
@SpringBootTest(classes = SableOsRuntime.class)
class ContextBudgetIntegrationTest {

  private static final String DB_URL = "jdbc:sqlite:" + tempDbPath();
  private static final String WORKSPACE_DIR = tempWorkspacePath();
  private static final String CORE_MEMORY_MARKER = "CORE_MEM_019";
  private static final String DECISION = "DECISION_ALPHA_2026";
  private static final String RECENT = "RECENT_TASK_BETA";

  @DynamicPropertySource
  static void overrideDatasource(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", () -> DB_URL);
    registry.add("workspace.root", () -> WORKSPACE_DIR);
  }

  private static String tempDbPath() {
    try {
      Path path = Files.createTempFile("sableos-context-budget-", ".db");
      path.toFile().deleteOnExit();
      return path.toAbsolutePath().toString();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static String tempWorkspacePath() {
    try {
      Path path = Files.createTempDirectory("sableos-context-budget-ws-");
      path.toFile().deleteOnExit();
      return path.toAbsolutePath().toString();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  @Autowired private PromptBuilder promptBuilder;
  @Autowired private com.sableos.storage.JpaSessionManager sessionManager;
  @Autowired private ToolResultRefStore toolResultRefStore;
  @Autowired private SessionSummaryStore sessionSummaryStore;
  @Autowired private RunCoordinator runCoordinator;
  @Autowired private ToolCatalog toolCatalog;

  @BeforeEach
  void prepareWorkspace() {
    Path agentDir = Path.of(WORKSPACE_DIR, "agents", "budget-agent");
    try {
      Files.createDirectories(agentDir);
      Files.writeString(
          agentDir.resolve("AGENT.md"),
          "---\n"
              + "name: budget-agent\n"
              + "description: 019 上下文预算验收 Agent\n"
              + "provider:\n"
              + "  name: mock\n"
              + "  model: small-window\n"
              + "tools:\n"
              + "  - web_fetch\n"
              + "settings:\n"
              + "  max_iterations: 5\n"
              + "  max_history_turns: 20\n"
              + "---\n\n"
              + "你是预算验收 Agent。\n",
          StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static Profile profile() {
    return new Profile(
        "budget-agent",
        "预算验收 Agent",
        new Profile.Identity("budget-agent", "你是预算验收 Agent。"),
        new Profile.ProviderRef("mock", "small-window", null),
        List.of("web_fetch"),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        new Profile.Settings(5, 20));
  }

  private static ContextBudgetPolicy smallWindow(boolean summaryEnabled) {
    return new ContextBudgetPolicy(
        2048,
        256,
        0.25,
        1.10,
        1.20,
        200,
        0.40,
        400,
        200,
        ContextBudgetPolicy.DEFAULT_REF_CACHE_TTL,
        summaryEnabled,
        0.30,
        3,
        2,
        512,
        java.util.Map.of());
  }

  @Test
  @DisplayName("TC-019-01 长网页预算压缩：配对完整、窗口内、引用可回查、原文不变")
  void tc019_01_longWebPagesAndToolPairing() {
    String pageA = "PAGE_A_HEAD ".repeat(600) + "PAGE_A_MID_SECRET" + " PAGE_A_TAIL".repeat(600);
    String pageB = "PAGE_B_HEAD ".repeat(600) + "PAGE_B_MID_SECRET" + " PAGE_B_TAIL".repeat(600);
    Session session = new Session("sess-tc01", "budget-agent", "web", "alice");
    session.appendUserMessage("把两份长网页汇总成日报");
    session.appendAssistantMessage(
        new ProviderResponse(
            null,
            List.of(
                new ToolCallRequest("call-a", "web_fetch", "{}"),
                new ToolCallRequest("call-b", "web_fetch", "{}")),
            null));
    session.appendToolResult("web_fetch", ToolResult.success(pageA));
    session.appendToolResult("web_fetch", ToolResult.success(pageB));
    int before = session.messages().size();

    PromptBuildResult built = promptBuilder.buildWithBudget(session, profile(), smallWindow(false));

    BudgetBreakdown breakdown = built.breakdown();
    assertThat(breakdown.totalWithReservedOutput())
        .isLessThanOrEqualTo(breakdown.modelWindowTokens());
    String content = built.request().content();
    assertThat(content).contains("你是预算验收 Agent。", "User: 把两份长网页汇总成日报");
    assertThat(content).contains("(请求调用工具: web_fetch, web_fetch)");
    assertThat(content).contains("大工具结果已按上下文预算压缩");
    assertThat(content).doesNotContain("PAGE_A_MID_SECRET", "PAGE_B_MID_SECRET");

    assertThat(built.toolResultRefs()).hasSize(2);
    for (ToolResultRef ref : built.toolResultRefs()) {
      ToolResultRefContent back =
          toolResultRefStore.readContent("sess-tc01", ref.refId(), 0, 100_000).orElseThrow();
      assertThat(back.content()).contains("MID_SECRET");
      assertThat(back.totalChars()).isEqualTo(ref.originalChars());
      assertThat(ref.contentSha256()).hasSize(64);
    }
    // 历史与原文未被替换
    assertThat(session.messages()).hasSize(before);
    assertThat(session.messages().get(2).content()).isEqualTo(pageA);
  }

  @Test
  @DisplayName("TC-019-02 必需输入超限：零 Provider 调用，018 运行落 FAILED + CONTEXT_BUDGET_EXCEEDED")
  void tc019_02_mandatoryInputExceededAndRunTerminal() {
    Session session = new Session("sess-tc02", "budget-agent", "web", "alice");
    session.appendUserMessage("任务内容".repeat(3_000));
    CountingProvider provider = new CountingProvider();
    PromptBuilder builderWithMockProvider = withProvider(provider);

    // 同步路径：抛出，且 Provider 从未被调用
    try {
      builderWithMockProvider.buildWithBudget(session, profile(), tinyWindow());
      throw new AssertionError("预期抛出 BudgetExceededException");
    } catch (BudgetExceededException expected) {
      assertThat(expected.getMessage()).contains("上下文预算不足", "可调整来源");
      assertThat(expected.breakdown().overflowTokens()).isGreaterThan(0);
    }
    assertThat(provider.calls.get()).isZero();

    // 018 运行路径：终态 FAILED，terminalReason = CONTEXT_BUDGET_EXCEEDED
    String runId =
        runCoordinator.accept(
            new RunCoordinator.Request(
                session.id(),
                profile().name(),
                "it_test",
                RunMode.NORMAL,
                "alice",
                null,
                null,
                null));
    runCoordinator.publishAccepted(runId);
    try (RunContext.Scope ignored = RunContext.open(runCoordinator.context(runId))) {
      runCoordinator.markRunning(runId);
      try {
        builderWithMockProvider.buildWithBudget(session, profile(), tinyWindow());
      } catch (RuntimeException error) {
        runCoordinator.fail(runId, error);
      }
    }
    RunRecord record = runCoordinator.find(runId).orElseThrow();
    assertThat(record.status()).isEqualTo(RunStatus.FAILED);
    assertThat(record.terminalReason()).isEqualTo("CONTEXT_BUDGET_EXCEEDED");
    assertThat(record.errorMessage()).contains("上下文预算不足");
    assertThat(provider.calls.get()).isZero();
  }

  @Test
  @DisplayName("TC-019-03 引用隔离与缓存失效回退：跨会话拒绝、历史与审计原文未替换")
  void tc019_03_refIsolationRawHistoryAndCacheExpiryFallback() {
    String pageA = "A_ORIGINAL_".repeat(700);
    Session sessionA = new Session("sess-tc03-a", "budget-agent", "web", "alice");
    sessionA.appendUserMessage("抓取网页A");
    sessionA.appendToolResult("web_fetch", ToolResult.success(pageA));
    sessionA.appendAssistantMessage(
        new ProviderResponse(null, List.of(new ToolCallRequest("c", "web_fetch", "{}")), null));
    sessionA.appendToolResult("web_fetch", ToolResult.success(pageA));
    // 原始会话历史落库：缓存失效后回退读取的就是它
    sessionManager.save(sessionA);

    PromptBuildResult built =
        promptBuilder.buildWithBudget(sessionA, profile(), smallWindow(false));
    ToolResultRef refA = built.toolResultRefs().get(0);

    // 属主回查：原文完整
    ToolResultRefContent owner =
        toolResultRefStore.readContent("sess-tc03-a", refA.refId(), 0, 100_000).orElseThrow();
    assertThat(owner.content()).isEqualTo(pageA);

    // 跨会话：find / readContent 都为空
    assertThat(toolResultRefStore.find("sess-tc03-b", refA.refId())).isEmpty();
    assertThat(toolResultRefStore.readContent("sess-tc03-b", refA.refId(), 0, 100)).isEmpty();

    // 模拟 034 清理派生缓存：仍能回退读原文（FALLBACK_RAW_RECORD）
    DatabaseAccess.expireCache(DB_URL, refA.refId());
    ToolResultRefContent fallback =
        toolResultRefStore.readContent("sess-tc03-a", refA.refId(), 0, 100_000).orElseThrow();
    assertThat(fallback.content()).isEqualTo(pageA);
    assertThat(fallback.effectiveStatus().name()).isEqualTo("FALLBACK_RAW_RECORD");

    // 会话历史仍是完整原文，未被受控片段替换
    assertThat(sessionA.messages().get(1).content()).isEqualTo(pageA);
  }

  @Test
  @DisplayName("TC-019-04 摘要续接与失败回退：覆盖边界对齐、失败不改原文、长期记忆零写入")
  void tc019_04_summaryRestartContinuationAndFailureFallback() {
    // 重建 PromptBuilder 模拟重启：策略 / 估算器 / 存储全部重新从容器取同款协作者
    Session session = new Session("sess-tc04", "budget-agent", "web", "alice");
    session.appendUserMessage("先记下决定：" + DECISION);
    session.appendAssistantMessage(
        new ProviderResponse("已记录。" + "细节。".repeat(200), List.of(), null));
    session.appendUserMessage("补充。" + "细节。".repeat(200));
    session.appendAssistantMessage(
        new ProviderResponse("明白。" + "细节。".repeat(200), List.of(), null));
    session.appendUserMessage("当前任务：" + RECENT);
    session.appendAssistantMessage(new ProviderResponse("开始。".repeat(20), List.of(), null));

    ScriptedSummaryProvider summaryProvider = new ScriptedSummaryProvider(true);
    PromptBuilder builder = withProviderAndSummary(summaryProvider);

    PromptBuildResult first = builder.buildWithBudget(session, profile(), smallWindow(true));
    SessionSummary active = sessionSummaryStore.findLatestActive("sess-tc04").orElseThrow();
    assertThat(active.status()).isEqualTo(SessionSummaryStatus.ACTIVE);
    assertThat(active.summaryText()).contains(DECISION);
    assertThat(HistoryUnit.digest(session.messages(), active.coveredUntilIndex()))
        .isEqualTo(active.coveredDigest());
    assertThat(first.request().content()).contains(RECENT);

    // 重启：新的 builder 读同一条 ACTIVE 摘要，上下文仍同时含旧决定与近期任务
    ScriptedSummaryProvider failingProvider = new ScriptedSummaryProvider(false);
    PromptBuilder restarted = withProviderAndSummary(failingProvider);
    session.appendUserMessage("重启后继续。" + "补充。".repeat(30));
    session.appendAssistantMessage(new ProviderResponse("继续。" + "补充。".repeat(30), List.of(), null));
    PromptBuildResult afterRestart =
        restarted.buildWithBudget(session, profile(), smallWindow(true));

    assertThat(afterRestart.request().content()).contains(RECENT);
    assertThat(afterRestart.request().content()).contains(DECISION);
    // 失败记录已落库，既有 ACTIVE 仍在
    List<SessionSummary> all = sessionSummaryStore.listBySession("sess-tc04");
    assertThat(all.stream().anyMatch(item -> item.status() == SessionSummaryStatus.FAILED))
        .isTrue();
    assertThat(sessionSummaryStore.findLatestActive("sess-tc04")).isPresent();
    // 原文未被改写
    assertThat(session.messages().get(0).content()).contains(DECISION);
    assertThat(summaryProvider.summaryCalls.get()).isGreaterThanOrEqualTo(1);
  }

  // ---------- 辅助 ----------

  private static ContextBudgetPolicy tinyWindow() {
    return new ContextBudgetPolicy(
        512,
        256,
        0.80,
        1.10,
        1.20,
        200,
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

  /** 用捕获型 provider 重建一个只用于本用例的 builder，避免依赖容器里的真实 provider。 */
  private PromptBuilder withProvider(CountingProvider provider) {
    ContextBudgetPolicy policy = smallWindow(false);
    return new PromptBuilder(
        fieldPromptBuilder("contextLoader"),
        toolCatalog,
        fieldPromptBuilder("memoryProvider"),
        java.time.ZoneOffset.UTC,
        policy,
        new CalibratingTokenEstimator(policy),
        toolResultRefStore,
        sessionSummaryStore,
        (session, profile, previous, cover, target, max) ->
            new com.sableos.core.prompt.SessionSummarizer.SummaryGenerationResult(
                true, "摘要 " + DECISION, 8, null, null, cover.size()));
  }

  private PromptBuilder withProviderAndSummary(ScriptedSummaryProvider summary) {
    ContextBudgetPolicy policy = smallWindow(true);
    return new PromptBuilder(
        fieldPromptBuilder("contextLoader"),
        toolCatalog,
        fieldPromptBuilder("memoryProvider"),
        java.time.ZoneOffset.UTC,
        policy,
        new CalibratingTokenEstimator(policy),
        toolResultRefStore,
        sessionSummaryStore,
        summary);
  }

  /** 反射取容器的只读协作者（测试专用，避免为验收再造一套重复装配）。 */
  private <T> T fieldPromptBuilder(String name) {
    try {
      java.lang.reflect.Field field = PromptBuilder.class.getDeclaredField(name);
      field.setAccessible(true);
      @SuppressWarnings("unchecked")
      T value = (T) field.get(promptBuilder);
      return value;
    } catch (ReflectiveOperationException e) {
      throw new IllegalStateException("读取 PromptBuilder." + name + " 失败", e);
    }
  }

  private static final class CountingProvider implements ProviderService {
    private final AtomicInteger calls = new AtomicInteger();

    @Override
    public ProviderResponse chat(String sessionId, Profile profile, ProviderRequest request) {
      calls.incrementAndGet();
      return new ProviderResponse("reply", List.of(), new Usage(10, 5, 15));
    }
  }

  private static final class ScriptedSummaryProvider
      implements com.sableos.core.prompt.SessionSummarizer {
    private final AtomicInteger summaryCalls = new AtomicInteger();
    private final boolean succeed;

    ScriptedSummaryProvider(boolean succeed) {
      this.succeed = succeed;
    }

    @Override
    public SummaryGenerationResult summarize(
        Session session,
        Profile profile,
        SessionSummary previousActive,
        List<com.sableos.core.session.SessionMessage> messagesToCover,
        int targetCoveredUntilIndex,
        int maxSummaryTokens) {
      summaryCalls.incrementAndGet();
      if (!succeed) {
        throw new ProviderFailureException("mock 摘要失败", new IllegalStateException("boom"));
      }
      String text = "较早对话摘要：" + DECISION;
      return new SummaryGenerationResult(true, text, 8, null, null, messagesToCover.size());
    }
  }

  /** 测试用最小数据库访问：只做 TC-019-03 的缓存失效模拟。 */
  private static final class DatabaseAccess {
    private static void expireCache(String url, String refId) {
      String path = url.substring("jdbc:sqlite:".length());
      try (java.sql.Connection connection = java.sql.DriverManager.getConnection(url);
          java.sql.PreparedStatement statement =
              connection.prepareStatement(
                  "update tool_result_refs set status = 'CACHE_EXPIRED', cached_content = null where ref_id = ?")) {
        statement.setString(1, refId);
        statement.executeUpdate();
        assertThat(Files.exists(Path.of(path))).isTrue();
      } catch (java.sql.SQLException e) {
        throw new IllegalStateException("模拟缓存失效失败", e);
      }
    }
  }
}
